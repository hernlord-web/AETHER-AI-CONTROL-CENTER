package com.aether.controlcenter.ai

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.ApiProfileEntity
import com.aether.controlcenter.network.SubFeedHit
import com.aether.controlcenter.network.SubscriptionHunterEngine
import com.aether.controlcenter.util.CacheEngine
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

private val Context.discoveryPrefs by preferencesDataStore(name = "aether_discovery_permissions")

data class DiscoveryPermissions(
    val granted: Boolean = false,
    val allowWebSearch: Boolean = false,
    val allowNetworkTests: Boolean = false,
    val autoImportResults: Boolean = false
)

enum class DiscoveryMode { FREE_AI_API, V2RAY_SUB }

@kotlinx.serialization.Serializable
data class FoundFreeApi(
    val baseUrl: String,
    val model: String,
    val provider: String = "OPENAI",
    val modelsHttp: Int = 0,
    val chatHttp: Int = 0,
    val working: Boolean = false,
    val needsKey: Boolean = false,
    val latencyMs: Long = 0L,
    val sampleReply: String = "",
    val note: String = ""
)

data class ActiveDiscoveryState(
    val running: Boolean = false,
    val mode: String = DiscoveryMode.FREE_AI_API.name,
    val phase: String = "Idle",
    val brainUsed: String = "",
    val round: Int = 0,
    val apis: List<FoundFreeApi> = emptyList(),
    val feeds: List<SubFeedHit> = emptyList(),
    val summary: String = "",
    val logs: List<String> = emptyList(),
    val error: String? = null
)

/**
 * Active Search engine: an LLM (local GGUF brain when requested/available, otherwise the configured
 * API/GGUF brain) plans search queries and candidate endpoints, searches the web, extracts candidate
 * Free OpenAI-compatible API bases or V2Ray subscriptions, and actively verifies them.
 *
 * Strictly permission-gated: never searches, tests endpoints, or imports results without explicit user scopes.
 */
