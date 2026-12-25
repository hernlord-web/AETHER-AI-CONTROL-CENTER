package com.aether.controlcenter.ui.vm

import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.ai.LlmSettings
import com.aether.controlcenter.bot.TwitterCredentials
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.network.AetherVpnService
import com.aether.controlcenter.network.EngineId
import com.aether.controlcenter.network.EngineOptions
import com.aether.controlcenter.network.EngineUiState
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.terminal.TerminalSession
import com.aether.controlcenter.terminal.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class AetherEngineViewModel(graph: AppGraph) : BaseVm(graph) {
    val engineStates: StateFlow<Map<String, EngineUiState>> = graph.multiEngine.states
    val vpnState = AetherVpnService.state
    val appProxyHostPort: StateFlow<String?> = graph.networkManager.appProxyHostPort

    private val _busyEngine = MutableStateFlow<String?>(null)
    val busyEngine: StateFlow<String?> = _busyEngine

    private val _vpnConsentPending = MutableStateFlow<Pair<EngineId, EngineOptions>?>(null)
    val vpnConsentPending: StateFlow<Pair<EngineId, EngineOptions>?> = _vpnConsentPending

    fun connectProxy(engine: EngineId, options: EngineOptions, routeAppTraffic: Boolean = true) {
        if (_busyEngine.value != null) return
        viewModelScope.launch {
            _busyEngine.value = engine.key
            val r = graph.multiEngine.start(engine, options)
            r.onSuccess { st ->
                if (routeAppTraffic) graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${st.socksPort}")
                show("${engine.title} connected • SOCKS5 127.0.0.1:${st.socksPort}")
            }.onFailure { show("${engine.title} failed: ${it.message}") }
            _busyEngine.value = null
        }
    }

    fun connectSystemVpn(engine: EngineId, options: EngineOptions) {
        if (_busyEngine.value != null) return
        if (graph.networkManager.needsVpnPermission()) {
            _vpnConsentPending.value = engine to options
            return
        }
        runVpnStart(engine, options)
    }

    fun onVpnPermissionResult(granted: Boolean) {
        val pending = _vpnConsentPending.value
        _vpnConsentPending.value = null
        if (!granted) { show("Android VPN permission was not granted"); return }
        if (pending != null) runVpnStart(pending.first, pending.second)
    }

    private fun runVpnStart(engine: EngineId, options: EngineOptions) {
        viewModelScope.launch {
            _busyEngine.value = engine.key
            val r = graph.multiEngine.startWithSystemVpn(engine, options)
            r.onSuccess {
                graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${it.socksPort}")
                show("${engine.title} System VPN active • exit ${it.exitCountry.ifBlank { "verified" }}")
            }.onFailure { show("${engine.title} VPN failed: ${it.message}") }
            _busyEngine.value = null
        }
    }

    fun toggleRouteApps(engine: EngineId, enable: Boolean) {
        val st = graph.multiEngine.stateOf(engine)
        if (enable && st.running) {
            graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${st.socksPort}")
            show("Bots, AI web search & monitor now route via ${engine.title} (127.0.0.1:${st.socksPort})")
        } else if (!enable) {
            graph.networkManager.setManualAppProxyHostPort(null)
            show("App-level engine routing disabled")
        }
    }

    fun stop(engine: EngineId) {
        viewModelScope.launch {
            _busyEngine.value = engine.key
            val port = graph.multiEngine.stateOf(engine).socksPort.toString()
            if (graph.vpnStateConnectedForPort() || AetherVpnService.state.value.connected) {
                AetherVpnService.stopService(graph.publicContext)
            }
            graph.multiEngine.stop(engine)
            if (graph.networkManager.appProxyHostPort.value?.endsWith(":$port") == true) {
                graph.networkManager.setManualAppProxyHostPort(null)
            }
            show("${engine.title} stopped")
            _busyEngine.value = null
        }
    }

    fun stopAll() {
        viewModelScope.launch {
            AetherVpnService.stopService(graph.publicContext)
            graph.multiEngine.stopAll()
            graph.networkManager.setManualAppProxyHostPort(null)
            show("All VPN engines and TUN stopped")
        }
    }

    private fun AppGraph.vpnStateConnectedForPort(): Boolean = AetherVpnService.state.value.connected
}

