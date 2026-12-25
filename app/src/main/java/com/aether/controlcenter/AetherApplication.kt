package com.aether.controlcenter

import android.app.Application
import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.LlamaCppModelEngine
import com.aether.controlcenter.ai.ModelManagerService
import com.aether.controlcenter.bot.BotManager
import com.aether.controlcenter.bot.PersonaService
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.LinkIntelligence
import com.aether.controlcenter.monitor.WebMonitorService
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
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val db: AetherDatabase by lazy { AetherDatabase.build(app) }
    val zeroTrust: ZeroTrust by lazy { ZeroTrust(app, db) }
    val notificationCenter: NotificationCenter by lazy { NotificationCenter(app, db) }
    val aiEngine: AIModelEngine by lazy { LlamaCppModelEngine(app) }
    val modelManager: ModelManagerService by lazy { ModelManagerService(app, db, aiEngine, zeroTrust) }
    val knowledgeEngine: KnowledgeEngine by lazy { KnowledgeEngine(app, db) }
    val linkIntelligence: LinkIntelligence by lazy { LinkIntelligence(knowledgeEngine) }
    val xrayProcess: XrayProcessManager by lazy { XrayProcessManager(app) }
    val networkManager: NetworkManagerService by lazy { NetworkManagerService(app, db, zeroTrust, notificationCenter, xrayProcess) }
    val subscriptionService: SubscriptionService by lazy { SubscriptionService(app, db, zeroTrust) }
    val webMonitor: WebMonitorService by lazy { WebMonitorService(db, notificationCenter, zeroTrust) { networkManager.activeProxyForHttp() } }

    lateinit var queueEngine: QueueEngine
        private set
    lateinit var botManager: BotManager
        private set
    val personaService: PersonaService by lazy { PersonaService(db, aiEngine, knowledgeEngine, zeroTrust) }

    init {
        queueEngine = QueueEngine(db, aiEngine, knowledgeEngine, linkIntelligence, notificationCenter, zeroTrust) { botManager }
        botManager = BotManager(app, db, zeroTrust, notificationCenter, { networkManager.activeProxyForHttp() }) { task ->
            queueEngine.enqueueIncoming(task)
        }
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
        graph = AppGraph(this)
        graph.initializeAsync()
    }
}
