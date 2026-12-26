package com.aether.controlcenter.ui.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.ui.ActionBus
import com.aether.controlcenter.ui.ButtonCatalog
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.knowledge.MemoryScope
import com.aether.controlcenter.knowledge.RetrievedChunk
import com.aether.controlcenter.monitor.ConditionGroup
import com.aether.controlcenter.monitor.DiffEngine
import com.aether.controlcenter.monitor.DiffResult
import com.aether.controlcenter.monitor.TargetDescriptor
import com.aether.controlcenter.network.NetworkSettings
import com.aether.controlcenter.network.ProviderStatus
import com.aether.controlcenter.notify.NotificationSettings
import com.aether.controlcenter.security.Role
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

private val android.content.Context.settingsDataStore by preferencesDataStore(name = "aether_ui_settings")

@OptIn(ExperimentalCoroutinesApi::class)
class MonitorViewModel(graph: AppGraph) : BaseVm(graph) {
    val sites: StateFlow<List<MonitorSiteEntity>> = graph.db.monitorDao().observeSites()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recentChanges: StateFlow<List<ChangeEventEntity>> = graph.db.monitorDao().observeChanges(100)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedSiteId = MutableStateFlow<String?>(null)
    val selectedSiteId: StateFlow<String?> = _selectedSiteId
    val selectedTargets: StateFlow<List<MonitorTargetEntity>> = _selectedSiteId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else graph.db.monitorDao().observeTargets(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedTargetSnapshots = MutableStateFlow<Pair<String, List<SnapshotEntity>>?>(null)
    val snapshots: StateFlow<List<SnapshotEntity>> = _selectedTargetSnapshots.map { it?.second ?: emptyList() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeSnapshotTarget = MutableStateFlow<String?>(null)

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy
    private val _lastSummary = MutableStateFlow<String?>(null)
    val lastSummary: StateFlow<String?> = _lastSummary

    fun selectSite(id: String?) { _selectedSiteId.value = id }

    fun addSite(name: String, url: String, interval: Int, notify: Boolean, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val r = graph.webMonitor.addSite(name, url, interval, notify)
            r.onSuccess { _selectedSiteId.value = it.id; show("Website '${it.name}' added"); onDone() }
                .onFailure { reportError("Add website failed", it) }
        }
    }

    fun saveSite(site: MonitorSiteEntity) {
        viewModelScope.launch { presentResult(runCatching { graph.webMonitor.saveSite(site) }, "Website settings saved", "Save failed") }
    }

    fun deleteSite(site: MonitorSiteEntity) {
        viewModelScope.launch {
            presentResult(runCatching { graph.webMonitor.deleteSite(site) }, "Website removed", "Delete failed")
            if (_selectedSiteId.value == site.id) _selectedSiteId.value = null
        }
    }

    fun checkSite(siteId: String) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "check"
            val r = graph.webMonitor.checkSite(siteId, force = true)
            r.onSuccess { s ->
                val msg = "Checked ${s.checked}, changed ${s.changed}, Target Not Found ${s.notFound}" + s.messages.take(3).joinToString("; ", "; ")
                _lastSummary.value = msg
                show(msg)
            }.onFailure { reportError("Monitor check failed", it) }
            _busy.value = null
        }
    }

    fun checkViaBrowserDom(siteId: String, html: String) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "check-dom"
            graph.webMonitor.checkSite(siteId, force = true, htmlOverride = html)
                .onSuccess { s -> show("Browser DOM check: ${s.checked} checked, ${s.changed} changed, ${s.notFound} Target Not Found") }
                .onFailure { reportError("DOM check failed", it) }
            _busy.value = null
        }
    }

    fun addManualTarget(siteId: String, label: String, css: String, kind: String, interval: Int, group: ConditionGroup?) {
        viewModelScope.launch {
            presentResult(graph.webMonitor.addManualTarget(siteId, label, css, kind, interval, group).map { it.label }, "CSS target added (baseline saved on first check)", "Add target failed")
        }
    }

    fun saveDescriptorTargets(
        siteId: String, items: List<Pair<TargetDescriptor, Boolean>>, label: String, kind: String,
        interval: Int, group: ConditionGroup?, onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            presentResult(graph.webMonitor.addTargetsFromDescriptors(siteId, items, label, kind, interval, group).map { it.size }, "Monitoring target(s) saved. Run Check Now to capture baseline.", "Save targets failed")
            onDone()
        }
    }

    fun deleteTarget(t: MonitorTargetEntity) {
        viewModelScope.launch { runCatching { graph.webMonitor.deleteTarget(t) }.onSuccess { show("Target removed") }.onFailure { reportError("Delete failed", it) } }
    }

    fun toggleExclude(t: MonitorTargetEntity) {
        viewModelScope.launch { runCatching { graph.db.monitorDao().upsertTarget(t.copy(isExcluded = !t.isExcluded)) } }
    }

    fun updateTargetSettings(t: MonitorTargetEntity, kind: String, interval: Int, group: ConditionGroup) {
        viewModelScope.launch {
            presentResult(runCatching {
                graph.db.monitorDao().upsertTarget(
                    t.copy(kind = kind, intervalMinutes = interval, conditionJson = com.aether.controlcenter.util.appJson.encodeToString(ConditionGroup.serializer(), group))
                )
            }, "Target settings and conditions saved", "Save failed")
        }
    }

    fun loadSnapshots(targetId: String) {
        activeSnapshotTarget.value = targetId
        viewModelScope.launch {
            val list = graph.db.monitorDao().snapshotsFor(targetId, 50)
            _selectedTargetSnapshots.value = targetId to list
        }
    }

    fun compareSnapshots(a: SnapshotEntity, b: SnapshotEntity): DiffResult = DiffEngine.compare(a.valueText, b.valueText)

    private val monitorPrefsStore by lazy { com.aether.controlcenter.monitor.MonitorSettingsStore(graph.publicContext) }
    val monitorPrefs: StateFlow<com.aether.controlcenter.monitor.MonitorPrefs> = monitorPrefsStore.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.aether.controlcenter.monitor.MonitorPrefs())

    fun updateMonitorPrefs(transform: (com.aether.controlcenter.monitor.MonitorPrefs) -> com.aether.controlcenter.monitor.MonitorPrefs) {
        viewModelScope.launch {
            runCatching { monitorPrefsStore.update(transform) }.onFailure { reportError("Monitor settings save failed", it) }
        }
    }

    fun addSiteWithPrefs(name: String, url: String, intervalMinutes: Int, notify: Boolean, onDone: () -> Unit = {}) {
        val st = monitorPrefs.value
        val effectiveInterval = if (intervalMinutes <= 0) st.wifiIntervalMinutes else intervalMinutes
        addSite(name, url, effectiveInterval, notify, onDone)
    }

    fun checkSiteHeadless(site: MonitorSiteEntity, desktop: Boolean = false) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "headless"
            _lastSummary.value = "Rendering ${site.name} in JavaScript WebView…"
            show("Rendering page in headless WebView (JS enabled)…")
            val html = runCatching { com.aether.controlcenter.monitor.HeadlessWebViewChecker.renderHtml(graph.publicContext, site.url, desktop = desktop) }.getOrNull()
            if (html.isNullOrBlank()) {
                _busy.value = null
                reportError("Rendered DOM check failed", IllegalStateException("Headless WebView returned no page HTML within timeout"))
                return@launch
            }
            graph.webMonitor.checkSite(site.id, force = true, htmlOverride = html)
                .onSuccess { s ->
                    val msg = "Rendered DOM check: ${s.checked} checked, ${s.changed} changed, ${s.notFound} not found" + s.messages.take(2).joinToString("; ", " • ")
                    _lastSummary.value = msg
                    show(msg)
                }.onFailure { reportError("Rendered DOM check failed", it) }
            _busy.value = null
        }
    }

    private val _aiBusy = MutableStateFlow(false)
    val aiBusy: StateFlow<Boolean> = _aiBusy
    private val _aiBrowserReply = MutableStateFlow<String?>(null)
    val aiBrowserReply: StateFlow<String?> = _aiBrowserReply

    fun runAiBrowser(instruction: String, pageUrl: String, pageTitle: String, pageText: String, linksSummary: String, onAction: (String) -> Unit = {}) {
        if (instruction.isBlank() || _aiBusy.value) return
        viewModelScope.launch {
            _aiBusy.value = true
            _aiBrowserReply.value = null
            val sys = """You are an AI web browser assistant controlling an Android WebView.
Current page URL: $pageUrl
Page title: $pageTitle
If the user wants to navigate, click, search or scroll, output as the FIRST line one exact action command:
ACTION: OPEN <full url>
ACTION: CLICK_TEXT <exact visible button/link text>
ACTION: SEARCH <search query>
ACTION: SCROLL <pixels>
ACTION: BACK
Then on following lines give a brief explanation or answer. If no page action is needed (summarizing, answering questions from page), reply normally with no ACTION line. Always use the user's language for explanations."""
            val prompt = buildString {
                append("User request: ").append(instruction).append("\n\n")
                append("Visible page text excerpt:\n").append(pageText.take(6000)).append("\n\n")
                append("Links & buttons on page:\n").append(linksSummary.take(3500))
            }
            runCatching {
                graph.llmCompletion.complete(prompt, systemPrompt = sys, maxTokensOverride = 700)
            }.onSuccess { reply ->
                _aiBrowserReply.value = reply
                reply.lineSequence().firstOrNull()?.trim()?.takeIf { it.startsWith("ACTION:") }?.let { cmdLine -> onAction(cmdLine.removePrefix("ACTION:").trim()) }
            }.onFailure { err ->
                _aiBrowserReply.value = "AI browser error: ${err.message}"
            }
            _aiBusy.value = false
        }
    }

    fun clearAiBrowserReply() { _aiBrowserReply.value = null }

    fun checkAllDueNow() {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "all-check"
            val list = graph.webMonitor.checkDueSites()
            val msg = "Checked ${list.size} due site(s): ${list.sumOf { it.checked }} target(s), ${list.sumOf { it.changed }} changed"
            _lastSummary.value = msg
            show(msg)
            _busy.value = null
        }
    }

    fun saveBrowserHtmlAsSite(url: String, html: String) {
        viewModelScope.launch {
            val existing = sites.value.firstOrNull { it.url == url } ?: sites.value.firstOrNull { url.startsWith(it.url.trimEnd('/')) }
            if (existing != null) {
                checkViaBrowserDom(existing.id, html)
            } else {
                val host = runCatching { java.net.URI(url).host ?: url }.getOrDefault(url)
                graph.webMonitor.addSite(host, url, monitorPrefs.value.wifiIntervalMinutes, monitorPrefs.value.notifyOnChanges)
                    .onSuccess { site ->
                        _selectedSiteId.value = site.id
                        show("Saved '$host' to Monitors. Now tap Open & Pick Area or Add CSS Target to track elements, then DOM Check.")
                    }
            }
        }
    }

    fun savePickedTargetsAutoSite(url: String, pageTitle: String, items: List<Pair<TargetDescriptor, Boolean>>, liveDomHtml: String? = null, onSaved: () -> Unit = {}) {
        if (items.isEmpty()) { show("Tap an element on the page first to select it"); return }
        viewModelScope.launch {
            _busy.value = "save-picked"
            val cleanUrl = url
            var siteId = _selectedSiteId.value
            val existingSite = sites.value.firstOrNull { it.url == cleanUrl } ?: sites.value.firstOrNull { cleanUrl.startsWith(it.url.trimEnd('/')) }
            if (existingSite != null) {
                siteId = existingSite.id
                _selectedSiteId.value = siteId
            } else if (siteId == null || graph.db.monitorDao().getSite(siteId)?.url != cleanUrl) {
                val host = runCatching { java.net.URI(cleanUrl).host ?: cleanUrl }.getOrDefault(cleanUrl)
                graph.webMonitor.addSite(pageTitle.trim().ifBlank { host }.take(60), cleanUrl, monitorPrefs.value.wifiIntervalMinutes, monitorPrefs.value.notifyOnChanges)
                    .onSuccess { siteId = it.id; _selectedSiteId.value = it.id }
                    .onFailure { reportError("Could not create monitor site", it); _busy.value = null; return@launch }
            }
            val sid = siteId
            if (sid != null) {
                graph.webMonitor.addTargetsFromDescriptors(sid, items, "Picked", "TEXT", monitorPrefs.value.wifiIntervalMinutes, null)
                    .onSuccess { saved ->
                        val isFile = cleanUrl.startsWith("file:") || cleanUrl.startsWith("data:")
                        if (!isFile) graph.webMonitor.setJsRender(sid, true)
                        val check = graph.webMonitor.checkSite(sid, force = true, htmlOverride = liveDomHtml)
                        val s = check.getOrNull()
                        val msg = if (s != null) {
                            "Monitoring ${saved.size} area(s) • baseline checked=${s.checked}, changed=${s.changed}, notFound=${s.notFound}" +
                                (if (s.notFound > 0 && isFile) " • Note: file:// URLs cannot be re-fetched in background" else "")
                        } else "Saved ${saved.size} target(s); baseline check: ${check.exceptionOrNull()?.message?.take(90)}"
                        _lastSummary.value = msg
                        show(msg)
                        onSaved()
                    }.onFailure { reportError("Save targets failed", it) }
            }
            _busy.value = null
        }
    }
}