class ReferencesProactiveViewModel(graph: AppGraph) : BaseVm(graph) {
    val sources: StateFlow<List<ReferenceSourceEntity>> = graph.db.referenceSourceDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val rules: StateFlow<List<ProactiveRuleEntity>> = graph.db.proactiveRuleDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val bots: StateFlow<List<BotEntity>> = graph.db.botDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val personas: StateFlow<List<PersonaEntity>> = graph.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _busyId = MutableStateFlow<String?>(null)
    val busyId: StateFlow<String?> = _busyId
    private val _resultDialog = MutableStateFlow<String?>(null)
    val resultDialog: StateFlow<String?> = _resultDialog

    fun dismissResult() { _resultDialog.value = null }

    fun addSource(
        handleOrFeed: String, label: String, feedUrl: String, intervalMin: Int, maxItems: Int,
        autoPost: Boolean, targetBotId: String?, targetChannelId: String, llmRewrite: Boolean, personaId: String?,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _busyId.value = "add_source"
            val r = graph.referenceService.addSource(handleOrFeed, label, feedUrl, intervalMin, maxItems, autoPost, targetBotId, targetChannelId, llmRewrite, personaId)
            r.onSuccess { show("Reference source '${it.label}' added"); onDone() }
                .onFailure { reportError("Add reference failed", it) }
            _busyId.value = null
        }
    }

    fun toggleSource(s: ReferenceSourceEntity) {
        viewModelScope.launch { runCatching { graph.db.referenceSourceDao().upsert(s.copy(enabled = !s.enabled)) } }
    }

    fun syncSource(id: String) {
        if (_busyId.value != null) return
        viewModelScope.launch {
            _busyId.value = id
            val r = graph.referenceService.syncSource(id)
            r.onSuccess { n -> _resultDialog.value = "Synced $n new item(s). Knowledge Base updated for RAG retrieval.\nCheck source card status for auto-post results (NOT_ADMIN shown if bot lacks channel admin rights)." }
                .onFailure { reportError("Sync failed", it) }
            _busyId.value = null
        }
    }

    fun deleteSource(s: ReferenceSourceEntity) {
        viewModelScope.launch { runCatching { graph.db.referenceSourceDao().delete(s) }.onSuccess { show("Reference removed") } }
    }

    fun saveRule(
        existing: ProactiveRuleEntity?, name: String, actionType: String, botId: String, targetId: String,
        topic: String, refHandles: String, intervalMin: Int, requireApproval: Boolean, personaId: String?,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val rule = ProactiveRuleEntity(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.trim(), actionType = actionType, botId = botId, targetId = targetId.trim(),
                topic = topic.trim(), referenceHandles = refHandles, personaId = personaId,
                intervalMinutes = intervalMin.coerceIn(5, 10080), requireApproval = requireApproval,
                enabled = existing?.enabled ?: true,
                nextRunAt = existing?.nextRunAt ?: 0L,
                lastRunAt = existing?.lastRunAt, lastStatus = existing?.lastStatus ?: "IDLE",
                lastResult = existing?.lastResult, lastError = existing?.lastError, runsCount = existing?.runsCount ?: 0
            )
            val r = graph.proactiveService.saveRule(rule)
            r.onSuccess { show("Proactive rule saved"); onDone() }.onFailure { reportError("Save rule failed", it) }
        }
    }

    fun runRuleNow(id: String) {
        if (_busyId.value != null) return
        viewModelScope.launch {
            _busyId.value = id
            graph.proactiveService.runRuleNow(id)
                .onSuccess { out -> _resultDialog.value = "Rule executed:\n\n$out" }
                .onFailure { reportError("Proactive rule failed", it) }
            _busyId.value = null
        }
    }

    fun toggleRule(r: ProactiveRuleEntity) {
        viewModelScope.launch { graph.proactiveService.saveRule(r.copy(enabled = !r.enabled, nextRunAt = if (!r.enabled) System.currentTimeMillis() else r.nextRunAt)) }
    }

    fun deleteRule(r: ProactiveRuleEntity) {
        viewModelScope.launch { runCatching { graph.db.proactiveRuleDao().delete(r) }.onSuccess { show("Rule deleted") } }
    }

    fun adminCheck(botId: String, channelId: String) {
        viewModelScope.launch {
            val r = graph.botManager.isBotAdminOfChannel(botId, channelId)
            r.onSuccess { ok -> _resultDialog.value = if (ok) "✅ Bot IS an administrator in $channelId — auto-posting to this channel is allowed." else "❌ Bot is NOT an administrator in $channelId. Open the channel in Telegram, add this bot as Admin with Post Messages permission, then retry." }
                .onFailure { _resultDialog.value = "Admin check failed: ${it.message}" }
        }
    }
}

