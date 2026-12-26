package com.aether.controlcenter.ui.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.EngineState
import com.aether.controlcenter.bot.AutomationForegroundService
import com.aether.controlcenter.bot.BotDraft
import com.aether.controlcenter.data.db.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

open class BaseVm(protected val graph: AppGraph) : ViewModel() {
    protected val _toast = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    protected fun show(msg: String) {
        com.aether.controlcenter.ui.ToastBus.messages.tryEmit(msg)
        viewModelScope.launch { _toast.emit(msg) }
    }

    protected fun reportError(prefix: String, t: Throwable?) {
        show("$prefix: ${t?.message ?: "Unknown error"}")
    }

    fun presentResult(result: Result<*>, okMessage: String, errorPrefix: String = "Operation failed") {
        result.onSuccess { show(okMessage) }.onFailure { reportError(errorPrefix, it) }
    }
}

class DashboardViewModel(graph: AppGraph, private val app: Application) : BaseVm(graph) {
    val models: StateFlow<List<ModelEntity>> = graph.db.modelDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val engine: StateFlow<EngineState> = graph.aiEngine.state
    val bots: StateFlow<List<BotEntity>> = graph.db.botDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val personas: StateFlow<List<PersonaEntity>> = graph.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val queueCounts: StateFlow<Map<String, Int>> = graph.queueEngine.counts
        .map { list -> list.associate { it.status to it.count } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val queueRuntime = graph.queueEngine.runtime
    val automationRuntime = graph.botManager.runtime
    val vpnState = com.aether.controlcenter.network.AetherVpnService.state
    val netStatuses = graph.networkManager.statuses
    val monitorSites: StateFlow<List<MonitorSiteEntity>> = graph.db.monitorDao().observeSites()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recentChanges: StateFlow<List<ChangeEventEntity>> = graph.db.monitorDao().observeChanges(10)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private fun runBusy(key: String, block: suspend () -> Unit) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = key
            try { block() } catch (e: Exception) { reportError("Action failed", e) } finally { _busy.value = null }
        }
    }

    fun startLlamaEngine() = runBusy("llama_init") {
        graph.modelManager.startLlamaEngine().onFailure { throw it }.getOrThrow()
        show("llama.cpp native engine initialized and ready")
    }

    fun loadModel(modelId: String? = null) = runBusy("model") {
        val id = modelId ?: models.value.firstOrNull()?.id
        if (id == null) { show("Import a GGUF model first in Model Library"); return@runBusy }
        presentResult(graph.modelManager.load(id), "Model loaded: ${engine.value.modelName}", "Model load failed")
    }

    fun unloadModel() = runBusy("unload") {
        presentResult(graph.modelManager.unload(), "Model unloaded", "Unload failed")
    }

    fun startAutomation() = runBusy("auto") {
        val allBots = dbBotsNow()
        if (allBots.isEmpty()) { show("Add a bot in Bot Manager before starting automation"); return@runBusy }
        allBots.filter { !it.active }.forEach { graph.botManager.setBotActive(it.id, true) }
        graph.queueEngine.resumeQueue()
        AutomationForegroundService.start(app)
        graph.botManager.setServiceRunning(true)
        show("Automation started: ${allBots.size} bot(s), persistent queue active")
    }

    fun pauseAutomation() = runBusy("pause") {
        graph.botManager.pauseAll()
        AutomationForegroundService.stop(app)
        show("Automation paused")
    }

    private suspend fun dbBotsNow() = graph.db.botDao().listAll()

    fun quickAddBot(name: String, platform: String, token: String) = runBusy("addBot") {
        presentResult(
            graph.botManager.saveBot(BotDraft(platform = platform, name = name.ifBlank { "$platform Bot" }, secret = token, autoReply = true, requireApproval = true)),
            "Bot saved. Test and activate it in Bot Manager.",
            "Add bot failed"
        )
    }

    fun quickAddWebsite(name: String, url: String, interval: Int) = runBusy("addSite") {
        presentResult(graph.webMonitor.addSite(name, url, interval), "Website monitoring target site created", "Add website failed")
    }

    fun quickAddSubscription(name: String, url: String) = runBusy("addSub") {
        graph.subscriptionService.addSubscription(name, url)
            .onSuccess { show("Subscription added and updated: ${it.second.serverCount} servers") }
            .onFailure { reportError("Subscription fetch failed", it) }
    }
}