class NetworkViewModel(graph: AppGraph, private val app: Application) : BaseVm(graph) {
    val subscriptions: StateFlow<List<SubscriptionEntity>> = graph.db.networkDao().observeSubscriptions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val servers: StateFlow<List<ProxyServerEntity>> = graph.db.networkDao().observeServers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val statuses = graph.networkManager.statuses
    val vpnState = com.aether.controlcenter.network.AetherVpnService.state
    val events = graph.networkManager.events
    val settings: StateFlow<NetworkSettings> = graph.networkManager.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NetworkSettings())

    private val _busyKey = MutableStateFlow<String?>(null)
    val busyKey: StateFlow<String?> = _busyKey
    val providers = graph.networkManager.providers

    private fun runKey(key: String, block: suspend () -> Unit) {
        if (_busyKey.value != null) return
        viewModelScope.launch {
            _busyKey.value = key
            try { block() } catch (e: Exception) { reportError("Network action failed", e) } finally { _busyKey.value = null }
        }
    }

    fun connectProvider(providerId: String, serverId: String? = null) = runKey("connect:$providerId") {
        val r = graph.networkManager.connect(providerId, serverId)
        presentResult(r.map { it.activeServer }, "Connected", "Connection failed")
        r.onSuccess { show("${getLabel(providerId)} connected (${it.activeServer})") }
            .onFailure { reportError("Connect failed", it) }
    }

    fun disconnectProvider(providerId: String) = runKey("disc:$providerId") {
        graph.networkManager.disconnect(providerId).onSuccess { show("Disconnected $providerId") }.onFailure { reportError("Disconnect failed", it) }
    }

    private fun getLabel(id: String) = providers.firstOrNull { it.id == id }?.displayName ?: id

    fun testProvider(providerId: String) = runKey("test:$providerId") {
        val r = graph.networkManager.getProvider(providerId).testConnection(null)
        r.onSuccess { show("Test OK (${it.latencyMs?.let { m -> "${m}ms • " } ?: ""}${it.detail})") }
            .onFailure { reportError("Provider test failed", it) }
    }

    fun addSubscription(name: String, url: String, auto: Boolean, intervalHours: Int) = runKey("sub-add") {
        graph.subscriptionService.addSubscription(name, url, auto, intervalHours)
            .onSuccess { show("Subscription fetched: ${it.second.serverCount} servers") }
            .onFailure { reportError("Subscription failed", it) }
    }

    fun refreshSubscription(id: String) = runKey("sub-ref:$id") {
        graph.subscriptionService.refreshSubscription(id)
            .onSuccess { show("Updated ${it.serverCount} servers (previous configs replaced atomically)") }
            .onFailure { reportError("Refresh failed — previous servers preserved", it) }
    }

    fun editSubscription(id: String, name: String, enabled: Boolean, auto: Boolean, hours: Int, newUrl: String?) = runKey("sub-edit:$id") {
        presentResult(graph.subscriptionService.updateSubscriptionMeta(id, name, enabled, auto, hours, newUrl), "Subscription updated", "Edit failed")
    }

    fun deleteSubscription(sub: SubscriptionEntity) = viewModelScope.launch {
        presentResult(runCatching { graph.subscriptionService.deleteSubscription(sub) }, "Subscription and its servers deleted", "Delete failed")
    }

    fun importConfigs(text: String) = runKey("import-cfg") {
        graph.subscriptionService.importManualConfigs(text)
            .onSuccess { show("Imported $it server configuration(s)") }
            .onFailure { reportError("Import failed", it) }
    }

    fun connectServer(server: ProxyServerEntity, providerId: String) = runKey("srv-connect") {
        graph.networkManager.updateSettings(selectedServerId = server.id)
        val r = graph.networkManager.connect(providerId, server.id)
        if (r.isFailure) reportError("Server connect failed", r.exceptionOrNull())
        else show("Connected to ${server.name}")
    }

    fun disconnectServers() = runKey("srv-disc") {
        graph.networkManager.disconnect("aether_vpn")
        graph.networkManager.disconnect("xray_app_proxy")
        show("All Aether VPN/proxy tunnels stopped")
    }

    fun testLatency(id: String) = viewModelScope.launch {
        graph.networkManager.testServerLatency(id)
            .onSuccess { show("Measured TCP handshake latency: ${it} ms") }
            .onFailure { show("Latency test failed: ${it.message}") }
    }

    fun toggleFavorite(s: ProxyServerEntity) = viewModelScope.launch { runCatching { graph.subscriptionService.toggleFavorite(s) } }

    fun deleteServer(s: ProxyServerEntity) = viewModelScope.launch {
        presentResult(runCatching { graph.subscriptionService.deleteServer(s) }, "Server deleted", "Delete failed")
    }

    fun editServer(orig: ProxyServerEntity, name: String, address: String, port: Int, sni: String, tls: Boolean, path: String, host: String) = viewModelScope.launch {
        presentResult(runCatching { graph.subscriptionService.editServer(orig, name, address, port, sni, tls, path, host) }, "Server edited", "Edit failed")
    }

    fun exportServerJson(s: ProxyServerEntity) = viewModelScope.launch {
        runCatching {
            val f = graph.subscriptionService.exportXrayConfigFile(s)
            val intent = graph.subscriptionService.shareFile(f)
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
            show("Sharing Xray client JSON for ${s.name}")
        }.onFailure { reportError("Export failed", it) }
    }

    fun exportAllServersJson(list: List<ProxyServerEntity>) = viewModelScope.launch {
        runCatching {
            val f = graph.subscriptionService.exportServersJson(list)
            val intent = graph.subscriptionService.shareFile(f)
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
            show("Sharing ${list.size} server configs as JSON")
        }.onFailure { reportError("Export failed", it) }
    }

    fun labelForSubscription(sub: SubscriptionEntity): String = graph.subscriptionService.safeUrlLabel(sub)

    fun generateQrForServer(s: ProxyServerEntity): android.graphics.Bitmap {
        val plain = PlainServerCompat.fromEntity(s)
        return graph.subscriptionService.generateQrBitmap(plain)
    }

    fun importScannedQr(text: String) {
        if (text.startsWith("http://") || text.startsWith("https://")) {
            addSubscription("QR Subscription", text, true, 24)
        } else {
            importConfigs(text)
        }
    }

    fun saveNetworkSettings(dns1: String, dns2: String, timeoutMs: Int, autoRec: Boolean, socksPort: Int) = viewModelScope.launch {
        graph.networkManager.updateSettings(dns1 = dns1, dns2 = dns2, connectTimeoutMs = timeoutMs, autoReconnect = autoRec, socksPort = socksPort)
        show("Network settings saved")
    }

    fun saveTelegramProxy(raw: String) = viewModelScope.launch {
        graph.networkManager.updateSettings(telegramProxy = raw)
        show("Telegram proxy configuration saved (encrypted)")
    }

    fun saveMasqueEndpoint(ep: String) = viewModelScope.launch {
        graph.networkManager.updateSettings(masqueEndpoint = ep)
        show("MASQUE gateway endpoint saved")
    }

    fun saveZeroTrustConfig(url: String, certUri: String, password: String) = viewModelScope.launch {
        graph.networkManager.updateSettings(mtlsEndpointUrl = url, mtlsCertUri = certUri, mtlsPassword = password)
        show("Zero Trust mTLS configuration saved")
    }

    fun shareLinkText(s: ProxyServerEntity): String {
        val p = PlainServerCompat.plain(s)
        return com.aether.controlcenter.network.XrayConfigBuilder.toShareUri(p)
    }
}