class ApiProvidersViewModel(graph: AppGraph) : BaseVm(graph) {
    val profiles: StateFlow<List<ApiProfileEntity>> = graph.db.apiProfileDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val llmSettings: StateFlow<LlmSettings> = graph.llmCompletion.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LlmSettings())

    private val _busyId = MutableStateFlow<String?>(null)
    val busyId: StateFlow<String?> = _busyId

    fun saveProfile(
        existing: ApiProfileEntity?, name: String, provider: String, baseUrl: String, model: String,
        apiKeyPlain: String, maxTokens: Int, temperature: Float, makeActive: Boolean,
        onDone: () -> Unit = {}
    ) {
        if (name.isBlank() || baseUrl.isBlank() || model.isBlank()) { show("Name, base URL and model are required"); return }
        viewModelScope.launch {
            runCatching {
                val p = ApiProfileEntity(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.trim(), provider = provider, baseUrl = baseUrl.trim(),
                    apiKeyCipher = existing?.apiKeyCipher ?: "",
                    model = model.trim(), maxTokens = maxTokens.coerceIn(64, 16384),
                    temperature = temperature.coerceIn(0f, 2f),
                    isActive = makeActive || (existing?.isActive ?: false)
                )
                graph.llmCompletion.saveApiProfile(p, apiKeyPlain.ifBlank { null })
            }.onSuccess { show("API profile '${it.name}' saved"); onDone() }
                .onFailure { reportError("Save API profile failed", it) }
        }
    }

    fun setActive(id: String) {
        viewModelScope.launch {
            runCatching { graph.db.apiProfileDao().setActiveOnly(id) }
                .onSuccess { show("Active API provider updated") }
        }
    }

    fun setBackend(mode: String) {
        viewModelScope.launch { graph.llmCompletion.updateSettings(backendMode = mode) }
    }

    fun setWebSearch(enabled: Boolean) {
        viewModelScope.launch { graph.llmCompletion.updateSettings(webSearchEnabled = enabled) }
    }

    fun test(p: ApiProfileEntity) {
        if (_busyId.value != null) return
        viewModelScope.launch {
            _busyId.value = p.id
            runCatching {
                val key = if (p.apiKeyCipher.isBlank()) "" else KeystoreCipher.decrypt(p.apiKeyCipher)
                graph.remoteLlm.testProfile(p.baseUrl, p.provider, p.model, key)
            }.onSuccess { (ms, sample) -> show("API OK in ${ms}ms • Reply: ${sample.ifBlank { "(ok)" }}") }
                .onFailure { show("API test failed: ${it.message}") }
            _busyId.value = null
        }
    }

    fun delete(p: ApiProfileEntity) {
        viewModelScope.launch { runCatching { graph.db.apiProfileDao().delete(p) }.onSuccess { show("API profile deleted") } }
    }

    companion object {
        val PRESETS = listOf(
            Triple("OpenRouter (Free models available)", "https://openrouter.ai/api/v1", "OPENAI"),
            Triple("Groq (fast free tier)", "https://api.groq.com/openai/v1", "OPENAI"),
            Triple("Google Gemini (OpenAI compatible)", "https://generativelanguage.googleapis.com/v1beta/openai/", "OPENAI"),
            Triple("Ollama local/remote server", "http://127.0.0.1:11434/v1", "OLLAMA"),
            Triple("OpenAI API", "https://api.openai.com/v1", "OPENAI")
        )
    }
}

data class WorkspaceItem(val relPath: String, val name: String, val isDir: Boolean, val sizeBytes: Long, val modifiedAt: Long)

class TerminalWorkspaceViewModel(graph: AppGraph) : BaseVm(graph) {
    val workspace = WorkspaceManager(File(graph.publicContext.filesDir, "workspace"))
    val session = TerminalSession(workspace)

    private val _transcript = MutableStateFlow("AETHER Local Shell (Android /system/bin/sh)\nWorking directory confined to app workspace. Type commands below, or ask AI to write one.\n")
    val transcript: StateFlow<String> = _transcript.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _cwd = MutableStateFlow(session.cwd)
    val cwd: StateFlow<String> = _cwd.asStateFlow()
    val history: StateFlow<List<String>> = MutableStateFlow(emptyList())

    private val _historyFlow = MutableStateFlow<List<String>>(emptyList())
    val commandHistory: StateFlow<List<String>> = _historyFlow.asStateFlow()

