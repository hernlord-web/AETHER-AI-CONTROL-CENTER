package com.aether.controlcenter.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.aether.controlcenter.MainActivity
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.NotificationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

internal val Context.notifyPrefs by preferencesDataStore(name = "aether_notifications")

data class NotificationSettings(
    val sound: Boolean = true,
    val vibration: Boolean = true,
    val quietHoursEnabled: Boolean = true,
    val quietStartMinutes: Int = 23 * 60,
    val quietEndMinutes: Int = 7 * 60,
    val categoryWeb: Boolean = true,
    val categoryBots: Boolean = true,
    val categoryNetwork: Boolean = true,
    val categoryQueue: Boolean = true
)

object NotifyCategories {
    const val WEB = "WEB_MONITOR"
    const val BOTS = "BOTS"
    const val NETWORK = "NETWORK"
    const val QUEUE = "QUEUE"
    const val ERRORS = "ERRORS"
    const val AI = "AI"
}

class NotificationCenter(private val context: Context, private val db: AetherDatabase) {

    private val kSound = booleanPreferencesKey("sound")
    private val kVib = booleanPreferencesKey("vibration")
    private val kQuiet = booleanPreferencesKey("quiet_enabled")
    private val kQStart = intPreferencesKey("quiet_start")
    private val kQEnd = intPreferencesKey("quiet_end")
    private val kCatWeb = booleanPreferencesKey("cat_web")
    private val kCatBots = booleanPreferencesKey("cat_bots")
    private val kCatNet = booleanPreferencesKey("cat_network")
    private val kCatQueue = booleanPreferencesKey("cat_queue")

    init {
        createChannels()
    }

    private fun createChannels() {
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = listOf(
            Triple("automation", "Bots & Automation", NotificationManager.IMPORTANCE_DEFAULT),
            Triple("monitor_alerts", "Website Change Alerts", NotificationManager.IMPORTANCE_HIGH),
            Triple("network", "Network & VPN", NotificationManager.IMPORTANCE_LOW),
            Triple("queue", "AI Queue & Tasks", NotificationManager.IMPORTANCE_DEFAULT),
            Triple("errors", "Errors & Security", NotificationManager.IMPORTANCE_HIGH)
        )
        for ((id, name, importance) in channels) {
            mgr.createNotificationChannel(NotificationChannel(id, name, importance))
        }
    }

    val settings: Flow<NotificationSettings> = context.notifyPrefs.data.map { p ->
        NotificationSettings(
            sound = p[kSound] ?: true,
            vibration = p[kVib] ?: true,
            quietHoursEnabled = p[kQuiet] ?: true,
            quietStartMinutes = p[kQStart] ?: 23 * 60,
            quietEndMinutes = p[kQEnd] ?: 7 * 60,
            categoryWeb = p[kCatWeb] ?: true,
            categoryBots = p[kCatBots] ?: true,
            categoryNetwork = p[kCatNet] ?: true,
            categoryQueue = p[kCatQueue] ?: true
        )
    }

    suspend fun updateSettings(s: NotificationSettings) {
        context.notifyPrefs.edit {
            it[kSound] = s.sound
            it[kVib] = s.vibration
            it[kQuiet] = s.quietHoursEnabled
            it[kQStart] = s.quietStartMinutes
            it[kQEnd] = s.quietEndMinutes
            it[kCatWeb] = s.categoryWeb
            it[kCatBots] = s.categoryBots
            it[kCatNet] = s.categoryNetwork
            it[kCatQueue] = s.categoryQueue
        }
    }

    fun isQuietNow(s: NotificationSettings, nowMinutes: Int): Boolean {
        if (!s.quietHoursEnabled) return false
        return if (s.quietStartMinutes > s.quietEndMinutes) {
            nowMinutes >= s.quietStartMinutes || nowMinutes < s.quietEndMinutes
        } else nowMinutes in s.quietStartMinutes until s.quietEndMinutes
    }

    suspend fun notify(
        category: String,
        title: String,
        body: String,
        priority: Int = 0,
        dedupKey: String = "",
        dedupWindowMs: Long = 30 * 60 * 1000L,
        soundUri: String? = null
    ): Boolean {
        val now = System.currentTimeMillis()
        if (dedupKey.isNotBlank() && db.systemDao().findRecentByDedupKey(dedupKey, now - dedupWindowMs) != null) {
            return false
        }
        val s = settings.first()
        val cal = java.util.Calendar.getInstance()
        val nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        val categoryEnabled = when (category) {
            NotifyCategories.WEB -> s.categoryWeb
            NotifyCategories.BOTS -> s.categoryBots
            NotifyCategories.NETWORK -> s.categoryNetwork
            NotifyCategories.QUEUE -> s.categoryQueue
            else -> true
        }
        val quiet = isQuietNow(s, nowMin) && priority < 2
        var delivered = false
        if (categoryEnabled && !quiet) {
            delivered = postOsNotification(category, title, body, priority, s, soundUri)
        }
        db.systemDao().insertNotification(
            NotificationEntity(
                id = UUID.randomUUID().toString(),
                category = category,
                title = title.take(120),
                body = body.take(2000),
                priority = priority,
                delivered = delivered,
                dedupKey = dedupKey,
                createdAt = now
            )
        )
        return delivered
    }

    private fun postOsNotification(category: String, title: String, body: String, priority: Int, s: NotificationSettings, soundUri: String? = null): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val channel = when (category) {
            NotifyCategories.WEB -> {
                if (!soundUri.isNullOrBlank() && soundUri != "default") {
                    val cid = "monitor_alerts_${kotlin.math.abs(soundUri.hashCode())}"
                    if (Build.VERSION.SDK_INT >= 26) {
                        runCatching {
                            val mgr = context.getSystemService(NotificationManager::class.java)
                            val ch = NotificationChannel(cid, "Website Change Alerts (Custom)", NotificationManager.IMPORTANCE_HIGH)
                            ch.setSound(android.net.Uri.parse(soundUri), android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build())
                            mgr?.createNotificationChannel(ch)
                        }
                    }
                    cid
                } else "monitor_alerts"
            }
            NotifyCategories.BOTS -> "automation"
            NotifyCategories.NETWORK -> "network"
            NotifyCategories.QUEUE, NotifyCategories.AI -> "queue"
            else -> "errors"
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_notifications", true)
        }
        val pi = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(com.aether.controlcenter.R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body.take(180))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(if (priority >= 2) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setVibrate(if (s.vibration) longArrayOf(0, 180, 80, 180) else longArrayOf(0))
            .apply {
                if (!s.sound) setSilent(true)
                else if (!soundUri.isNullOrBlank() && Build.VERSION.SDK_INT < 26) setSound(android.net.Uri.parse(soundUri))
            }
            .build()
        return try {
            NotificationManagerCompat.from(context).notify((System.currentTimeMillis() % 100000).toInt(), n)
            true
        } catch (e: SecurityException) {
            false
        }
    }
}
