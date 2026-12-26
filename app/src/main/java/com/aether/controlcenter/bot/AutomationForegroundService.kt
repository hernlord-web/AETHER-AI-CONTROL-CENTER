package com.aether.controlcenter.bot

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aether.controlcenter.AetherApplication
import com.aether.controlcenter.MainActivity
import kotlinx.coroutines.*

class AutomationForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var statusJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        val graph = (application as AetherApplication).graph
        startForegroundSafe("Automation active")
        // Queue/LLM work is ALSO kept alive by this foreground service so an answer finishes
        // even when the screen is off (and the process is not frozen by Doze).
        graph.queueEngine.startLoop()
        scope.launch {
            graph.botManager.syncRuntimeLoops()
            graph.botManager.setServiceRunning(true)
        }
        statusJob?.cancel()
        statusJob = scope.launch {
            while (isActive) {
                val rt = graph.botManager.runtime.value
                val q = graph.queueEngine.runtime.value
                updateNotification("Bots loops: ${rt.runningLoops} • Queue processing: ${q.processingTaskId != null}")
                delay(5000)
            }
        }
        return START_STICKY
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, AutomationForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, "automation")
            .setSmallIcon(com.aether.controlcenter.R.drawable.ic_launcher_foreground)
            .setContentTitle("AETHER Automation")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .addAction(0, "Stop", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundSafe(text: String) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1001, buildNotification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(1001, buildNotification(text))
    }

    private fun updateNotification(text: String) {
        val mgr = getSystemService(android.app.NotificationManager::class.java) ?: return
        mgr.notify(1001, buildNotification(text))
    }

    private fun stopEverything() {
        val graph = (application as AetherApplication).graph
        scope.launch {
            runCatching { graph.botManager.pauseAll() }
            withContext(Dispatchers.Main) {
                graph.botManager.setServiceRunning(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        running = false
        statusJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.aether.controlcenter.automation.START"
        const val ACTION_STOP = "com.aether.controlcenter.automation.STOP"
        const val EXTRA_LLM = "llm_work"

        @Volatile private var running: Boolean = false
        fun isRunning(): Boolean = running

        fun start(context: android.content.Context, llmWork: Boolean = false) {
            val i = Intent(context, AutomationForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LLM, llmWork)
            }
            runCatching { context.startForegroundService(i) }
        }

        /** Keeps the process alive while an LLM answer / queue task is running in the background. */
        fun startForLlmWork(context: android.content.Context) = start(context, llmWork = true)

        fun stop(context: android.content.Context) {
            runCatching { context.startService(Intent(context, AutomationForegroundService::class.java).apply { action = ACTION_STOP }) }
        }
    }
}
