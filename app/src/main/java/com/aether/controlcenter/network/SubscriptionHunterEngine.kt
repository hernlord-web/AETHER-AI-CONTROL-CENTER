package com.aether.controlcenter.network

import android.content.Context
import com.aether.controlcenter.ai.WebSearchService
import com.aether.controlcenter.util.CacheEngine
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit

data class SubFeedHit(
    val url: String,
    val source: String,
    val nodeCount: Int,
    val reachableCount: Int,
    val medianTcpMs: Long,
    val protocols: List<String>,
    val sampleNames: List<String>,
    val verifiedAt: Long = System.currentTimeMillis()
)

data class VerifiedNodeHit(
    val name: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val latencyMs: Long,
    val link: String,
    val sourceUrl: String
)

data class SubHunterState(
    val running: Boolean = false,
    val phase: String = "Idle",
    val scannedUrls: Int = 0,
    val totalCandidates: Int = 0,
    val feeds: List<SubFeedHit> = emptyList(),
    val nodes: List<VerifiedNodeHit> = emptyList(),
    val logs: List<String> = emptyList(),
    val error: String? = null
)

/**
 * Dedicated engine for web-searching V2Ray subscriptions, harvesting subscription links from search
 * results / GitHub, verifying real node lists (base64 or plain), racing TCP reachability and caching
 * fetched lists in CacheEngine. Imports into SubscriptionService only on explicit user action (or
 * explicit auto-import permission in ActiveDiscoveryEngine).
 */