class ActiveDiscoveryEngine(
    private val context: Context,
    private val db: AetherDatabase,
    private val llmCompletion: LlmCompletionService,
    private val webSearch: WebSearchService,
    private val remoteLlm: RemoteLlmClient,
    private val subHunter: SubscriptionHunterEngine,
    private val modelManager: ModelManagerService,
    private val cache: CacheEngine,
    private val proxyProvider: () -> java.net.Proxy? = { null }
) {
    private val kGranted = booleanPreferencesKey("perm_granted")
    private val kWeb = booleanPreferencesKey("perm_web_search")
    private val kTest = booleanPreferencesKey("perm_network_tests")
    private val kAuto = booleanPreferencesKey("perm_auto_import")

    private val _permissions = MutableStateFlow(DiscoveryPermissions())
    val permissions: StateFlow<DiscoveryPermissions> = _permissions.asStateFlow()

    private val _state = MutableStateFlow(ActiveDiscoveryState())
    val state: StateFlow<ActiveDiscoveryState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val startMutex = Mutex()

    init {
        scope.launch {
            context.discoveryPrefs.data.collect { p ->
                _permissions.value = DiscoveryPermissions(
                    granted = p[kGranted] ?: false,
                    allowWebSearch = p[kWeb] ?: false,
                    allowNetworkTests = p[kTest] ?: false,
                    autoImportResults = p[kAuto] ?: false
                )
            }
        }
    }

    suspend fun grantPermissions(allowWebSearch: Boolean, allowNetworkTests: Boolean, autoImportResults: Boolean) {
        require(allowWebSearch || allowNetworkTests) { "Enable at least Web Search or Network Verification permission" }
        context.discoveryPrefs.edit {
            it[kGranted] = true
            it[kWeb] = allowWebSearch
            it[kTest] = allowNetworkTests
            it[kAuto] = autoImportResults
        }
        _permissions.value = DiscoveryPermissions(true, allowWebSearch, allowNetworkTests, autoImportResults)
    }

    suspend fun revokePermissions() {
        context.discoveryPrefs.edit {
            it[kGranted] = false; it[kWeb] = false; it[kTest] = false; it[kAuto] = false
        }
        _permissions.value = DiscoveryPermissions()
        if (_state.value.running) cancel()
    }

    private fun log(msg: String) {
        _state.value = _state.value.copy(logs = (_state.value.logs + msg.take(260)).takeLast(160))
    }

    fun start(
        mode: DiscoveryMode,
        userHint: String = "",
        preferGgufBrain: Boolean = true,
        apiKeyForKeyless: String = ""
    ): Result<Unit> {
        val perms = _permissions.value
        if (!perms.granted) return Result.failure(SecurityException("User permission required. Grant Active Search permissions first."))
        if (!perms.allowWebSearch && !perms.allowNetworkTests) {
            return Result.failure(SecurityException("Enable at least Web Search or Endpoint Verification permission."))
        }
        if (_state.value.running) return Result.failure(IllegalStateException("Active search is already running."))

        _state.value = ActiveDiscoveryState(running = true, mode = mode.name, phase = "Starting LLM planner…")
        job = scope.launch {
            try {
                runSearch(mode, userHint, preferGgufBrain, apiKeyForKeyless, perms)
            } catch (ce: CancellationException) {
                _state.value = _state.value.copy(running = false, phase = "Cancelled by user")
                log("Cancelled.")
                throw ce
            } catch (t: Throwable) {
                _state.value = _state.value.copy(running = false, phase = "Error: ${t.message?.take(100)}", error = t.message)
                log("Error: ${t.message}")
            }
        }
        return Result.success(Unit)
    }

    fun cancel() {
        job?.cancel()
        _state.value = _state.value.copy(running = false, phase = "Cancelled")
    }

    private suspend fun runSearch(
        mode: DiscoveryMode,
        userHint: String,
        preferGgufBrain: Boolean,
        keyForFreeApi: String,
        perms: DiscoveryPermissions
    ) {
        // --- 1. LLM planner brain (GGUF preferred) ---
        _state.value = _state.value.copy(phase = "Asking LLM brain to plan search…")
        val hasGguf = modelManager.hasImportedModels()
        val useLocal = preferGgufBrain && hasGguf
        var brainLabel = if (useLocal) "Local GGUF (llama.cpp)" else "Active LLM backend"
        log(if (useLocal) "LLM brain: local GGUF engine (loading model if needed)…" else "LLM brain: configured backend (no local GGUF loaded)")

        val goal = if (mode == DiscoveryMode.FREE_AI_API)
            "find genuinely free OpenAI-compatible LLM API endpoints (ideally keyless free tiers such as Pollinations text API, or free-tier providers like OpenRouter/Groq/Cerebras/Mistral free models). User hint: ${userHint.ifBlank { "free AI chat API that works now" }}"
        else
            "find fresh working V2Ray/Xray subscription URLs (vless/vmess/trojan/ss, base64 or plain) and raw GitHub feed links. User hint: ${userHint.ifBlank { "fresh free V2Ray subscriptions" }}"

        val plannerPrompt = """You are a web discovery planner for an Android VPN/AI app. Goal: $goal.
Return ONLY compact JSON on one line, no markdown, with this exact shape:
{"queries":["search query 1","search query 2","search query 3","search query 4"],"urls":["https://..."],"apis":[{"baseUrl":"https://host/v1","model":"model-name"}]}
Rules: queries must be concise web search queries; urls must be real candidate URLs you know or infer; apis should list OpenAI-compatible base URLs ending in /v1 or /openai if goal is AI APIs (empty array otherwise)."""

        val planText: String = runCatching {
            llmCompletion.complete(plannerPrompt, systemPrompt = "Output strict JSON only.", useWebSearch = false, maxTokensOverride = 420, forceLocalGguf = useLocal, preferDirectUserLanguage = false)
        }.recoverCatching { e ->
            if (useLocal) {
                log("GGUF brain error (${e.message?.take(80)}); falling back to active API/LLM brain")
                brainLabel = "API/LLM fallback brain"
                llmCompletion.complete(plannerPrompt, systemPrompt = "Output strict JSON only.", useWebSearch = false, maxTokensOverride = 420, forceLocalGguf = false, preferDirectUserLanguage = false)
            } else throw e
        }.getOrElse {
            log("LLM planner unavailable: ${it.message?.take(90)} — using built-in discovery seed queries")
            "{}"
        }

        val planObj = runCatching {
            val s = planText.indexOf('{')
            val e = planText.lastIndexOf('}')
            if (s >= 0 && e > s) appJson.parseToJsonElement(planText.substring(s, e + 1)).jsonObject else null
        }.getOrNull()

        val llmQueries = planObj?.get("queries")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { q -> q.length > 3 } }?.take(4).orEmpty()
        val llmUrls = planObj?.get("urls")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { u -> u.startsWith("http") } }?.take(12).orEmpty()
        val llmApis = planObj?.get("apis")?.jsonArray?.mapNotNull { el ->
            runCatching {
                val o = el.jsonObject
                (o["baseUrl"] ?: o["base_url"])?.jsonPrimitive?.contentOrNull?.let { b -> Pair(b, o["model"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
            }.getOrNull()
        }.orEmpty()

        _state.value = _state.value.copy(brainUsed = brainLabel)
        log("LLM planner produced ${llmQueries.size} queries, ${llmUrls.size} URLs, ${llmApis.size} API candidates.")

        if (mode == DiscoveryMode.FREE_AI_API) {
            val candidates = LinkedHashMap<String, String>() // baseUrl -> suggested model
            // Verified keyless free OpenAI-compatible endpoint
            candidates["https://text.pollinations.ai/openai"] = "openai"
            llmApis.forEach { (b, m) -> if (b.startsWith("http")) candidates[normalizeApiBase(b)] = m }
            llmUrls.forEach { u -> extractApiBases(u + " ").forEach { b -> candidates.putIfAbsent(b, "") } }

            if (perms.allowWebSearch) {
                val queries = (llmQueries + listOf(
                    "free OpenAI compatible API no API key chat completions",
                    "Pollinations AI OpenAI API endpoint free models",
                    "free tier LLM API base url v1 chat completions without credit card"
                )).distinct().take(6)
                _state.value = _state.value.copy(phase = "Searching web for free AI APIs…")
                for (q in queries) {
                    currentCoroutineContext().ensureActive()
                    val results = runCatching { webSearch.search(q, limit = 6) }.getOrDefault(emptyList())
                    log("Web search '$q' → ${results.size} hits")
                    for (r in results) {
                        extractApiBases(r.url).forEach { candidates.putIfAbsent(it, "") }
                        extractApiBases(r.snippet).forEach { candidates.putIfAbsent(it, "") }
                        // Fetch promising API docs pages to harvest base URLs (respect permission to fetch pages via search scope)
                        if (candidates.size < 18 && (r.url.contains("pollinations") || r.url.contains("github") || r.snippet.contains("/v1"))) {
                            fetchAndExtractApiBases(r.url)?.forEach { candidates.putIfAbsent(it, "") }
                        }
                    }
                    _state.value = _state.value.copy(phase = "Web search complete (${candidates.size} API candidates)", apis = _state.value.apis)
                }
            } else {
                log("Web search not permitted — testing LLM-suggested & seed API endpoints only.")
            }

            val toTest = candidates.entries.toList().take(22)
            _state.value = _state.value.copy(phase = "Testing ${toTest.size} candidate API endpoints…")
            val sem = Semaphore(4)
            val tested = coroutineScope {
                toTest.map { (base, modelHint) ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            testApiEndpoint(base, modelHint, canTestChat = perms.allowNetworkTests, apiKey = keyForFreeApi)
                        }
                    }
                }.awaitAll().filterNotNull().sortedWith(compareByDescending<FoundFreeApi> { it.working }.thenBy { it.needsKey }.thenBy { it.latencyMs })
            }
            _state.value = _state.value.copy(apis = tested, phase = "API discovery finished (${tested.count { it.working }} working)")
            for (api in tested) {
                log(if (api.working) "✓ WORKING: ${api.baseUrl} model=${api.model} (${api.latencyMs}ms)${if (api.needsKey) " [needs API key]" else " [NO KEY NEEDED]"}" else "✗ ${api.baseUrl}: ${api.note.take(80)}")
            }

            if (perms.autoImportResults) {
                var added = 0
                val existing = db.apiProfileDao().listAll()
                for (api in tested.filter { it.working }) {
                    if (existing.none { it.baseUrl.trimEnd('/') == api.baseUrl.trimEnd('/') && it.model == api.model }) {
                        saveFoundApi(api, makeActive = existing.none { it.isActive })
                        added++
                    }
                }
                log("Auto-import permission granted: saved $added new API profiles.")
            }

            _state.value = _state.value.copy(phase = "Summarizing results with LLM…")
            val brief = tested.take(5).joinToString("\n") { "- ${it.baseUrl} model=${it.model} working=${it.working} needsKey=${it.needsKey} (${it.latencyMs}ms)" }
            val sum = runCatching {
                llmCompletion.complete(
                    "User searched for free AI API endpoints. Verified results:\n$brief\nWrite a 3-sentence helpful summary in the user's language (hint language if given: ${userHint.take(60)}), naming the best working option and whether an API key is required.",
                    useWebSearch = false, maxTokensOverride = 180, forceLocalGguf = useLocal
                )
            }.getOrDefault(defaultSummary(tested))
            _state.value = _state.value.copy(running = false, phase = "Done", summary = sum)
        } else {
            // V2Ray subscription hunt
            _state.value = _state.value.copy(phase = "Hunting V2Ray subscriptions (web + GitHub + LLM leads)…")
            val feeds = runCatching {
                subHunter.searchSubscriptions(
                    extraQueries = llmQueries, candidateUrls = llmUrls,
                    runWebSearch = perms.allowWebSearch
                ).getOrThrow()
            }.getOrElse { e ->
                log("Subscription hunt stopped: ${e.message}")
                emptyList()
            }
            _state.value = _state.value.copy(feeds = feeds)

            if (perms.autoImportResults) {
                var imported = 0
                for (f in feeds.take(3)) {
                    val r = subHunter.importSubscription("Hunter: ${f.url.substringAfterLast('/').take(22)}", f.url)
                    if (r.isSuccess) imported++ else log("Auto-import failed for ${f.url.take(50)}: ${r.exceptionOrNull()?.message?.take(80)}")
                }
                log("Auto-import permission granted: imported $imported subscription feeds.")
            }

            val brief = feeds.take(5).joinToString("\n") { f -> "- ${f.url} (${f.nodeCount} nodes, ${f.reachableCount} reachable, ~${f.medianTcpMs}ms)" }
            val sum = if (brief.isNotBlank()) {
                runCatching {
                    llmCompletion.complete(
                        "The V2Ray subscription hunter verified these subscription feeds:\n$brief\nSummarize in 2-3 short sentences which feeds have the most reachable nodes and remind the user to tap Import then Connect. Reply in the language of: ${userHint.ifBlank { "English" }}",
                        useWebSearch = false, maxTokensOverride = 180, forceLocalGguf = useLocal
                    )
                }.getOrDefault("Found ${feeds.size} verified subscription feeds with reachable nodes. Tap Import on a feed to add it to Subscription Management.")
            } else "No verified subscription feeds found in this run. Try again on Wi-Fi or without proxy restrictions."

            _state.value = _state.value.copy(running = false, phase = "Done", summary = sum)
        }
    }

    private fun defaultSummary(tested: List<FoundFreeApi>): String {
        val best = tested.firstOrNull { it.working && !it.needsKey } ?: tested.firstOrNull { it.working }
        return if (best != null) {
            "Best working free endpoint: ${best.baseUrl} (model ${best.model})" + if (best.needsKey) " — requires an API key (free tier)." else " — works with NO API key! Tap 'Save & Activate' to use it immediately in AI Studio."
        } else "No endpoint passed verification this round. Check proxy/VPN connection or tap Test on any saved API profile."
    }

    private fun normalizeApiBase(raw: String): String {
        var b = raw.trim().trimEnd('/').removeSuffix("/chat/completions").trimEnd('/')
        b = b.removeSuffix("/models").trimEnd('/')
        return b
    }

    private fun extractApiBases(text: String): List<String> {
        val out = mutableListOf<String>()
        val re = Regex("https?://[A-Za-z0-9.\\-]+(?::\\d+)?/(?:v1(?:beta)?|openai|api/v1)(?:/[A-Za-z0-9_\\-]*)*")
        for (m in re.findAll(text)) {
            val base = normalizeApiBase(m.value)
            // Strip chat/completions tail already handled; exclude obvious non-API paths
            if (!base.contains("wikipedia") && !base.contains("github.com")) out.add(base)
        }
        return out
    }

    private suspend fun fetchAndExtractApiBases(url: String): List<String>? {
        val cached = cache.get("page_apis", url)
        if (cached != null) return cached.lineSequence().filter { it.isNotBlank() }.toList()
        return withContext(Dispatchers.IO) {
            runCatching {
                val r = HttpClients.proxiedClient(proxyProvider(), 8, 10).newCall(
                    Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                ).awaitResponse()
                r.use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val txt = resp.body?.string().orEmpty().take(300_000)
                    val bases = extractApiBases(txt)
                    cache.put("page_apis", url, bases.joinToString("\n"), 15 * 60_000L)
                    bases
                }
            }.getOrNull()
        }
    }

    private suspend fun testApiEndpoint(baseUrlRaw: String, modelHint: String, canTestChat: Boolean, apiKey: String): FoundFreeApi? = withContext(Dispatchers.IO) {
        val base = normalizeApiBase(baseUrlRaw)
        if (!base.startsWith("http")) return@withContext null
        val cachedKey = "$base|${modelHint}|$canTestChat"
        cache.get("api_test", cachedKey)?.let { cachedJson ->
            runCatching { return@withContext decodeCachedApi(cachedJson) }.getOrNull()
        }
        val client = HttpClients.proxiedBuilder(proxyProvider(), 7, 20).callTimeout(28, TimeUnit.SECONDS).build()
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val t0 = System.currentTimeMillis()
        var model = modelHint.ifBlank { "openai" }
        var modelsCode = 0
        var modelsOk = false
        try {
            val modelsReq = Request.Builder().url("$base/models").header("Accept", "application/json").apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }.get().build()
            client.newCall(modelsReq).awaitResponse().use { r ->
                modelsCode = r.code
                val body = r.body?.string().orEmpty()
                if (r.isSuccessful) {
                    runCatching {
                        val arr = appJson.parseToJsonElement(body).jsonObject["data"]?.jsonArray
                        val ids = arr?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }.orEmpty()
                        if (ids.isNotEmpty() && (modelHint.isBlank() || modelHint !in ids)) {
                            model = ids.firstOrNull { it.contains("openai") || it.contains("free") || it.contains("gemma") || it.contains("llama") } ?: ids.first()
                        }
                        modelsOk = true
                    }
                }
            }
        } catch (_: Exception) {}

        if (!canTestChat) {
            val res = FoundFreeApi(base, model, modelsHttp = modelsCode, working = modelsOk, needsKey = false, latencyMs = System.currentTimeMillis() - t0, note = "Models endpoint checked; enable Endpoint Verification to run a chat test")
            cache.put("api_test", cachedKey, appJson.encodeToString(FoundFreeApi.serializer(), res), 10 * 60_000L)
            return@withContext res
        }

        val body = buildJsonObject {
            put("model", model)
            put("stream", false)
            put("max_tokens", 16)
            put("temperature", 0.2)
            putJsonArray("messages") { addJsonObject { put("role", "user"); put("content", "Reply with exactly: OK") } }
        }.toString()
        var chatCode = 0
        var chatOk = false
        var needsKey = false
        var sample = ""
        var note = ""
        try {
            val rb = Request.Builder().url("$base/chat/completions").header("Content-Type", "application/json").post(body.toRequestBody(jsonMedia))
            if (apiKey.isNotBlank()) rb.header("Authorization", "Bearer $apiKey")
            client.newCall(rb.build()).awaitResponse().use { r ->
                chatCode = r.code
                val txt = r.body?.string().orEmpty()
                when {
                    r.isSuccessful -> {
                        sample = parseReplyText(txt).take(60)
                        chatOk = sample.isNotBlank() || txt.contains("choices")
                    }
                    r.code == 401 || r.code == 403 -> { needsKey = true; note = "API requires a key (HTTP ${r.code})" }
                    else -> note = "Chat HTTP $r.code: ${txt.take(90)}"
                }
            }
        } catch (e: Exception) {
            note = e.message?.take(100) ?: "timeout"
        }
        // A provider where /models returned 401/403 definitely needs a key even if chat timed out
        if (modelsCode in listOf(401, 403)) needsKey = true
        val working = chatOk || (modelsOk && !needsKey && chatCode == 200)
        val res = FoundFreeApi(
            baseUrl = base, model = model, modelsHttp = modelsCode, chatHttp = chatCode,
            working = working, needsKey = needsKey, latencyMs = System.currentTimeMillis() - t0,
            sampleReply = sample, note = if (working && !needsKey) "Verified chat completion OK${if (sample.isNotBlank()) ": \"$sample\"" else ""}" else note.ifBlank { if (needsKey) "Needs API key" else "Not verified" }
        )
        if (res.working) cache.put("api_test", cachedKey, appJson.encodeToString(FoundFreeApi.serializer(), res), 10 * 60_000L)
        return@withContext res
    }

    private fun parseReplyText(txt: String): String {
        return runCatching {
            if (txt.trimStart().startsWith("data:")) {
                txt.lineSequence().firstNotNullOfOrNull { l ->
                    val p = l.removePrefix("data:").trim()
                    if (p.isBlank() || p == "[DONE]") return@firstNotNullOfOrNull null
                    appJson.parseToJsonElement(p).jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                }.orEmpty()
            } else {
                appJson.parseToJsonElement(txt).jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
            }
        }.getOrDefault("")
    }

    private fun decodeCachedApi(json: String): FoundFreeApi = appJson.decodeFromString(FoundFreeApi.serializer(), json)

    suspend fun saveFoundApi(found: FoundFreeApi, makeActive: Boolean = false, apiKey: String? = null): ApiProfileEntity {
        val prof = ApiProfileEntity(
            id = UUID.randomUUID().toString(),
            name = "${if (found.needsKey) "API" else "Free"} ${UriHostLabel.hostLabel(found.baseUrl)} (${found.model.take(16)})",
            provider = found.provider,
            baseUrl = found.baseUrl,
            model = found.model,
            maxTokens = 1024,
            temperature = 0.7f,
            isActive = makeActive
        )
        return llmCompletion.saveApiProfile(prof, apiKey?.takeIf { it.isNotBlank() })
    }

    fun activeApiProfilesFlow() = db.apiProfileDao().observeAll()

    private object UriHostLabel {
        fun hostLabel(u: String): String = runCatching { java.net.URI(u).host?.removePrefix("www.") ?: u.take(16) }.getOrDefault(u.take(16))
    }
}
