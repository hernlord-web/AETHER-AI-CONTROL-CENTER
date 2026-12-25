package com.aether.controlcenter.engine

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import com.aether.controlcenter.ai.*
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.ApiProfileEntity
import com.aether.controlcenter.data.db.ModelEntity

import com.aether.controlcenter.monitor.*
import com.aether.controlcenter.network.SubFeedHit
import com.aether.controlcenter.network.SubscriptionHunterEngine
import com.aether.controlcenter.network.VerifiedNodeHit
import com.aether.controlcenter.util.CacheEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.charset.Charset
import java.net.Socket
import java.net.InetSocketAddress

class GgufRuntimeEngine(private val modelManager: ModelManagerService, private val aiEngine: AIModelEngine) {
    val state get() = aiEngine.state
    suspend fun startRuntime(): Result<String> = modelManager.startLlamaEngine()
    suspend fun stopRuntime(): Result<Unit> = modelManager.unload()
    suspend fun loadModel(id: String): Result<Unit> = modelManager.load(id)
}

class ModelImportEngine(private val modelManager: ModelManagerService) {
    suspend fun importUri(uri: Uri): Result<ModelEntity> = modelManager.importFromUri(uri)
    suspend fun importPath(path: String): Result<ModelEntity> = modelManager.importFromFilePath(path)
}

class ModelSamplingEngine(private val modelManager: ModelManagerService) {
    fun validationError(contextSize: Int, threads: Int, maxTokens: Int): String? = when {
        contextSize !in 512..32768 -> "Context size must be between 512 and 32768"
        threads !in 1..16 -> "Threads must be between 1 and 16"
        maxTokens !in 16..8192 -> "Max tokens must be between 16 and 8192"
        else -> null
    }
    suspend fun apply(model: ModelEntity, contextSize: Int, threads: Int, maxTokens: Int, temperature: Float, topP: Float, topK: Int, repeatPenalty: Float) =
        modelManager.updateRuntimeConfig(model, contextSize, threads, maxTokens, temperature, topP, topK, repeatPenalty)
}

class ActiveFreeApiEngine(private val active: ActiveDiscoveryEngine) {
    val state get() = active.state
    val permissions get() = active.permissions
    fun start(userHint: String = "", preferGguf: Boolean = true) = active.start(DiscoveryMode.FREE_AI_API, userHint, preferGguf)
    fun cancel() = active.cancel()
    suspend fun saveApi(found: FoundFreeApi, activate: Boolean, key: String? = null) = active.saveFoundApi(found, activate, key)
}

class V2RaySubscriptionEngine(private val subHunter: SubscriptionHunterEngine) {
    val state get() = subHunter.state
    suspend fun hunt(maxUrls: Int = 22, runWebSearch: Boolean = true): Result<List<SubFeedHit>> =
        subHunter.searchSubscriptions(maxUrlsToVerify = maxUrls, runWebSearch = runWebSearch)
    suspend fun importFeed(name: String, url: String): Result<Int> = subHunter.importSubscription(name, url)
    suspend fun importNodes(nodes: List<VerifiedNodeHit>): Result<Int> = subHunter.importReachableNodes(nodes)
}

class NodeTcpRaceEngine {
    data class ReachableNode(val host: String, val port: Int, val latencyMs: Long)

    suspend fun race(hostPorts: List<Pair<String, Int>>, concurrency: Int = 32, timeoutMs: Int = 2000): List<ReachableNode> = coroutineScope {
        val sem = Semaphore(concurrency.coerceIn(1, 128))
        hostPorts.distinct().map { (host, port) ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val t0 = System.currentTimeMillis()
                    runCatching {
                        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
                        ReachableNode(host, port, System.currentTimeMillis() - t0)
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.latencyMs }
    }
}

class ApiProfileEngine(private val db: AetherDatabase, private val llm: LlmCompletionService, private val remote: RemoteLlmClient) {
    fun profiles() = db.apiProfileDao().observeAll()
    suspend fun save(profile: ApiProfileEntity, plainKey: String? = null): ApiProfileEntity = llm.saveApiProfile(profile, plainKey)
    suspend fun test(baseUrl: String, provider: String, model: String, apiKey: String) = remote.testProfile(baseUrl, provider, model, apiKey)
    suspend fun setBackend(mode: String, webSearch: Boolean? = null) = llm.updateSettings(backendMode = mode, webSearchEnabled = webSearch)
}

class WebSearchEngine(private val webSearch: WebSearchService) {
    suspend fun search(query: String, limit: Int = 6) = webSearch.search(query, limit)
}

/** Standalone charset detection & decoding engine (UTF-8/16 BOM, Content-Type header, HTML meta). */
class CharsetDecodeEngine {
    fun detect(bytes: ByteArray, contentType: String?): Charset {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return Charsets.UTF_8
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return Charsets.UTF_16LE
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        Regex("charset=\\s*[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(contentType.orEmpty())?.let { m ->
            runCatching { return Charset.forName(m.groupValues[1]) }
        }
        val head = String(bytes, 0, minOf(bytes.size, 8192), Charsets.ISO_8859_1)
        Regex("<meta[^>]+charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head)?.let { m ->
            runCatching { return Charset.forName(m.groupValues[1]) }
        }
        return Charsets.UTF_8
    }

    fun decode(bytes: ByteArray, contentType: String?): Pair<String, String> {
        val cs = detect(bytes, contentType)
        val offset = if (bytes.size >= 3 && cs == Charsets.UTF_8 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        return String(bytes, offset, bytes.size - offset, cs) to cs.name()
    }
}

class AreaSelectorEngine {
    fun parseSelection(json: String): List<Pair<com.aether.controlcenter.monitor.TargetDescriptor, Boolean>> = runCatching { parseSelectorPayload(json) }.getOrDefault(emptyList())
    fun countSelected(json: String): Int = parseSelection(json).size
    fun jsSetEnabled(enabled: Boolean, boxMode: Boolean = false): String =
        "(window.__aether ? (window.__aether.enable(${enabled}), window.__aether.enableBox(${boxMode}), 'ok') : 'no-bridge')"
}

class DomCaptureEngine(private val context: Context) {
    suspend fun captureRendered(url: String, desktop: Boolean = false, timeoutMs: Long = 40_000L): String? =
        HeadlessWebViewChecker.renderHtml(context, url, timeoutMs = timeoutMs, desktop = desktop)
}

class MonitorScheduleEngine(context: Context) {
    private val store = MonitorSettingsStore(context)
    val prefs = store.settings
    suspend fun update(transform: (MonitorPrefs) -> MonitorPrefs): MonitorPrefs = store.update(transform)
    fun supportedLanguages(): List<String> = listOf("en", "fa", "ar", "tr", "ru", "zh", "fr", "de", "es", "hi")
}

class RingtoneEngine(private val context: Context) {
    fun buildPickerIntent(currentUri: String): Intent {
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Notification Ringtone")
        if (currentUri.isNotBlank()) runCatching { i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(currentUri)) }
        return i
    }
    fun titleFor(uriString: String): String = runCatching {
        if (uriString.isBlank()) "Default (Alpha)" else RingtoneManager.getRingtone(context, Uri.parse(uriString))?.getTitle(context) ?: uriString
    }.getOrDefault(uriString)
}
