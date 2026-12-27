package com.aether.controlcenter

import android.app.Application
import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.LlamaCppModelEngine
import com.aether.controlcenter.ai.ModelManagerService
import com.aether.controlcenter.ai.WebSearchService
import com.aether.controlcenter.ai.RemoteLlmClient
import com.aether.controlcenter.ai.LlmCompletionService
import com.aether.controlcenter.bot.BotManager
import com.aether.controlcenter.bot.PersonaService
import com.aether.controlcenter.bot.ReferenceService
import com.aether.controlcenter.bot.ProactiveService
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.LinkIntelligence
import com.aether.controlcenter.monitor.WebMonitorService
import com.aether.controlcenter.network.AetherVpnService
import com.aether.controlcenter.network.NetworkManagerService
import com.aether.controlcenter.network.SubscriptionService
import com.aether.controlcenter.network.XrayProcessManager
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.queue.QueueEngine
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.work.Scheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppGraph(private val app: Application) {
    val publicContext: android.content.Context get() = app.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val db: AetherDatabase by lazy { AetherDatabase.build(app) }
    val zeroTrust: ZeroTrust by lazy { ZeroTrust(app, db) }
    val notificationCenter: NotificationCenter by lazy { NotificationCenter(app, db) }
    val aiEngine: AIModelEngine by lazy { LlamaCppModelEngine(app) }
    val modelManager: ModelManagerService by lazy { ModelManagerService(app, db, aiEngine, zeroTrust) }
    val knowledgeEngine: KnowledgeEngine by lazy { KnowledgeEngine(app, db) }
    val linkIntelligence: LinkIntelligence by lazy { LinkIntelligence(knowledgeEngine) }
    val xrayProcess: XrayProcessManager by lazy { XrayProcessManager(app) }
    val multiEngine: com.aether.controlcenter.network.MultiEngineManager by lazy { com.aether.controlcenter.network.MultiEngineManager.getInstance(app) }
    val networkManager: NetworkManagerService by lazy { NetworkManagerService(app, db, zeroTrust, notificationCenter, xrayProcess, multiEngine) }
    val proxyEngine: com.aether.controlcenter.network.ProxyEngine by lazy { com.aether.controlcenter.network.ProxyEngine(app, multiEngine, xrayProcess) }
    val ipIntel: com.aether.controlcenter.network.IpIntelEngine by lazy { com.aether.controlcenter.network.IpIntelEngine { proxyEngine.effectiveProxy() } }
    val timezoneSpoofer: com.aether.controlcenter.network.TimezoneSpoofer by lazy { com.aether.controlcenter.network.TimezoneSpoofer(app) }
    val cacheEngine: com.aether.controlcenter.util.CacheEngine by lazy { com.aether.controlcenter.util.CacheEngine(app) }
    val subscriptionService: SubscriptionService by lazy { SubscriptionService(app, db, zeroTrust, proxyProvider = { proxyEngine.effectiveProxy() }) }
    val subHunter: com.aether.controlcenter.network.SubscriptionHunterEngine by lazy { com.aether.controlcenter.network.SubscriptionHunterEngine(app, webSearch, subscriptionService, cacheEngine) { proxyEngine.effectiveProxy() } }
    val decisionEngine: com.aether.controlcenter.ai.DecisionEngine by lazy { com.aether.controlcenter.ai.DecisionEngine(app, db, modelManager, aiEngine) }
    val webSearch: WebSearchService by lazy { WebSearchService(proxyProvider = { proxyEngine.effectiveProxy() }) }
    val remoteLlm: RemoteLlmClient by lazy { RemoteLlmClient { proxyEngine.effectiveProxy() } }
    val llmCompletion: LlmCompletionService by lazy { LlmCompletionService(app, db, aiEngine, modelManager, webSearch, remoteLlm) }
    val webMonitor: WebMonitorService by lazy { WebMonitorService(db, notificationCenter, zeroTrust, context = app, proxyProvider = { proxyEngine.effectiveProxy() }) }
    val activeDiscovery: com.aether.controlcenter.ai.ActiveDiscoveryEngine by lazy {
        com.aether.controlcenter.ai.ActiveDiscoveryEngine(app, db, llmCompletion, webSearch, remoteLlm, subHunter, modelManager, cacheEngine, proxyProvider = { proxyEngine.effectiveProxy() })
    }

    lateinit var queueEngine: QueueEngine
        private set
    lateinit var botManager: BotManager
        private set
    val personaService: PersonaService by lazy { PersonaService(db, aiEngine, knowledgeEngine, zeroTrust) }
    val referenceService: ReferenceService by lazy { ReferenceService(app, db, knowledgeEngine, botManager, llmCompletion, notificationCenter, zeroTrust) { networkManager.activeProxyForHttp() } }
    val proactiveService: ProactiveService by lazy { ProactiveService(db, botManager, llmCompletion, queueEngine, notificationCenter, zeroTrust) }

    init {
        // IP-based fake timezone: whenever a fresh exit-IP lookup arrives with a timezone, switch the
        // app process (and system clock when permitted) to the VPN exit location automatically.
        appScope.launch {
            ipIntel.info.collect { info ->
                if (info.checkedAt > 0L && (info.tunneled || info.ip.isNotBlank())) {
                    runCatching { if (timezoneSpoofer.applyForIp(info)) timezoneSpoofer.rememberLastApplied(info.timezone) }
                }
            }
        }
        // Restore the real timezone as soon as the tunnel is fully off.
        appScope.launch {
            multiEngine.states.collect { st ->
                val anyRunning = st.values.any { it.running || it.starting }
                val vpnOn = AetherVpnService.state.value.connected || AetherVpnService.state.value.connecting
                if (!anyRunning && !vpnOn && timezoneSpoofer.state.value.spoofing) {
                    runCatching { timezoneSpoofer.onTunnelStopped() }
                }
            }
        }
        queueEngine = QueueEngine(db, aiEngine, knowledgeEngine, linkIntelligence, notificationCenter, zeroTrust, llmCompletionProvider = { llmCompletion }, botManagerProvider = { botManager }, decisionTriageProvider = { prompt -> if (com.aether.controlcenter.ai.DecisionSettings.autoTriageEnabled(app)) decisionEngine.triageIncoming(prompt) else null })
        botManager = BotManager(app, db, zeroTrust, notificationCenter, { proxyEngine.effectiveProxy() }) { task ->
            queueEngine.enqueueIncoming(task)
        }
        networkManager.externalProxyHook = { proxyEngine.effectiveProxy() }
    }

    fun initializeAsync() {
        appScope.launch {
            runCatching { zeroTrust.initialize() }
            runCatching { personaService.createDefaultIfEmpty() }
            runCatching { queueEngine.recoverOnStart() }
            runCatching { Scheduler.scheduleAll(app) }
            // Start in-app background consumers for DB queue so messages sent now are processed.
            runCatching { queueEngine.startLoop() }
        }
    }
}

class AetherApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        runCatching { com.aether.controlcenter.engine.CrashDiagnosticsEngine(this).install() }
        graph = AppGraph(this)
        graph.initializeAsync()
    }

    /** Release the in-memory response cache under memory pressure; entries stay on disk. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            runCatching { graph.cacheEngine.trimMemory() }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { graph.cacheEngine.trimMemory() }
    }
}