private object PlainServerCompat {
    fun fromEntity(s: ProxyServerEntity): String {
        val p = com.aether.controlcenter.network.PlainServer.fromEntity(s)
        return com.aether.controlcenter.network.XrayConfigBuilder.toShareUri(p)
    }
    fun plain(s: ProxyServerEntity) = com.aether.controlcenter.network.PlainServer.fromEntity(s)
}

class KnowledgeViewModel(graph: AppGraph) : BaseVm(graph) {
    val docs: StateFlow<List<KnowledgeDocEntity>> = graph.db.knowledgeDao().observeDocs(300)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _scope = MutableStateFlow(MemoryScope.LONG_TERM)
    val scope: StateFlow<MemoryScope> = _scope
    private val _retrieved = MutableStateFlow<List<RetrievedChunk>>(emptyList())
    val retrieved: StateFlow<List<RetrievedChunk>> = _retrieved
    private val _lastSummary = MutableStateFlow<String?>(null)
    val lastSummary: StateFlow<String?> = _lastSummary
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    fun setScope(s: MemoryScope) { _scope.value = s }

    fun importFile(uri: Uri, nameHint: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            _busy.value = true
            val result = graph.knowledgeEngine.importUri(uri, nameHint, _scope.value)
            result.onSuccess { show("Indexed ${it.title} into ${_scope.value.name} (${it.chunkCount} chunks)"); onDone() }
                .onFailure { reportError("Import failed", it) }
            _busy.value = false
        }
    }

    fun addNote(title: String, body: String) {
        viewModelScope.launch {
            if (_scope.value == MemoryScope.ADMIN && runCatching {
                    graph.zeroTrust.authorize(com.aether.controlcenter.security.Permission.READ_ADMIN_KNOWLEDGE, "write admin knowledge")
                }.isFailure
            ) {
                reportError("Admin knowledge write denied", kotlin.IllegalStateException("Unlock ADMIN session role first"))
                return@launch
            }
            _busy.value = true
            graph.knowledgeEngine.addText(title, body, "NOTE", "manual", _scope.value)
                .onSuccess { show("Saved note '${it.title}' (${it.chunkCount} chunks)") }
                .onFailure { reportError("Save note failed", it) }
            _busy.value = false
        }
    }

    fun addUrl(url: String) {
        viewModelScope.launch {
            _busy.value = true
            val r = graph.linkIntelligence.summarizeAndSave(url, _scope.value)
            r.onSuccess { (page, summary) ->
                _lastSummary.value = "${page.title}\nLinks: ${page.links.size} • Chars: ${page.readableText.length}\n\n$summary"
                show("URL extracted and indexed into ${_scope.value.name}")
            }.onFailure { reportError("URL extraction failed", it) }
            _busy.value = false
        }
    }

    fun summarizeUrlInQueue(url: String) {
        viewModelScope.launch {
            presentResult(graph.queueEngine.enqueueLinkSummary(url, _scope.value.name).map { "Task queued" }, "URL summary task enqueued in sequential queue", "Queue failed")
        }
    }

    fun retrieve(query: String, includeAdmin: Boolean = false) {
        viewModelScope.launch {
            _busy.value = true
            val allowAdmin = includeAdmin && _scope.value == MemoryScope.ADMIN && runCatching {
                graph.zeroTrust.authorize(com.aether.controlcenter.security.Permission.READ_ADMIN_KNOWLEDGE, "retrieve admin knowledge")
                true
            }.getOrDefault(false)
            val list = graph.knowledgeEngine.retrieve(query, limit = 6, forAdmin = allowAdmin)
            _retrieved.value = list
            _busy.value = false
            show("Retrieved ${list.size} relevant memory chunk(s)" + (if (allowAdmin) " (admin pool included)" else ""))
        }
    }

    private val _ragAnswer = MutableStateFlow("")
    val ragAnswer: StateFlow<String> = _ragAnswer
    private val _ragRunning = MutableStateFlow(false)
    val ragRunning: StateFlow<Boolean> = _ragRunning

    fun askRag(question: String) {
        if (question.isBlank() || _ragRunning.value) return
        viewModelScope.launch {
            _ragRunning.value = true
            _ragAnswer.value = ""
            val r = graph.queueEngine.enqueueAiPrompt(question, systemPrompt = "Answer using the retrieved knowledge context. Cite sources in brackets when used.", priority = com.aether.controlcenter.queue.QueueEngine.PRIORITY_LLM_RAG, source = "RAG_QA")
            r.onFailure { reportError("Could not enqueue RAG task", it); _ragRunning.value = false; return@launch }
            val id = r.getOrThrow()
            kotlinx.coroutines.coroutineScope {
                val tokenJob = launch {
                    graph.queueEngine.tokenStream.collect { (tid, tok) -> if (tid == id) _ragAnswer.value += tok }
                }
                graph.db.queueDao().observeById(id).filterNotNull().first { t ->
                    if (t.status == "COMPLETED" && !t.result.isNullOrBlank()) _ragAnswer.value = t.result
                    if (t.status in listOf("COMPLETED", "FAILED", "CANCELLED")) {
                        if (t.status != "COMPLETED") _ragAnswer.value = "RAG task ${t.status}: ${t.error}"
                        true
                    } else false
                }
                tokenJob.cancel()
            }
            _ragRunning.value = false
        }
    }

    fun deleteDoc(doc: KnowledgeDocEntity) {
        viewModelScope.launch {
            graph.zeroTrust.authorize(com.aether.controlcenter.security.Permission.MANAGE_KNOWLEDGE, "delete knowledge document")
            runCatching { graph.knowledgeEngine.deleteDoc(doc) }.onSuccess { show("Knowledge document and chunks deleted") }
                .onFailure { reportError("Delete failed", it) }
        }
    }

    fun purgeExpired() {
        viewModelScope.launch { presentResult(runCatching { graph.knowledgeEngine.purgeExpired() }, "Expired memory cleanup complete", "Cleanup failed") }
    }

    suspend fun displayNameFor(uri: Uri): String =
        graph.db.let {
            // Resolve display name via content resolver if available through KnowledgeEngine context
            uri.lastPathSegment ?: "document"
        }
}