    private val _currentDir = MutableStateFlow("")
    val currentDir: StateFlow<String> = _currentDir.asStateFlow()
    private val _files = MutableStateFlow<List<WorkspaceItem>>(emptyList())
    val files: StateFlow<List<WorkspaceItem>> = _files.asStateFlow()
    val summaryText = MutableStateFlow("")

    init { refreshFiles() }

    fun runCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        if (cmd == "clear") { clearTerminal(); return }
        if (_running.value) { show("A command is already running — tap Stop first"); return }
        viewModelScope.launch {
            _running.value = true
            appendTranscript("\n$ $cmd\n")
            val (rc, _) = session.execute(cmd) { line ->
                withContext(Dispatchers.Main) { appendTranscript(line + "\n") }
            }
            _cwd.value = session.cwd
            _historyFlow.value = session.commandHistory()
            appendTranscript("── exit $rc • cwd: ${session.cwd}\n")
            _running.value = false
            refreshFiles()
        }
    }

    fun cancelCommand() {
        session.cancelCurrent()
        appendTranscript("\n^C (cancel requested)\n")
        _running.value = false
    }

    fun clearTerminal() {
        _transcript.value = "Terminal cleared • cwd ${session.cwd}\n"
    }

    fun askAiForCommand(instruction: String, onCommandReady: (String) -> Unit) {
        if (instruction.isBlank()) return
        viewModelScope.launch {
            _running.value = true
            appendTranscript("\n[AI command helper] $instruction\n")
            val sys = "You write single Android shell commands for /system/bin/sh (no root). Workspace root is HOME. Reply with ONLY the raw shell command — no markdown fences, no explanations, no backticks. Never use rm -rf / or destructive commands outside workspace."
            runCatching { graph.llmCompletion.complete(instruction, systemPrompt = sys, maxTokensOverride = 120) }
                .onSuccess { out ->
                    val cleaned = out.trim().removePrefix("```sh").removePrefix("```bash").removePrefix("```").removeSuffix("```").trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    appendTranscript("Suggested command: $cleaned\n(Put into input box for your review.)\n")
                    if (cleaned.isNotBlank()) onCommandReady(cleaned)
                }.onFailure { appendTranscript("AI helper error: ${it.message}\n") }
            _running.value = false
        }
    }

    private fun appendTranscript(s: String) {
        synchronized(this) {
            val next = (_transcript.value + s)
            _transcript.value = if (next.length > 120_000) next.takeLast(90_000) else next
        }
    }

    fun refreshFiles() {
        viewModelScope.launch {
            val items = runCatching { workspace.list(_currentDir.value).map { f -> WorkspaceItem(workspace.relativePath(f), f.name, f.isDirectory, f.length(), f.lastModified()) } }.getOrDefault(emptyList())
            _files.value = items
            summaryText.value = workspace.sizeSummary(_currentDir.value) + if (_currentDir.value.isBlank()) " (root)" else " in /${_currentDir.value}"
        }
    }

    fun openFolder(rel: String) { _currentDir.value = rel.trim().removePrefix("/").trimEnd('/'); refreshFiles() }

    fun goUp() {
        val cur = _currentDir.value
        _currentDir.value = if (cur.isBlank()) "" else cur.substringBeforeLast('/', "")
        refreshFiles()
    }

    fun createFolder(name: String) {
        if (name.isBlank()) return
        val rel = listOf(_currentDir.value, name.trim()).filter { it.isNotBlank() }.joinToString("/")
        runCatching { workspace.mkdir(rel) }.onSuccess { refreshFiles(); show("Folder created") }.onFailure { reportError("Create folder failed", it) }
    }

    fun createFile(name: String): String? {
        if (name.isBlank()) return null
        val rel = listOf(_currentDir.value, name.trim()).filter { it.isNotBlank() }.joinToString("/")
        return runCatching { if (!workspace.safeFile(rel).exists()) workspace.write(rel, ""); refreshFiles(); rel }.getOrElse { reportError("Create file failed", it); null }
    }

    fun readFile(rel: String): String? = runCatching { workspace.read(rel) }.onFailure { reportError("Open file failed", it) }.getOrNull()

    fun saveFile(rel: String, text: String) {
        runCatching { workspace.write(rel, text) }.onSuccess { refreshFiles(); show("Saved $rel (${text.length} chars)") }.onFailure { reportError("Save failed", it) }
    }

    fun deleteItem(item: WorkspaceItem) {
        runCatching { workspace.delete(item.relPath) }.onSuccess { refreshFiles(); show("Deleted ${item.name}") }.onFailure { reportError("Delete failed", it) }
    }
}
