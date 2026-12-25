package com.aether.controlcenter.ai

import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayOutputStream
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale

data class SearchResult(
    val title: String,
    val url: String,
    val snippet: String,
    val engine: String = "DuckDuckGo"
)

data class WebPageText(
    val url: String,
    val title: String,
    val text: String,
    val charset: String
)

/**
 * Multilingual web search + page reader. Handles UTF-8 and legacy charsets (Windows-1256, ISO-8859-x,
 * Shift_JIS, GBK, Big5, EUC-KR) and URL-encodes non-ASCII queries properly.
 */
class WebSearchService(
    private val proxyProvider: () -> Proxy? = { null },
    private val duckDuckGoUrl: String = "https://html.duckduckgo.com/html/",
    private val bingUrl: String = "https://www.bing.com/search",
    private val maxBodyBytes: Int = 2 * 1024 * 1024
) {
    private fun client() = HttpClients.proxiedClient(proxyProvider(), 12, 20)

    suspend fun search(query: String, limit: Int = 5, langHint: String = ""): List<SearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim().removePrefix("/search").trim()
        require(clean.isNotBlank()) { "Search query cannot be empty" }
        val n = limit.coerceIn(1, 10)
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

        val ddg = runCatching { searchDuckDuckGo(duckDuckGoUrl + "?q=" + encoded + "&kl=" + regionParam(langHint), ua, n) }.getOrDefault(emptyList())
        if (ddg.size >= 3) return@withContext ddg

        val bing = runCatching { searchBing("$bingUrl?q=$encoded&setlang=${langHint.ifBlank { "en" }}", ua, n) }.getOrDefault(emptyList())
        if ((ddg + bing).isNotEmpty()) return@withContext (ddg + bing).distinctBy { it.url }.take(n)

        // Wikipedia fallback works in all languages and is reachable in many restricted networks.
        val wikiLang = wikipediaLang(langHint)
        val wiki = runCatching { searchWikipedia("https://$wikiLang.wikipedia.org/w/api.php?action=opensearch&format=json&limit=$n&search=$encoded", ua, n) }.getOrDefault(emptyList())
        (ddg + bing + wiki).distinctBy { it.url }.take(n)
    }

    private fun regionParam(lang: String): String = when (lang.take(2).lowercase()) {
        "fa" -> "ir-fa"
        "ar" -> "xa-ar"
        "tr" -> "tr-tr"
        "ru" -> "ru-ru"
        "zh" -> "cn-zh"
        "ja" -> "jp-jp"
        "ko" -> "kr-kr"
        "fr" -> "fr-fr"
        "de" -> "de-de"
        "es" -> "es-es"
        else -> "wt-wt"
    }

    private fun wikipediaLang(lang: String): String = when (lang.take(2).lowercase()) {
        "fa", "ar", "tr", "ru", "zh", "ja", "ko", "fr", "de", "es" -> lang.take(2).lowercase()
        else -> "en"
    }

    private suspend fun getText(url: String, ua: String): String {
        val resp = client().newCall(RequestBuilder.get(url, ua)).awaitResponse()
        resp.use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code} for $url")
            val bytes = r.body?.bytes() ?: return ""
            val charset = charsetFromHeaders(r.header("Content-Type")) ?: detectMetaCharset(bytes) ?: Charsets.UTF_8
            return runCatching { String(bytes, charset) }.getOrElse { String(bytes, Charsets.UTF_8) }
        }
    }

    private fun charsetFromHeaders(ct: String?): Charset? {
        if (ct == null) return null
        val m = Regex("charset=([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(ct) ?: return null
        return runCatching { Charset.forName(m.groupValues[1]) }.getOrNull()
    }

    private fun detectMetaCharset(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val m = Regex("<meta[^>]+charset=[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head)
        return m?.let { runCatching { Charset.forName(it.groupValues[1]) }.getOrNull() }
    }

    private fun decodeDdgUrl(href: String): String {
        return try {
            val normalized = if (href.startsWith("//")) "https:$href" else href
            val uri = URI(normalized)
            val uddg = uri.query?.split('&')?.firstOrNull { it.startsWith("uddg=") }?.removePrefix("uddg=")
            if (uddg != null) java.net.URLDecoder.decode(uddg, "UTF-8") else normalized
        } catch (_: Exception) { href }
    }

    private suspend fun searchDuckDuckGo(url: String, ua: String, n: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val html = getText(url, ua)
        val doc = Jsoup.parse(html, url)
        doc.select("div.result").mapNotNull { block ->
            val a = block.selectFirst("a.result__a") ?: return@mapNotNull null
            val href = decodeDdgUrl(a.attr("href"))
            if (!href.startsWith("http")) return@mapNotNull null
            val snippet = block.selectFirst(".result__snippet")?.text().orEmpty()
            SearchResult(a.text().trim(), href, snippet, "DuckDuckGo")
        }.take(n)
    }

    private suspend fun searchBing(url: String, ua: String, n: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val html = getText(url, ua)
        val doc = Jsoup.parse(html, url)
        doc.select("li.b_algo").mapNotNull { block ->
            val a = block.selectFirst("h2 a") ?: return@mapNotNull null
            val href = a.attr("abs:href").ifBlank { a.attr("href") }
            if (!href.startsWith("http")) return@mapNotNull null
            val snippet = block.selectFirst(".b_caption p, .b_snippet, p")?.text().orEmpty()
            SearchResult(a.text().trim(), href, snippet, "Bing")
        }.take(n)
    }

    private suspend fun searchWikipedia(url: String, ua: String, n: Int): List<SearchResult> {
        val raw = getText(url, ua)
        val arr = com.aether.controlcenter.util.appJson.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        val titles = arr.getOrNull(1) as? kotlinx.serialization.json.JsonArray
        val urls = arr.getOrNull(3) as? kotlinx.serialization.json.JsonArray
        return (0 until minOf(titles?.size ?: 0, urls?.size ?: 0, n)).mapNotNull { i ->
            val t = (titles?.getOrNull(i) as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
            val u = (urls?.getOrNull(i) as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
            SearchResult(t, u, "Wikipedia article: $t", "Wikipedia")
        }
    }

    suspend fun fetchPageText(url: String, maxChars: Int = 4500): WebPageText = withContext(Dispatchers.IO) {
        val resp = client().newCall(RequestBuilder.get(url, "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")).awaitResponse()
        resp.use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code} while reading page")
            val bytes = r.body?.bytes() ?: throw IllegalStateException("Empty page body")
            val slice = if (bytes.size > maxBodyBytes) bytes.copyOf(maxBodyBytes) else bytes
            val cs = charsetFromHeaders(r.header("Content-Type")) ?: detectMetaCharset(slice) ?: Charsets.UTF_8
            val doc = Jsoup.parse(String(slice, cs), url)
            doc.select("script, style, noscript, svg, iframe").remove()
            val title = doc.title().ifBlank { URI(url).host.orEmpty() }
            val text = doc.body()?.text().orEmpty().replace(Regex("\\s+"), " ").trim().take(maxChars)
            WebPageText(url, title, text, cs.name())
        }
    }

    suspend fun buildSearchContext(query: String, limit: Int = 5, langHint: String = ""): Pair<String, List<SearchResult>> = coroutineScope {
        val results = search(query, limit, langHint)
        if (results.isEmpty()) return@coroutineScope Pair("Web search returned no results for: $query", emptyList())
        val pageTexts = results.take(2).map { r ->
            async { runCatching { fetchPageText(r.url, 2600) }.getOrNull() }
        }
        val pages = pageTexts.map { it.await() }
        val sb = StringBuilder("Live web search results for \"$query\":\n\n")
        results.forEachIndexed { idx, r ->
            sb.append("[").append(idx + 1).append("] ").append(r.title).append("\nURL: ").append(r.url).append("\nSnippet: ").append(r.snippet).append("\n")
            pages.getOrNull(idx)?.let { p -> sb.append("Page excerpt: ").append(p.text).append("\n") }
            sb.append("\n")
        }
        Pair(sb.toString().take(14_000), results)
    }

    private object RequestBuilder {
        fun get(url: String, ua: String) = okhttp3.Request.Builder().url(url)
            .header("User-Agent", ua)
            .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.5")
            .header("Accept-Language", "en-US,en;q=0.8,fa;q=0.7,ar;q=0.6,tr;q=0.5,ru;q=0.5,zh;q=0.5")
            .get()
            .build()
    }
}
