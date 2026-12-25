package com.aether.controlcenter.knowledge

import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.util.concurrent.TimeUnit

data class ExtractedPage(
    val url: String,
    val finalUrl: String,
    val title: String,
    val description: String,
    val readableText: String,
    val links: List<String>,
    val contentHash: String
)

object RobotsPolicy {
    data class Rule(val allow: Boolean, val pattern: String)

    fun isAllowed(robotsTxt: String, pathAndQuery: String, userAgent: String = "AetherControlCenter"): Boolean {
        val groups = mutableListOf<Pair<List<String>, List<Rule>>>()
        var agents = mutableListOf<String>()
        var rules = mutableListOf<Rule>()
        var seenRule = false

        fun flush() {
            if (agents.isNotEmpty() && (rules.isNotEmpty() || seenRule)) {
                groups.add(agents.toList() to rules.toList())
            }
            agents = mutableListOf()
            rules = mutableListOf()
            seenRule = false
        }

        for (raw in robotsTxt.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty() || ':' !in line) continue
            val key = line.substringBefore(':').trim().lowercase()
            val value = line.substringAfter(':').trim()
            when (key) {
                "user-agent" -> {
                    if (seenRule || rules.isNotEmpty()) {
                        if (agents.isNotEmpty()) flush() else { seenRule = false }
                    }
                    agents.add(value.lowercase())
                }
                "disallow", "allow" -> {
                    if (agents.isEmpty()) continue
                    seenRule = true
                    if (value.isNotEmpty() || key == "allow") {
                        rules.add(Rule(key == "allow", value))
                    }
                }
            }
        }
        flush()

        val ua = userAgent.lowercase()
        val specific = groups.filter { (_, _) -> true }.filter { (ags, _) -> ags.any { it != "*" && ua.contains(it) } }
        val chosen = if (specific.isNotEmpty()) specific else groups.filter { (ags, _) -> "*" in ags }
        val matchingRules = chosen.flatMap { it.second }.filter { matches(it.pattern, pathAndQuery) }
        if (matchingRules.isEmpty()) return true
        val maxLen = matchingRules.maxOf { it.pattern.length }
        val best = matchingRules.filter { it.pattern.length == maxLen }
        return best.any { it.allow }
    }

    private fun matches(pattern: String, path: String): Boolean {
        if (pattern == "/") return true
        val regex = buildString {
            append("^")
            for (ch in pattern) {
                when (ch) {
                    '*' -> append(".*")
                    '$' -> append("$")
                    else -> append(Regex.escape(ch.toString()))
                }
            }
        }
        return runCatching { Regex(regex).containsMatchIn(path) }.getOrDefault(false)
    }
}

object LinkExtractor {
    fun extractHtml(html: String, url: String, maxLinks: Int = 100): ExtractedPage {
        val doc: Document = Jsoup.parse(html, url)
        // Refuse pages behind interactive challenges/paywalls; never attempt to bypass them.
        val htmlLower = html.lowercase()
        if (htmlLower.contains("g-recaptcha") || htmlLower.contains("cf-chl-") || htmlLower.contains("cf-turnstile")) {
            throw IllegalArgumentException("Page is protected by a CAPTCHA/challenge. Automated extraction is not permitted.")
        }
        val title = doc.title().ifBlank { doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty() }.ifBlank { url }
        val desc = doc.selectFirst("meta[name=description]")?.attr("content")
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content").orEmpty()
        doc.select("script, style, noscript, svg, iframe, template").remove()
        val links = doc.select("a[href]").mapNotNull { a ->
            val abs = a.attr("abs:href")
            if (abs.startsWith("http://") || abs.startsWith("https://")) abs else null
        }.distinct().take(maxLinks)
        val body = StringBuilder()
        doc.select("article, main, h1, h2, h3, p, li, td, blockquote").forEach { el ->
            val t = el.text().trim()
            if (t.length >= 40 || el.tagName().startsWith("h")) body.append(t).append("\n\n")
        }
        if (body.length < 200) body.append(doc.body()?.text().orEmpty())
        val text = body.toString().replace(Regex("\\n{3,}"), "\n\n").trim()
        return ExtractedPage(url, url, title.take(200), desc.take(600), text, links, TextChunker.sha256(text))
    }