class ModelLibraryViewModel(graph: AppGraph) : BaseVm(graph) {
    val models: StateFlow<List<ModelEntity>> = graph.db.modelDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val engine: StateFlow<EngineState> = graph.aiEngine.state
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _progress = MutableStateFlow<Float?>(null)
    val importProgress: StateFlow<Float?> = _progress

    fun startLlamaEngine() {
        viewModelScope.launch {
            _busy.value = true
            val r = graph.modelManager.startLlamaEngine()
            r.onSuccess { info -> show("llama.cpp engine started: ${info.take(110)}") }
                .onFailure { reportError("llama.cpp start failed", it) }
            _busy.value = false
        }
    }

    fun importGguf(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true; _progress.value = 0f
            try {
                val r = graph.modelManager.importFromUri(uri) { p -> _progress.value = p }
                r.onSuccess { show("Imported ${it.displayName} (${it.quantization}, ${it.sizeBytes / 1048576} MB)") }
                    .onFailure { reportError("Import GGUF failed", it) }
            } finally { _busy.value = false; _progress.value = null }
        }
    }

    fun importMultiple(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _busy.value = true; _progress.value = 0f
            try {
                val r = graph.modelManager.importMultipleFromUris(uris) { p -> _progress.value = p }
                r.onSuccess { show("Imported ${it.displayName} (${it.quantization}, ${it.sizeBytes / 1048576} MB)") }
                    .onFailure { reportError("Import GGUF failed", it) }
            } finally { _busy.value = false; _progress.value = null }
        }
    }

    fun downloadPreset(preset: com.aether.controlcenter.ai.ModelPreset) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true; _progress.value = 0f
            try {
                val r = graph.modelManager.downloadFromUrl(preset.url, preset.fileName, preset, graph.proxyEngine.effectiveProxy()) { p -> _progress.value = p }
                r.onSuccess { show("Downloaded ${it.displayName} • tap Load to use") }
                    .onFailure { reportError("Model download failed", it) }
            } finally { _busy.value = false; _progress.value = null }
        }
    }

    fun downloadUrl(url: String) {
        if (_busy.value || url.isBlank()) return
        viewModelScope.launch {
            _busy.value = true; _progress.value = 0f
            try {
                val r = graph.modelManager.downloadFromUrl(url.trim(), null, null, graph.proxyEngine.effectiveProxy()) { p -> _progress.value = p }
                r.onSuccess { show("Downloaded & validated ${it.displayName}") }
                    .onFailure { reportError("GGUF URL download failed", it) }
            } finally { _busy.value = false; _progress.value = null }
        }
    }

    fun importPath(path: String) {
        viewModelScope.launch {
            _busy.value = true
            presentResult(graph.modelManager.importFromFilePath(path).map { it.displayName }, "Model validated and imported", "Import failed")
            _busy.value = false
        }
    }

    fun load(id: String) {
        viewModelScope.launch { _busy.value = true; presentResult(graph.modelManager.load(id), "Model loaded", "Load failed"); _busy.value = false }
    }

    fun unload() {
        viewModelScope.launch { _busy.value = true; presentResult(graph.modelManager.unload(), "Model unloaded", "Unload failed"); _busy.value = false }
    }

    fun delete(m: ModelEntity) {
        viewModelScope.launch { presentResult(runCatching { graph.modelManager.delete(m) }, "Model deleted", "Delete failed") }
    }

    fun saveConfig(
        m: ModelEntity, ctx: Int, threads: Int,
        maxTokens: Int = m.maxTokens, temperature: Float = m.temperature,
        topP: Float = m.topP, topK: Int = m.topK, repeatPenalty: Float = m.repeatPenalty
    ) {
        viewModelScope.launch { presentResult(runCatching { graph.modelManager.updateRuntimeConfig(m, ctx, threads, maxTokens, temperature, topP, topK, repeatPenalty) }, "Context, threads and sampling settings saved", "Save failed") }
    }
}

