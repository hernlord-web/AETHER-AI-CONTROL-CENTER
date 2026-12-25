package com.aether.controlcenter.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.*
import com.aether.controlcenter.AetherApplication
import com.aether.controlcenter.knowledge.MemoryScope
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class QueueDrainWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        val graph = (applicationContext as AetherApplication).graph
        graph.queueEngine.runUntilIdle(20)
        Result.success()
    }.getOrDefault(Result.retry())
}

class MonitorCheckWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        val graph = (applicationContext as AetherApplication).graph
        graph.webMonitor.checkDueSites()
        Result.success()
    }.getOrDefault(Result.retry())
}

class ReferenceProactiveWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        val graph = (applicationContext as AetherApplication).graph
        graph.referenceService.syncDueSources()
        graph.proactiveService.runDueRules()
        Result.success()
    }.getOrDefault(Result.retry())
}

class SubscriptionUpdateWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        val graph = (applicationContext as AetherApplication).graph
        val now = System.currentTimeMillis()
        for (sub in graph.db.networkDao().autoUpdateSubscriptions()) {
            val last = sub.lastUpdateAt ?: 0L
            if (now - last >= sub.intervalHours.coerceAtLeast(1) * 3600_000L) {
                graph.subscriptionService.refreshSubscription(sub.id)
            }
        }
        Result.success()
    }.getOrDefault(Result.retry())
}

class KnowledgeMaintenanceWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        val graph = (applicationContext as AetherApplication).graph
        val now = System.currentTimeMillis()
        graph.db.knowledgeDao().deleteExpiredChunks(now)
        graph.db.knowledgeDao().deleteExpiredDocs(now)
        graph.db.queueDao().pruneHistory(now - 30L * 24 * 3600 * 1000)
        Result.success()
    }.getOrDefault(Result.success())
}

object Scheduler {
    fun scheduleAll(context: Context) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrElse {
            WorkManager.initialize(context.applicationContext as android.app.Application, Configuration.Builder().build())
            WorkManager.getInstance(context)
        }
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        wm.enqueueUniquePeriodicWork(
            "aether_queue_drain",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<QueueDrainWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build()
        )
        wm.enqueueUniquePeriodicWork(
            "aether_monitor_checks",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MonitorCheckWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build()
        )
        wm.enqueueUniquePeriodicWork(
            "aether_subscription_updates",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(1, TimeUnit.HOURS).setConstraints(constraints).build()
        )
        wm.enqueueUniquePeriodicWork(
            "aether_ref_proactive",
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<ReferenceProactiveWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build()
        )
        wm.enqueueUniquePeriodicWork(
            "aether_knowledge_maintenance",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<KnowledgeMaintenanceWorker>(1, TimeUnit.DAYS).build()
        )
    }

    fun runMonitorCheckNow(context: Context) {
        WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<MonitorCheckWorker>().setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            ).build()
        )
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        val graph = (context.applicationContext as AetherApplication).graph
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                Scheduler.scheduleAll(context)
                graph.queueEngine.recoverOnStart()
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}