class SettingsAdminViewModel(graph: AppGraph, private val app: Application) : BaseVm(graph) {
    private val keyTheme = stringPreferencesKey("theme_mode")
    private val keyAccent = stringPreferencesKey("theme_accent")
    private val keyFontScale = androidx.datastore.preferences.core.floatPreferencesKey("theme_font_scale")
    private val keyLiquidGlass = androidx.datastore.preferences.core.booleanPreferencesKey("theme_liquid_glass")
    private val keyGlassStyle = stringPreferencesKey("theme_glass_style")
    private val keyPalette = stringPreferencesKey("theme_palette")
    val themePalette: StateFlow<String> = app.settingsDataStore.data.map { it[keyPalette] ?: "JELLY_DEFAULT" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "JELLY_DEFAULT")
    val liquidGlassEnabled: StateFlow<Boolean> = app.settingsDataStore.data.map { it[keyLiquidGlass] ?: true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val glassStyle: StateFlow<String> = app.settingsDataStore.data.map { it[keyGlassStyle] ?: "JELLY" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "JELLY")
    fun setLiquidGlass(enabled: Boolean) {
        viewModelScope.launch { app.settingsDataStore.edit { it[keyLiquidGlass] = enabled } }
    }
    fun setGlassStyle(style: String) {
        viewModelScope.launch { app.settingsDataStore.edit { it[keyGlassStyle] = style } }
    }

    fun applyThemePreset(key: String) {
        val p = com.aether.controlcenter.ui.theme.ThemePalettes.byKey(key) ?: return
        viewModelScope.launch {
            app.settingsDataStore.edit {
                it[keyTheme] = p.mode
                it[keyAccent] = p.accentHex
                it[keyGlassStyle] = p.glassStyle
                it[keyLiquidGlass] = true
                it[keyPalette] = p.key
            }
            show("Theme applied: ${p.label}")
        }
    }

    val themeMode: StateFlow<String> = app.settingsDataStore.data.map { it[keyTheme] ?: "DARK" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "DARK")
    val themeAccent: StateFlow<String> = app.settingsDataStore.data.map { it[keyAccent] ?: "19C6B3" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "19C6B3")
    val themeFontScale: StateFlow<Float> = app.settingsDataStore.data.map { it[keyFontScale] ?: 1f }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1f)
    val notifSettings: StateFlow<NotificationSettings> = graph.notificationCenter.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NotificationSettings())
    val role: StateFlow<Role> = graph.zeroTrust.role
    val unreadCount: StateFlow<Int> = graph.db.systemDao().observeUnreadCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val notifications: StateFlow<List<com.aether.controlcenter.data.db.NotificationEntity>> = graph.db.systemDao().observeNotifications(200)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val auditLogs: StateFlow<List<com.aether.controlcenter.data.db.AuditLogEntity>> = graph.db.systemDao().observeAuditLogs(300)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val personas: StateFlow<List<com.aether.controlcenter.data.db.PersonaEntity>> = graph.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val conversations: StateFlow<List<ConversationEntity>> = graph.db.botDao().observeConversations(100)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recentMessages: StateFlow<List<MessageEntity>> = graph.db.botDao().observeRecentMessages(150)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val queueTasks = graph.queueEngine.tasks

    private val _storageText = MutableStateFlow("Not measured yet")
    val storageText: StateFlow<String> = _storageText
    private val _selfTestLines = MutableStateFlow<List<String>>(emptyList())
    val selfTestLines: StateFlow<List<String>> = _selfTestLines
    private val _selfTestRunning = MutableStateFlow(false)
    val selfTestRunning: StateFlow<Boolean> = _selfTestRunning

    private val _hasPin = MutableStateFlow(false)
    val hasPin: StateFlow<Boolean> = _hasPin

    init {
        viewModelScope.launch { _hasPin.value = graph.zeroTrust.hasPin() }
    }

    fun setTheme(mode: String) {
        viewModelScope.launch { app.settingsDataStore.edit { it[keyTheme] = mode; it.remove(keyPalette) } }
    }

    fun setThemeAccent(hex: String) {
        val clean = hex.trim().removePrefix("#").uppercase()
        if (com.aether.controlcenter.ui.theme.parseAccentColor(clean) == null) {
            show("Enter a 6-digit hex color like #19C6B3")
            return
        }
        viewModelScope.launch { app.settingsDataStore.edit { it[keyAccent] = clean; it.remove(keyPalette) }; show("Accent color applied") }
    }

    fun setThemeFontScale(scale: Float) {
        viewModelScope.launch { app.settingsDataStore.edit { it[keyFontScale] = scale.coerceIn(0.85f, 1.3f) } }
    }

    fun saveNotificationSettings(s: NotificationSettings) {
        viewModelScope.launch { presentResult(runCatching { graph.notificationCenter.updateSettings(s) }, "Notification settings saved", "Save failed") }
    }

    fun sendTestNotification() {
        viewModelScope.launch { graph.notificationCenter.notify("ERRORS", "AETHER Test Notification", "Notification pipeline is working. Sound, vibration and quiet-hours rules apply.", 0, "test-notif", 10_000); show("Test notification recorded in history") }
    }

    fun setPin(pin: String) {
        viewModelScope.launch {
            runCatching { graph.zeroTrust.setPin(pin) }.onSuccess { _hasPin.value = true; show("Admin PIN configured (PBKDF2 hashed); session elevated") }
                .onFailure { reportError("Set PIN failed", it) }
        }
    }

    fun unlock(pin: String) {
        viewModelScope.launch {
            val ok = graph.zeroTrust.unlock(pin)
            show(if (ok) "Admin session unlocked" else "Incorrect PIN")
        }
    }

    fun lock() {
        viewModelScope.launch { graph.zeroTrust.lockSession(); show("Session locked to OPERATOR role") }
    }

    fun markAllRead() = viewModelScope.launch { graph.db.systemDao().markAllRead() }
    fun markRead(id: String) = viewModelScope.launch { graph.db.systemDao().markRead(id) }

    fun measureStorage() {
        viewModelScope.launch {
            val dbFile = app.getDatabasePath(AetherDatabase.NAME)
            val wal = File(dbFile.path + "-wal")
            val shm = File(dbFile.path + "-shm")
            val dbSize = (dbFile.length() + wal.length() + shm.length()) / 1024
            val modelDir = File(app.filesDir, "models")
            val modelBytes = modelDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val free = app.filesDir.freeSpace / (1024 * 1024)
            _storageText.value = "Database (incl. WAL): ${dbSize} KB\nModels stored: ${modelBytes / 1048576} MB\nFree device storage: $free MB"
            show("Storage metrics refreshed")
        }
    }

    fun clearEngineCache() {
        viewModelScope.launch {
            val freed = graph.cacheEngine.clearAll()
            val okHttpCacheDir = java.io.File(app.cacheDir, "okhttp_cache")
            if (okHttpCacheDir.exists()) okHttpCacheDir.deleteRecursively()
            measureStorage()
            show("Cleared engine caches (${freed / 1024} KB index footprint freed)")
        }
    }

    fun pruneOldQueue() {
        viewModelScope.launch {
            val before = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
            val r = runCatching { graph.db.queueDao().pruneHistory(before) }
            presentResult(r.map { "Pruned $it old tasks" }, "Prune complete", "Prune failed")
        }
    }

    fun togglePersonaAllowKnowledge(p: PersonaEntity) {
        viewModelScope.launch { presentResult(graph.personaService.save(p.copy(allowKnowledge = !p.allowKnowledge)), "Persona knowledge flag updated", "Update failed") }
    }

    fun approveQueueTask(id: String, text: String) {
        viewModelScope.launch { presentResult(graph.queueEngine.approveTask(id, text), "Approved — queued for publication", "Approval failed") }
    }

    fun rejectQueueTask(id: String) {
        viewModelScope.launch { presentResult(graph.queueEngine.rejectTask(id), "Draft rejected", "Reject failed") }
    }

    fun savePersonaPrompt(p: PersonaEntity, prompt: String) {
        viewModelScope.launch {
            presentResult(graph.personaService.save(p.copy(systemPrompt = prompt)), "System prompt saved for ${p.name}", "Save prompt failed")
        }
    }

    fun togglePersonaAdminKnowledge(p: PersonaEntity) {
        viewModelScope.launch {
            val ok = graph.zeroTrust.authorize(com.aether.controlcenter.security.Permission.READ_ADMIN_KNOWLEDGE, "toggle persona admin knowledge").let { true }
            presentResult(graph.personaService.save(p.copy(allowAdminKnowledge = !p.allowAdminKnowledge)), "Persona admin permission updated", "Permission denied")
        }
    }

    fun shareAuditLogs() {
        viewModelScope.launch {
            val f = exportAuditFile()
            if (f == null) show("Audit export denied (requires MANAGE_SECURITY / ADMIN role)")
            else {
                try {
                    val intent = graph.subscriptionService.shareFile(f, "text/plain")
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    app.startActivity(intent)
                    show("Sharing audit log export")
                } catch (e: Exception) { reportError("Share failed", e) }
            }
        }
    }

    suspend fun exportAuditFile(): File? {
        return runCatching {
            graph.zeroTrust.authorize(com.aether.controlcenter.security.Permission.MANAGE_SECURITY, "export audit logs")
            val logs = graph.db.systemDao().listAuditLogs(500)
            val dir = File(app.filesDir, "exports").apply { mkdirs() }
            val f = File(dir, "aether-audit-${System.currentTimeMillis()}.log")
            f.writeText(logs.joinToString("\n") { "${it.createdAt} [${it.actorRole}] ${it.action} target=${it.targetType} success=${it.success} ${it.detail}" })
            f
        }.getOrNull()
    }

    fun runSelfTest(buttonAuditCallback: () -> List<String>) {
        if (_selfTestRunning.value) return
        viewModelScope.launch {
            _selfTestRunning.value = true
            val out = mutableListOf<String>()
            suspend fun check(name: String, block: suspend () -> String) {
                try { out.add("PASS  $name — ${block()}") } catch (e: Exception) { out.add("FAIL  $name — ${e.message}") }
            }
            check("Room database persistence") { graph.db.modelDao().listAll().size.let { "models table readable ($it rows)" } }
            check("Sequential queue DAO") { graph.db.queueDao().counts().size.let { "queue counts query OK ($it status groups)" } }
            check("Button contracts manifest") {
                val errs = ActionBus.verifyManifest(com.aether.controlcenter.ui.ButtonCatalog.all, com.aether.controlcenter.ui.BC.KNOWN_SERVICES)
                if (errs.isNotEmpty()) throw kotlin.IllegalStateException(errs.take(3).joinToString())
                "${com.aether.controlcenter.ui.ButtonCatalog.all.size} unique contracts valid"
            }
            check("Live button bindings audit") {
                val report = buttonAuditCallback()
                if (report.isNotEmpty()) throw kotlin.IllegalStateException(report.joinToString("; "))
                "All visible actions bound"
            }
            check("GGUF metadata parser synthetic header") {
                // Test parser input validation rejects non-GGUF cleanly
                val f = File(app.cacheDir, "selftest_invalid.gguf")
                f.writeBytes(ByteArray(64))
                val rejected = graph.modelManager.let { r -> com.aether.controlcenter.ai.GgufParser.validateAndRead(f.absolutePath).isFailure }
                f.delete()
                if (!rejected) throw kotlin.IllegalStateException("Parser accepted non-GGUF bytes")
                "Corrupt file correctly rejected"
            }
            check("Subscription parser smoke test") {
                val b64 = android.util.Base64.encodeToString("{\"v\":\"2\",\"ps\":\"test\",\"add\":\"127.0.0.1\",\"port\":\"443\",\"id\":\"u1\",\"net\":\"tcp\"}".toByteArray(), android.util.Base64.NO_WRAP)
                val r = com.aether.controlcenter.network.SubscriptionParser.parseSubscription("vmess://$b64")
                if (r.servers.size != 1 || r.servers[0].port != 443) throw kotlin.IllegalStateException("VMess parse failed")
                "VMess parser OK"
            }
            check("Condition & diff engine") {
                val (ok, _) = com.aether.controlcenter.monitor.ConditionGroup(rules = listOf(com.aether.controlcenter.monitor.ConditionRule("LESS_THAN", "500"))).evaluate("600", "450")
                if (!ok) throw kotlin.IllegalStateException("Price rule <500 failed on 450")
                "Price condition logic OK"
            }
            _selfTestLines.value = out
            _selfTestRunning.value = false
        }
    }
}
