package com.aether.controlcenter.ai

import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

data class SearchResult(
    val title: String,
    val url: String,
    val snippet: String,
    val engine: String = "Bing"
)

data class WebPageText(
    val url: String,
    val title: String,
    val text: String,
    val charset: String
)

/**
 * Multilingual web search + page reader with multi-provider resilience.
 *
 * Why the old search failed: DuckDuckGo HTML returns HTTP 202 bot challenges with zero
 * `.result` blocks, and Bing desktop HTML changed markup so `li.b_algo` matched nothing.
 * New strategy:
 *  1. DuckDuckGo HTML (kept first when configured — works on some networks & test servers).
 *  2. Parallel live fallbacks: Bing RSS (clean XML with direct URLs), Bing HTML (broad selectors),
 *     Brave Search (with /go/ redirect URL resolution), and Wikipedia OpenSearch JSON.
 *  Results are deduplicated by canonical URL and validated to be real http(s) links.
 */
class WebSearchService(
    private val proxyProvider: () -> Proxy? = { null },
    private val duckDuckGoUrl: String = "https://html.duckduckgo.com/html/",
    private val bingUrl: String = "https://www.bing.com/search",
    private val bingRssBaseUrl: String = "https://www.bing.com/search",
    private val braveUrl: String = "https://search.brave.com/search",
    private val wikipediaBaseUrl: String = "https://%s.wikipedia.org/w/api.php",
    private val maxBodyBytes: Int = 2 * 1024 * 1024
) {
    private fun client() = HttpClients.proxiedClient(proxyProvider(), 10, 15)

    suspend fun search(query: String, limit: Int = 5, langHint: String = ""): List<SearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim().removePrefix("/search").trim()
        require(clean.isNotBlank()) { "Search query cannot be empty" }
        val n = limit.coerceIn(1, 10)
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val ua = DESKTOP_UA

        val ddg = runCatching { searchDuckDuckGo(duckDuckGoUrl + "?q=$encoded&kl=" + regionParam(langHint), ua, n) }.getOrDefault(emptyList())
        if (ddg.size >= n.coerceAtLeast(3) && ddg.size >= 3) return@withContext ddg.take(n)

        // Run all independent providers in parallel for speed and resilience.
        val merged = coroutineScope {
            val bingRss = async { runCatching { searchBingRss(bingRssUrl(encoded, langHint), ua, n) }.getOrDefault(emptyList()) }
            val brave = async { runCatching { searchBrave("$braveUrl?q=$encoded&source=web", ua, n) }.getOrDefault(emptyList()) }
            val bingHtml = async { runCatching { searchBingHtml("$bingUrl?q=$encoded&setlang=${langHint.ifBlank { "en" }}", ua, n) }.getOrDefault(emptyList()) }
            val wikiLang = wikipediaLang(langHint)
            val wiki = async { runCatching { searchWikipedia(String.format(wikipediaBaseUrl, wikiLang) + "?action=opensearch&format=json&limit=$n&search=$encoded", ua, n) }.getOrDefault(emptyList()) }
            val (rss, br, bh, wk) = listOf(bingRss.await(), brave.await(), bingHtml.await(), wiki.await())
            combineAndDedupe(ddg + rss + bh + br + wk)
        }
        merged.take(n)
    }

    internal fun combineAndDedupe(raw: List<SearchResult>): List<SearchResult> {
        val seen = LinkedHashMap<String, SearchResult>()
        for (r in raw) {
            val u = r.url.trim()
            if (!u.startsWith("http://") && !u.startsWith("https://")) continue
            val host = runCatching { URI(u).host?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
            if (host.isBlank()) continue
            val key = runCatching {
                val uri = URI(u)
                val path = (uri.rawPath ?: "").trimEnd('/')
                host + path
            }.getOrDefault(u)
            if (!seen.containsKey(key)) seen[key] = r.copy(url = u, title = r.title.ifBlank { host })
        }
        return seen.values.toList()
    }

    private fun bingRssUrl(encoded: String, langHint: String): String {
        val lang = langHint.take(2).lowercase(Locale.US).ifBlank { "en" }
        return "$bingRssBaseUrl?format=rss&setlang=$lang&q=$encoded"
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

    private suspend fun getBytes(url: String, ua: String): Triple<ByteArray, String?, String> {
        val resp = client().newCall(RequestBuilder.get(url, ua)).awaitResponse()
        return resp.use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code} for ${url.take(80)}")
            val bytes = r.body?.bytes() ?: throw IllegalStateException("Empty body")
            Triple(if (bytes.size > maxBodyBytes) bytes.copyOf(maxBodyBytes) else bytes, r.header("Content-Type"), r.request.url.toString())
        }
    }

    private suspend fun getText(url: String, ua: String): String {
        val (bytes, ct, _) = getBytes(url, ua)
        val charset = charsetFromHeaders(ct) ?: detectMetaCharset(bytes) ?: Charsets.UTF_8
        return runCatching { String(bytes, charset) }.getOrElse { String(bytes, Charsets.UTF_8) }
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
            if (uddg != null) URLDecoder.decode(uddg, "UTF-8") else normalized
        } catch (_: Exception) { href }
    }

    private suspend fun searchDuckDuckGo(url: String, ua: String, n: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val html = getText(url, ua)
        val doc = Jsoup.parse(html, url)
        val out = mutableListOf<SearchResult>()
        val blocks = doc.select("div.result, .web-result, article[data-testid=\"result\"]")
        for (block in blocks) {
            val a = block.selectFirst("a.result__a, a.result-link, h2 a") ?: continue
            val href = decodeDdgUrl(a.attr("href"))
            if (!href.startsWith("http")) continue
            val snippet = block.selectFirst(".result__snippet, .result__body p, p")?.text().orEmpty()
            out.add(SearchResult(a.text().trim(), href, snippet, "DuckDuckGo"))
            if (out.size >= n) break
        }
        if (out.isEmpty()) {
            // Lite endpoint layout fallback
            for (a in doc.select("a.result-link, a[class*=\"result-link\"]")) {
                val href = decodeDdgUrl(a.attr("href"))
                if (href.startsWith("http")) out.add(SearchResult(a.text().trim(), href, "", "DuckDuckGo"))
                if (out.size >= n) break
            }
        }
        out
    }

    private suspend fun searchBingRss(url: String, ua: String, n: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val (bytes, _, _) = getBytes(url, ua)
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
            isNamespaceAware = false
            isXIncludeAware = false
            setExpandEntityReferences(false)
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        val items = doc.getElementsByTagName("item")
        val out = ArrayList<SearchResult>()
        for (i in 0 until items.length) {
            val item = items.item(i) as? Element ?: continue
            val title = item.getElementsByTagName("title").item(0)?.textContent.orEmpty().trim()
            val link = item.getElementsByTagName("link").item(0)?.textContent.orEmpty().trim()
            val desc = item.getElementsByTagName("description").item(0)?.textContent.orEmpty().trim()
            if (link.startsWith("http")) out.add(SearchResult(title, link, desc, "Bing RSS"))
            if (out.size >= n) break
        }
        out
    }

    private suspend fun searchBingHtml(url: String, ua: String, n: Int): List<SearchResult> = withContext(Dispatchers.IO) {
        val html = getText(url, ua)
        val doc = Jsoup.parse(html, url)
        val out = ArrayList<SearchResult>()
        for (block in doc.select("li.b_algo, ol#b_results > li, .b_algo")) {
            val a = block.selectFirst("h2 a, h3 a, a[href]") ?: continue
            val href = a.attr("abs:href").ifBlank { a.attr("href") }
            if (!href.startsWith("http") || href.contains("bing.com/ck/a") && false) {
                // decode bing redirect if needed below
            }
            val cleanHref = decodeBingRedirect(href)
            if (!cleanHref.startsWith("http")) continue
            val snippet = block.selectFirst(".b_caption p, .b_snippet, p")?.text().orEmpty()
            out.add(SearchResult(a.text().trim(), cleanHref, snippet, "Bing"))
            if (out.size >= n) break
        }
        out
    }

    private fun decodeBingRedirect(href: String): String {
        return try {
            if (href.contains("bing.com/ck/a") || href.contains("/ck/a")) {
                val enc = URI(href).query?.split('&')?.firstOrNull { it.startsWith("u=") }?.removePrefix("u=")
                if (enc != null) {
                    val cleaned = enc.removePrefix("a1")
                    val padded = cleaned + "=".repeat((4 - cleaned.length % 4) % 4)
                    String(android.util.Base64.decode(padded.replace('-', '+').replace('_', '/'), android.util.Base64.DEFAULT), Charsets.UTF_8)
                } else href
            } else href
        } catch (_: Exception) { href }
    }

    private suspend fun searchBrave(url: String, ua: String, n: Int): List<SearchResult> = coroutineScope {
        val html = getText(url, ua)
        val doc = Jsoup.parse(html, url)
        val raw = doc.select("[data-type=\"web\"], div.snippet").mapNotNull { block ->
            val links = block.select("a[href]")
            val a = links.firstOrNull { it.selectFirst("h2, h3, .title") != null }
                ?: links.firstOrNull { (it.attr("href").startsWith("/go/")) } ?: links.firstOrNull()
                ?: return@mapNotNull null
            val title = a.text().trim().substringBefore("  http").trim().ifBlank { a.attr("title") }
            if (title.isBlank()) return@mapNotNull null
            val desc = block.selectFirst(".snippet-description, [class*=\"snippet-description\"], .content, p")?.text().orEmpty()
            val href = a.attr("href")
            val absHref = if (href.startsWith("/")) "https://search.brave.com$href" else href
            Triple(title, absHref, desc)
        }.take(n + 2)
        val deferred = raw.map { (title, href, desc) ->
            async {
                val resolved = if (href.contains("search.brave.com/go/")) resolveBraveRedirect(href, ua) else href
                if (resolved != null && resolved.startsWith("http") && !resolved.contains("search.brave.com/go/")) {
                    SearchResult(title, resolved, desc, "Brave")
                } else null
            }
        }
        deferred.mapNotNull { it.await() }.take(n)
    }

    private suspend fun resolveBraveRedirect(href: String, ua: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val html = getText(href, ua)
            // Meta refresh or JS location assignment in Brave's redirect interstitial
            val meta = Regex("""url=([^"'>\s]+)""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
            val js = Regex("""(?:location(?:\.href)?\s*=\s*|replace\(\s*)["'](https?://[^"']+)["']""").find(html)?.groupValues?.get(1)
            (meta ?: js)?.let { it.replace("&amp;", "&") }
        }.getOrNull()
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
        val resp = client().newCall(RequestBuilder.get(url, DESKTOP_UA)).awaitResponse()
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
            .header("Accept", "text/html,application/xhtml+xml,application/rss+xml,application/xml,application/json;q=0.9,*/*;q=0.5")
            .header("Accept-Language", "en-US,en;q=0.8,fa;q=0.7,ar;q=0.6,tr;q=0.5,ru;q=0.5,zh;q=0.5")
            .get()
            .build()
    }

    companion object {
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MOBILE_CHROME_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