class StudioViewModel(graph: AppGraph, private val app: Application) : BaseVm(graph) {
    val models: StateFlow<List<ModelEntity>> = graph.db.modelDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val personas: StateFlow<List<PersonaEntity>> = graph.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val engine: StateFlow<EngineState> = graph.aiEngine.state
    val queueRuntime = graph.queueEngine.runtime
    val llmSettings: StateFlow<com.aether.controlcenter.ai.LlmSettings> = graph.llmCompletion.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.aether.controlcenter.ai.LlmSettings())
    val apiProfiles: StateFlow<List<ApiProfileEntity>> = graph.db.apiProfileDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setBackendMode(mode: String) { viewModelScope.launch { graph.llmCompletion.updateSettings(backendMode = mode) } }
    fun setWebSearch(enabled: Boolean) { viewModelScope.launch { graph.llmCompletion.updateSettings(webSearchEnabled = enabled) } }

    private val _output = MutableStateFlow("")
    val output: StateFlow<String> = _output
    private val _activeTaskId = MutableStateFlow<String?>(null)
    val activeTaskId: StateFlow<String?> = _activeTaskId
    private val _statusText = MutableStateFlow("Ready")
    val statusText: StateFlow<String> = _statusText
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private var streamJob: Job? = null

    fun runPrompt(prompt: String, systemPrompt: String, personaId: String?, webSearch: Boolean? = null) {
        if (prompt.isBlank()) { show("Enter a prompt first"); return }
        viewModelScope.launch {
            streamJob?.cancel()
            _output.value = ""
            val ws = webSearch ?: llmSettings.value.webSearchEnabled
            val r = graph.queueEngine.enqueueAiPrompt(
                prompt, systemPrompt, personaId,
                priority = com.aether.controlcenter.queue.QueueEngine.PRIORITY_LLM_AI,
                source = "AI_STUDIO", webSearch = ws
            )
            r.onFailure { reportError("Could not enqueue task", it); return@launch }
            val id = r.getOrThrow()
            _activeTaskId.value = id
            _running.value = true
            runCatching { com.aether.controlcenter.bot.AutomationForegroundService.startForLlmWork(app.applicationContext) }
            _statusText.value = "Queued (backend=${llmSettings.value.backendMode}${if (ws) ", web-search" else ""})…"
            streamJob = viewModelScope.launch {
                kotlinx.coroutines.coroutineScope {
                val tokenJob = launch {
                    graph.queueEngine.tokenStream.collect { (tid, token) ->
                        if (tid == id) {
                            _statusText.value = "Streaming from local GGUF runtime"
                            _output.value += token
                        }
                    }
                }
                graph.db.queueDao().observeById(id).filterNotNull().first { t ->
                    _statusText.value = when (t.status) {
                        "PENDING" -> "Pending (priority ${t.priority})"
                        "PROCESSING" -> "Processing (attempt ${t.retryCount})"
                        "COMPLETED" -> "Completed"
                        "FAILED" -> "Failed: ${t.error}"
                        "CANCELLED" -> "Cancelled"
                        else -> t.status
                    }
                    if (t.status == "COMPLETED" && !t.result.isNullOrBlank() && _output.value != t.result) {
                        _output.value = t.result
                    }
                    if (t.status in listOf("COMPLETED", "FAILED", "CANCELLED")) {
                        _running.value = false
                        if (t.status == "FAILED" && t.error != null) show(t.error)
                        true
                    } else false
                }
                tokenJob.cancel()
                }
            }
        }
    }

    fun cancel() {
        _activeTaskId.value?.let { id -> viewModelScope.launch { graph.queueEngine.cancelTask(id) } }
        streamJob?.cancel()
        _running.value = false
        _statusText.value = "Cancelled"
    }

    fun clear() {
        _output.value = ""
        _statusText.value = "Ready"
    }

    fun deviceMemoryLabel(): String {
        val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return "Device RAM free: ${mi.availMem / 1048576} MB / total ${mi.totalMem / 1048576} MB"
    }

    override fun onCleared() {
        streamJob?.cancel()
        super.onCleared()
    }
}