class SubscriptionHunterEngine(
    private val context: Context,
    private val webSearch: WebSearchService,
    private val subscriptionService: SubscriptionService,
    private val cache: CacheEngine,
    private val proxyProvider: () -> Proxy? = { null }
) {
    companion object {
        val SEED_FEEDS = listOf(
            "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/Eternity",
            "https://raw.githubusercontent.com/freefq/free/master/v2",
            "https://raw.githubusercontent.com/mbm110/MSN-GUARD/master/remote/shard-nodes.txt"
        )
    }

    private val _state = MutableStateFlow(SubHunterState())
    val state: StateFlow<SubHunterState> = _state.asStateFlow()
    private val mutex = Mutex()

    private fun log(msg: String) {
        _state.value = _state.value.copy(logs = (_state.value.logs + msg.take(220)).takeLast(120))
    }

    private fun client(timeoutSec: Long = 14): okhttp3.OkHttpClient =
        HttpClients.proxiedBuilder(proxyProvider(), 8, timeoutSec).callTimeout(timeoutSec + 6, TimeUnit.SECONDS).build()

    suspend fun searchSubscriptions(
        extraQueries: List<String> = emptyList(),
        candidateUrls: List<String> = emptyList(),
        maxUrlsToVerify: Int = 22,
        runWebSearch: Boolean = true
    ): Result<List<SubFeedHit>> = mutex.withLock {
        coroutineScope {
        try {
            require(!_state.value.running) { "Subscription hunter is already running" }
            _state.value = SubHunterState(running = true, phase = "Searching web for V2Ray subscriptions…")
            val candidates = LinkedHashMap<String, String>() // url -> source

            SEED_FEEDS.forEach { candidates[it] = "Curated verified seed" }
            candidateUrls.filter { it.startsWith("http") }.forEach { candidates[it.trim()] = "LLM suggested URL" }

            val seedQueries = listOf(
                "v2ray free subscription link base64 vmess vless",
                "github raw v2ray subscription vless vmess trojan",
                "free vless v2ray config subscription 订阅链接"
            ) + extraQueries.map { it.take(160) }

            val webJob = async(Dispatchers.IO) {
                if (!runWebSearch) { log("Web search permission not granted — verifying direct/LLM-suggested URLs only"); return@async }
                val queries = seedQueries.take(7)
                for (q in queries) {
                    ensureActive()
                    val results = runCatching { webSearch.search(q, limit = 8) }.getOrDefault(emptyList())
                    log("Web search '$q' → ${results.size} results")
                    for (r in results) {
                        // Direct subscription-looking links or raw github files
                        val u = r.url.trim().trimEnd('.', ',', ')', '"')
                        if (looksLikeSubUrl(u) && u.startsWith("http")) {
                            if (!candidates.containsKey(u)) candidates[u] = r.title.take(40)
                        }
                    }
                    if (isActive) delay(350)
                }
            }

            val ghJob = async(Dispatchers.IO) {
                // Unauthenticated GitHub repo search (60 req/hr) for recently updated V2Ray subscription repos
                try {
                    val u = "https://api.github.com/search/repositories?q=v2ray+subscription+nodes&sort=updated&per_page=6"
                    val body = client(12).newCall(Request.Builder().url(u).header("Accept", "application/vnd.github+json").header("User-Agent", "AetherSubHunter/1.0").build()).awaitResponse().use { r ->
                        if (!r.isSuccessful) throw IllegalStateException("GitHub HTTP ${r.code}")
                        r.body?.string().orEmpty()
                    }
                    val items = appJson.parseToJsonElement(body).jsonObject["items"]?.jsonArray.orEmpty()
                    for (it in items) {
                        val full = it.jsonObject["full_name"]?.jsonPrimitive?.content ?: continue
                        val branch = it.jsonObject["default_branch"]?.jsonPrimitive?.content ?: "main"
                        // Probe common subscription file paths in that repo (cheap raw fetches later)
                        val branchCandidates = listOf("v2ray.txt", "vless.txt", "sub", "subscription.txt", "vmess.txt", "Splitted-By-Protocol/vless.txt")
                        for (rel in branchCandidates.take(3)) {
                            candidates["https://raw.githubusercontent.com/$full/$branch/$rel"] = "GitHub repo $full"
                        }
                        // README raw links discovered via contents API for top 2 repos
                        runCatching repoList@{
                            val contentsUrl = "https://api.github.com/repos/$full/contents"
                            val cBody = client(10).newCall(Request.Builder().url(contentsUrl).header("User-Agent", "AetherSubHunter/1.0").build()).awaitResponse().use { rr ->
                                if (!rr.isSuccessful) return@repoList
                                rr.body?.string().orEmpty()
                            }
                            appJson.parseToJsonElement(cBody).jsonArray.forEach { el ->
                                val o = el.jsonObject
                                val name = o["name"]?.jsonPrimitive?.content.orEmpty().lowercase()
                                val dl = o["download_url"]?.jsonPrimitive?.content.orEmpty()
                                if (dl.isNotBlank() && listOf("v2", "sub", "vless", "config", "node", "link").any { name.contains(it) }) {
                                    candidates[dl] = "GitHub $full/$name"
                                }
                            }
                        }
                    }
                    log("GitHub discovery found ${candidates.size - SEED_FEEDS.size - candidateUrls.size} repo-derived URLs")
                } catch (e: Exception) {
                    log("GitHub repo discovery skipped: ${e.message?.take(80)}")
                }
            }

            webJob.await()
            ghJob.await()

            val list = candidates.keys.toList().take(maxUrlsToVerify)
            _state.value = _state.value.copy(totalCandidates = list.size, phase = "Fetching and verifying subscription lists…")
            log("Verifying ${list.size} candidate subscription URLs (cache-first, TTL 10 min)…")

            val sem = Semaphore(8)
            val hits = coroutineScope {
                list.map { url ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            try { fetchAndScore(url, candidates[url] ?: "Web search") } catch (_: Exception) { null }
                        }
                    }
                }.awaitAll().filterNotNull()
            }.sortedWith(compareByDescending<SubFeedHit> { it.reachableCount }.thenBy { it.medianTcpMs })

            val allNodes = mutableListOf<VerifiedNodeHit>()
            for (h in hits.take(12)) {
                val body = fetchBody(h.url, useCache = true) ?: continue
                val parsed = SubscriptionParser.parseSubscription(body).servers
                val rawLinks = body.lineSequence().map { it.trim() }.filter { it.startsWith("vless://") || it.startsWith("vmess://") || it.startsWith("trojan://") || it.startsWith("ss://") }.toList()
                val rankedTcp = raceTcpParsed(parsed.map { Triple(it.address, it.port, it) }.take(60), 24)
                rankedTcp.take(20).forEach { (host, port, ms, srv) ->
                    val link = rawLinks.firstOrNull { it.contains(host) } ?: ""
                    allNodes.add(VerifiedNodeHit(srv.name.take(40), srv.protocol, host, port, ms, link, h.url))
                }
            }

            val mergedFeeds = hits.groupBy { it.url }.map { (_, l) -> l.first() }.sortedWith(compareByDescending<SubFeedHit> { it.reachableCount }.thenBy { it.medianTcpMs })
            _state.value = _state.value.copy(
                running = false, phase = "Done: ${mergedFeeds.size} verified feeds, ${allNodes.size} reachable nodes",
                feeds = mergedFeeds, nodes = allNodes.distinctBy { "${it.host}:${it.port}:${it.protocol}" }.sortedBy { it.latencyMs }.take(120)
            )
            log("Hunter finished: ${mergedFeeds.size} working subscription feeds found.")
            Result.success(mergedFeeds)
        } catch (ce: CancellationException) {
            _state.value = _state.value.copy(running = false, phase = "Cancelled")
            throw ce
        } catch (e: Throwable) {
            _state.value = _state.value.copy(running = false, phase = "Failed", error = e.message)
            log("Subscription hunter failed: ${e.message}")
            Result.failure(e)
        } }
    }

    fun cancel() {
        // Coroutine cancellation via flag
        _state.value = _state.value.copy(running = false, phase = "Cancelled")
    }

    private fun looksLikeSubUrl(u: String): Boolean {
        val l = u.lowercase()
        if (l.contains("github.com/") && !l.contains("/raw/") && l.endsWith("v2rayfree") || (l.contains("github.com/") && l.count { it == '/' } > 4)) return true
        return listOf("sub", "v2ray", "vless", "vmess", "clash", ".txt", "raw.githubusercontent").any { l.contains(it) } && !l.endsWith(".png") && !l.endsWith(".jpg")
    }

    private suspend fun fetchAndScore(url: String, source: String): SubFeedHit? {
        val body = fetchBody(url, useCache = true) ?: return null
        synchronized(_state) {
            _state.value = _state.value.copy(scannedUrls = _state.value.scannedUrls + 1)
        }
        val parsed = SubscriptionParser.parseSubscription(body).servers
        val shardLinks = ShardPoolBuilder.parseLinks(body)
        val count = maxOf(parsed.size, shardLinks.size)
        if (count < 3) {
            log("Skipped ${url.take(60)}: only $count parseable nodes")
            return null
        }
        val tcpTargets = if (parsed.isNotEmpty()) parsed.map { Triple(it.address, it.port, it.protocol) } else shardLinks.map { Triple(it.host, it.port, it.protocol) }
        val lat = raceTcpHosts(tcpTargets.take(50), 24)
        val median = lat.map { it.second }.sorted().let { if (it.isEmpty()) 9999L else it[it.size / 2] }
        val protos = tcpTargets.map { it.third }.distinct().take(4)
        val names = parsed.take(3).map { it.name }.ifEmpty { shardLinks.take(3).map { it.name } }
        val hit = SubFeedHit(url, source, count, lat.size, median, protos, names)
        if (lat.isNotEmpty()) {
            _state.value = _state.value.copy(feeds = (_state.value.feeds.filter { it.url != url } + hit).sortedByDescending { it.reachableCount })
            log("✓ $url → $count nodes, ${lat.size} TCP-reachable (median ${median}ms)")
            return hit
        } else {
            log("Skipped $url: 0 of $count nodes reachable via TCP")
            return null
        }
    }

    suspend fun fetchBody(url: String, useCache: Boolean): String? = withContext(Dispatchers.IO) {
        if (useCache) cache.get("sub_body", url)?.let { return@withContext it }
        try {
            val resp = client(16).newCall(
                Request.Builder().url(url)
                    .header("User-Agent", "AetherControlCenter/1.4 (Xray subscription client)")
                    .header("Accept", "text/plain, */*")
                    .build()
            ).awaitResponse()
            resp.use { r ->
                if (!r.isSuccessful) return@withContext null
                val bytes = r.body?.bytes() ?: return@withContext null
                if (bytes.size > 4 * 1024 * 1024) return@withContext null
                val text = String(bytes, Charsets.UTF_8)
                cache.put("sub_body", url, text, 10 * 60_000L, r.header("ETag").orEmpty(), r.header("Last-Modified").orEmpty())
                text
            }
        } catch (_: Exception) { null }
    }

    private suspend fun raceTcpHosts(targets: List<Triple<String, Int, String>>, limit: Int): List<Pair<String, Long>> = coroutineScope {
        val sem = Semaphore(limit)
        targets.map { (h, p, _) ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val t0 = System.currentTimeMillis()
                    val ok = runCatching { Socket().use { it.connect(InetSocketAddress(h, p), 2200) }; true }.getOrDefault(false)
                    if (ok) Pair("$h:$p", System.currentTimeMillis() - t0) else null
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.second }
    }

    private suspend fun <T> raceTcpParsed(items: List<Triple<String, Int, T>>, limit: Int): List<TcpHit<T>> = coroutineScope {
        val sem = Semaphore(limit)
        items.map { (h, p, item) ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val t0 = System.currentTimeMillis()
                    val ok = runCatching { Socket().use { it.connect(InetSocketAddress(h, p), 2200) }; true }.getOrDefault(false)
                    if (ok) TcpHit(h, p, System.currentTimeMillis() - t0, item) else null
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.ms }
    }

    private data class TcpHit<T>(val host: String, val port: Int, val ms: Long, val item: T)

    /** Explicit user-triggered import of a discovered subscription feed into SubscriptionService. */
    suspend fun importSubscription(name: String, url: String): Result<Int> =
        subscriptionService.addSubscription(name, url, autoUpdate = true, intervalHours = 24).map { (_, out) -> out.serverCount }

    suspend fun importReachableNodes(nodes: List<VerifiedNodeHit>): Result<Int> =
        subscriptionService.importManualConfigs(nodes.mapNotNull { it.link.ifBlank { null } }.joinToString("\n")).map { it }
}
