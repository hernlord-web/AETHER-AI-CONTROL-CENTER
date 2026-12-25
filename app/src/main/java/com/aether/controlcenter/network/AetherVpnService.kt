package com.aether.controlcenter.network

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.aether.controlcenter.MainActivity
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.NetworkEventEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID

data class VpnUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val serverName: String = "",
    val startedAt: Long = 0L,
    val uploadBytes: Long = 0,
    val downloadBytes: Long = 0,
    val uploadBps: Long = 0,
    val downloadBps: Long = 0,
    val error: String? = null
)

class AetherVpnService : VpnService() {
    private var tunFd: ParcelFileDescriptor? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var statsJob: Job? = null
    private var connectJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                cleanup()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val serverName = intent.getStringExtra(EXTRA_SERVER_NAME).orEmpty()
                val serverIpv4 = intent.getStringExtra(EXTRA_SERVER_IPV4).orEmpty()
                val dns1 = intent.getStringExtra(EXTRA_DNS1) ?: "1.1.1.1"
                val dns2 = intent.getStringExtra(EXTRA_DNS2) ?: "1.0.0.1"
                val socksPort = intent.getIntExtra(EXTRA_SOCKS_PORT, 10808)
                if (connectJob?.isActive == true || tunFd != null) return START_STICKY
                connectJob = serviceScope.launch {
                    runCatching { establishTunnel(serverName, serverIpv4, dns1, dns2, socksPort) }
                        .onFailure { e ->
                            _state.value = VpnUiState(error = e.message ?: "VPN failed")
                            recordEvent("CONNECT", serverName, false, e.message ?: "error")
                            cleanup(stopProcess = false)
                        }
                }
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun establishTunnel(serverName: String, serverIpv4: String, dns1: String, dns2: String, socksPort: Int) {
        _state.value = VpnUiState(connecting = true, serverName = serverName)
        startAsForeground("Connecting to $serverName…")

        val builder = Builder()
            .setSession("AETHER VPN")
            .setMtu(1500)
            .addAddress("198.18.0.1", 32)
            .addDnsServer(dns1)
            .addDnsServer(dns2)
        val routes = VpnRouteMath.vpnRoutesExcluding(serverIpv4)
        for ((cidr, prefix) in routes) builder.addRoute(cidr, prefix)
        try {
            builder.addDisallowedApplication(packageName) // Prevent app UI/control sockets from routing into its own tunnel loop
        } catch (_: Exception) {}
        // Note: disallowing own package would exclude OkHttp through local SOCKS? App talks to 127.0.0.1 (loopback, never enters TUN)
        // and Xray runs under same UID; disallowing own package is safe AND eliminates child-process TUN loop entirely.
        builder.setBlocking(false)

        val pfd = builder.establish() ?: throw IllegalStateException("VPN interface could not be established (permission revoked or system limit)")
        tunFd = pfd

        val workDir = File(filesDir, "xray-work").apply { mkdirs() }
        val cfg = File(workDir, "hev.yml")
        cfg.writeText(
            """
            tunnel:
              name: aether0
              mtu: 1500
              ipv4: 198.18.0.1
              icmp: 'reply'
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: 'tcp'
              pipeline: true
            misc:
              task-stack-size: 86016
              tcp-buffer-size: 65536
              connect-timeout: 10000
              tcp-read-write-timeout: 300000
              log-level: warn
            """.trimIndent()
        )

        HevJniBridge.load()
        if (!HevJniBridge.TProxyStartService(cfg.absolutePath, pfd.fd)) {
            throw IllegalStateException("hev-socks5-tunnel native start failed")
        }
        delay(700)
        if (!HevJniBridge.TProxyIsRunning()) throw IllegalStateException("Tunnel thread exited during startup")

        _state.value = VpnUiState(connected = true, connecting = false, serverName = serverName, startedAt = System.currentTimeMillis())
        startAsForeground("Protected • $serverName")
        recordEvent("CONNECT", serverName, true, "routes=${routes.size}")

        var lastUp = 0L
        var lastDown = 0L
        var lastTs = System.currentTimeMillis()
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            while (isActive) {
                delay(2000)
                val arr = runCatching { HevJniBridge.TProxyGetStats() }.getOrNull() ?: continue
                if (arr.size >= 4) {
                    val up = arr[1]; val down = arr[3]
                    val now = System.currentTimeMillis()
                    val dt = ((now - lastTs).coerceAtLeast(1)).toDouble() / 1000.0
                    val upSpd = ((up - lastUp).coerceAtLeast(0) / dt).toLong()
                    val downSpd = ((down - lastDown).coerceAtLeast(0) / dt).toLong()
                    lastUp = up; lastDown = down; lastTs = now
                    _state.value = _state.value.copy(uploadBytes = up, downloadBytes = down, uploadBps = upSpd, downloadBps = downSpd)
                }
            }
        }
    }

    private fun cleanup(stopProcess: Boolean = true) {
        statsJob?.cancel()
        runCatching { if (HevJniBridge.TProxyIsRunning()) HevJniBridge.TProxyStopService() }
        runCatching { tunFd?.close() }
        tunFd = null
        _state.value = VpnUiState()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (stopProcess) {
            serviceScope.launch {
                (application as? com.aether.controlcenter.AetherApplication)?.let {
                    it.graph.xrayProcess.stop()
                }
            }
        }
        stopSelf()
    }

    override fun onRevoke() {
        serviceScope.launch { recordEvent("SYSTEM_REVOKE", _state.value.serverName, false, "System VPN revoked") }
        cleanup()
        super.onRevoke()
    }

    override fun onDestroy() {
        cleanup(stopProcess = false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startAsForeground(text: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                if (nm.getNotificationChannel("network") == null) {
                    nm.createNotificationChannel(android.app.NotificationChannel("network", "AETHER Network & VPN", android.app.NotificationManager.IMPORTANCE_LOW))
                }
            }
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, "network")
            .setSmallIcon(com.aether.controlcenter.R.drawable.ic_launcher_foreground)
            .setContentTitle("AETHER Network Manager")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1002, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1002, n)
        }
    }

    private suspend fun recordEvent(action: String, server: String, ok: Boolean, detail: String) {
        runCatching {
            val app = application as? com.aether.controlcenter.AetherApplication ?: return
            app.graph.db.networkDao().insertNetworkEvent(
                NetworkEventEntity(UUID.randomUUID().toString(), "aether_vpn", action, "SYSTEM_VPN", detail.take(200) + " • $server".take(100), ok)
            )
        }
    }

    companion object {
        const val ACTION_CONNECT = "com.aether.controlcenter.vpn.CONNECT"
        const val ACTION_DISCONNECT = "com.aether.controlcenter.vpn.DISCONNECT"
        const val EXTRA_SERVER_NAME = "server_name"
        const val EXTRA_SERVER_IPV4 = "server_ipv4"
        const val EXTRA_DNS1 = "dns1"
        const val EXTRA_DNS2 = "dns2"
        const val EXTRA_SOCKS_PORT = "socks_port"

        private val _state = MutableStateFlow(VpnUiState())
        val state: StateFlow<VpnUiState> = _state

        fun startService(context: Context, serverName: String, serverIpv4: String, dns1: String, dns2: String, socksPort: Int) {
            val i = Intent(context, AetherVpnService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_SERVER_NAME, serverName)
                putExtra(EXTRA_SERVER_IPV4, serverIpv4)
                putExtra(EXTRA_DNS1, dns1)
                putExtra(EXTRA_DNS2, dns2)
                putExtra(EXTRA_SOCKS_PORT, socksPort)
            }
            context.startForegroundService(i)
        }

        fun stopService(context: Context) {
            context.startService(Intent(context, AetherVpnService::class.java).apply { action = ACTION_DISCONNECT })
        }
    }
}