    fun extractiveSummary(text: String, maxSentences: Int = 5): String {
        val sentences = text.replace(Regex("\\s+"), " ")
            .split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.length in 35..400 }
        if (sentences.size <= maxSentences) return sentences.joinToString(" ").ifBlank { text.take(600) }
        val freq = mutableMapOf<String, Int>()
        for (s in sentences.take(80)) {
            for (w in Regex("[a-zA-Z\\p{L}]{4,}").findAll(s.lowercase())) {
                freq[w.value] = (freq[w.value] ?: 0) + 1
            }
        }
        val scored = sentences.take(60).mapIndexed { idx, s ->
            val words = Regex("[a-zA-Z\\p{L}]{4,}").findAll(s.lowercase()).map { it.value }.toList()
            val score = words.sumOf { (freq[it] ?: 1) }.toDouble() / (words.size + 2.0)
            Triple(idx, s, score * (if (idx < 3) 1.15 else 1.0))
        }
        return scored.sortedByDescending { it.third }.take(maxSentences).sortedBy { it.first }
            .joinToString(" ") { it.second }
    }
}

class LinkIntelligence(private val knowledgeEngine: KnowledgeEngine) {
    private val client = HttpClients.defaultClient()

    private suspend fun fetch(url: String, timeoutSec: Long = 20): Pair<Int, String> {
        val req = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "AetherControlCenter/1.0 (+respectful research bot)")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        return client.newBuilder().connectTimeout(timeoutSec, TimeUnit.SECONDS).readTimeout(timeoutSec, TimeUnit.SECONDS)
            .build().newCall(req).awaitResponse().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
    }

    suspend fun inspectAndExtract(urlInput: String, checkRobots: Boolean = true): Result<ExtractedPage> =
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = URI(urlInput.trim())
                require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) {
                    "URL must be a valid http:// or https:// address"
                }
                val base = "${uri.scheme}://${uri.authority}"
                val path = (if (uri.rawPath.isNullOrBlank()) "/" else uri.rawPath) +
                    (uri.rawQuery?.let { "?$it" } ?: "")
                if (checkRobots) {
                    runCatching {
                        val (code, body) = fetch("$base/robots.txt", 8)
                        if (code in 200..299 && body.isNotBlank() &&
                            !RobotsPolicy.isAllowed(body, path, "AetherControlCenter")
                        ) {
                            throw SecurityException("robots.txt disallows automated access to this path ($path)")
                        }
                    }.onFailure { e ->
                        if (e is SecurityException) throw e
                        // If robots.txt cannot be retrieved, proceed conservatively with a single request.
                    }
                }
                val (code, html) = fetch(urlInput.trim(), 25)
                when {
                    code == 401 || code == 403 -> throw SecurityException("Site returned HTTP $code (login/access restricted). Access controls are never bypassed.")
                    code == 429 -> throw IllegalStateException("Site rate limit reached (HTTP 429). Try later.")
                    code !in 200..299 -> throw IllegalStateException("HTTP $code while loading page")
                }
                LinkExtractor.extractHtml(html, urlInput.trim())
            }
        }

    suspend fun summarizeAndSave(url: String, scope: MemoryScope = MemoryScope.LONG_TERM): Result<Pair<ExtractedPage, String>> =
        withContext(Dispatchers.IO) {
            inspectAndExtract(url).mapCatching { page ->
                val summary = LinkExtractor.extractiveSummary(page.readableText, 6)
                val combined = buildString {
                    if (page.description.isNotBlank()) append("Meta: ").append(page.description).append("\n\n")
                    append("Summary: ").append(summary).append("\n\nFull extracted content:\n").append(page.readableText)
                }
                knowledgeEngine.addText(
                    title = page.title.ifBlank { page.url },
                    text = combined,
                    sourceType = "URL",
                    sourceUri = page.url,
                    scope = scope,
                    url = page.url,
                    summaryTag = "URL summary"
                ).getOrThrow()
                page to summary
            }
        }
}
