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
import com.aether.controlcenter.AetherApplication
import com.aether.controlcenter.MainActivity
import com.aether.controlcenter.data.db.NetworkEventEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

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
    private val cleaned = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        instanceAlive = true
        activeInstance = this
        cleaned.set(false)
    }

    /** Called from [stopService] so an in-flight connect is aborted synchronously on the same tap. */
    private fun killForStop() {
        connectJob?.cancel()
        connectJob = null
        statsJob?.cancel()
        statsJob = null
        cleaned.set(true)
        runCatching { if (HevJniBridge.TProxyIsRunning()) HevJniBridge.TProxyStopService() }
        runCatching { tunFd?.close() }
        tunFd = null
        activeSocksPort = 0
        unregisterNetworkCallback()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                cleanup(stopEngines = true)
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val serverName = intent.getStringExtra(EXTRA_SERVER_NAME).orEmpty()
                val serverIpv4 = intent.getStringExtra(EXTRA_SERVER_IPV4).orEmpty()
                val dns1 = intent.getStringExtra(EXTRA_DNS1) ?: HevConfig.MAP_DNS_ADDRESS
                val dns2 = intent.getStringExtra(EXTRA_DNS2) ?: ""
                val socksPort = intent.getIntExtra(EXTRA_SOCKS_PORT, 10808)
                val mtu = intent.getIntExtra(EXTRA_MTU, 1500).coerceIn(1280, 9000)
                instanceAlive = true
                if (tunFd != null) {
                    if (_state.value.connected && _state.value.serverName == serverName && socksPort == activeSocksPort) {
                        return START_STICKY
                    }
                    cleanup(stopEngines = false)
                    cleaned.set(false)
                }
                cleaned.set(false)
                connectJob?.cancel()
                connectJob = serviceScope.launch {
                    runCatching { establishTunnel(serverName, serverIpv4, dns1, dns2, socksPort, mtu) }
                        .onFailure { e ->
                            if (e !is CancellationException) {
                                _state.value = VpnUiState(error = e.message ?: "VPN failed")
                                recordEvent("CONNECT", serverName, false, e.message ?: "error")
                                cleanup(stopEngines = true)
                            }
                        }
                }
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private var activeSocksPort: Int = 0
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    /** Keeps the TUN's underlying network in sync with the real (non-VPN) network so traffic resumes after Wi-Fi↔cellular switches. */
    private fun updateUnderlyingNetworks() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val phys = cm.allNetworks.filter { n ->
                runCatching {
                    val caps = cm.getNetworkCapabilities(n) ?: return@runCatching false
                    caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                }.getOrDefault(false)
            }
            setUnderlyingNetworks(if (phys.isEmpty()) null else phys.toTypedArray())
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { updateUnderlyingNetworks() }
                override fun onLost(network: android.net.Network) { updateUnderlyingNetworks() }
                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) { updateUnderlyingNetworks() }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
            updateUnderlyingNetworks()
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
        runCatching { setUnderlyingNetworks(null) }
    }

    private suspend fun establishTunnel(serverName: String, serverIpv4: String, dns1: String, dns2: String, socksPort: Int, mtu: Int = 1500) {
        _state.value = VpnUiState(connecting = true, serverName = serverName)
        startAsForeground("Connecting to $serverName…")

        val iranDirect = VpnPrefs.iranBypassEnabled(this)
        val routeLog: String
        val builder = Builder()
            .setSession("AETHER VPN ($serverName)")
            .setMtu(mtu)
            .addAddress(HevConfig.TUN_IPV4, HevConfig.TUN_IPV4_PREFIX)
        // Full IPv4 default route: every app's traffic enters the TUN and is forwarded to the exit engine's SOCKS5.
        builder.addRoute("0.0.0.0", 0)
        // IPv6: give the TUN an address and route ::/0 so IPv6-capable apps are captured by the tunnel too
        // (hev-socks5-tunnel is dual-stack); without the IPv6 route apps would leak around the VPN.
        runCatching {
            builder.addAddress(HevConfig.TUN_IPV6, HevConfig.TUN_IPV6_PREFIX)
            builder.addRoute("::", 0)
        }
        // DNS: apps must use hev's mapped DNS (198.18.0.2) so names are resolved at the exit side.
        builder.addDnsServer(HevConfig.MAP_DNS_ADDRESS)
        // Base rule "Iran": on Android 13+ Iranian ranges are excluded from the TUN routes (they go direct via the
        // ISP); older releases fall back to explicit split routes that leave the same space out.
        if (Build.VERSION.SDK_INT >= 33) {
            val excluded = mutableListOf<String>("127.0.0.0/8")
            if (serverIpv4.isNotBlank() && !serverIpv4.contains(':')) excluded.add("$serverIpv4/32")
            if (iranDirect) excluded.addAll(IranBypass.cidrs(this))
            var excludedOk = 0
            for (c in excluded) {
                IranBypass.parseCidr(c)?.let { (ip, prefix) ->
                    runCatching { builder.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName(ip), prefix)) }
                        .onSuccess { excludedOk++ }
                }
            }
            routeLog = "0.0.0.0/0 + ::/0 (excludeRoute=$excludedOk, iranDirect=$iranDirect)"
        } else {
            val routes = if (iranDirect) IranBypass.vpnRoutes(serverIpv4, true, this)
            else VpnRouteMath.vpnRoutesExcluding(serverIpv4)
            for ((cidr, prefix) in routes) builder.addRoute(cidr, prefix)
            routeLog = "routes=${routes.size} + ::/0 (iranDirect=$iranDirect)"
        }
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {}

        val pfd = builder.establish() ?: throw IllegalStateException("VPN interface could not be established (permission revoked or system limit)")
        if (!currentCoroutineContext().isActive || cleaned.get()) {
            runCatching { pfd.close() }
            return
        }
        tunFd = pfd
        activeSocksPort = socksPort
        updateUnderlyingNetworks()
        registerNetworkCallback()

        val workDir = File(filesDir, "xray-work").apply { mkdirs() }
        val cfg = File(workDir, "hev.yml")
        cfg.writeText(HevConfig.buildYaml(socksPort, mtu))

        HevJniBridge.load()
        if (!HevJniBridge.TProxyStartService(cfg.absolutePath, pfd.fd)) {
            throw IllegalStateException("hev-socks5-tunnel native start failed")
        }
        delay(700)
        if (!currentCoroutineContext().isActive || cleaned.get()) {
            runCatching { HevJniBridge.TProxyStopService() }
            // onDestroy's cleanup() may have run before this fd was assigned, so release it here explicitly.
            runCatching { tunFd?.close() }
            tunFd = null
            unregisterNetworkCallback()
            return
        }
        if (!HevJniBridge.TProxyIsRunning()) throw IllegalStateException("Tunnel thread exited during startup")

        _state.value = VpnUiState(connected = true, connecting = false, serverName = serverName, startedAt = System.currentTimeMillis())
        startAsForeground("Protected • $serverName")
        recordEvent("CONNECT", serverName, true, "$routeLog socks=$socksPort dns=${HevConfig.MAP_DNS_ADDRESS}")

        var lastUp = 0L
        var lastDown = 0L
        var lastTs = System.currentTimeMillis()
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            while (isActive && _state.value.connected) {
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

    private fun cleanup(stopEngines: Boolean) {
        if (!cleaned.compareAndSet(false, true)) return
        val prev = _state.value
        statsJob?.cancel()
        statsJob = null
        val activeConnect = connectJob
        connectJob = null
        if (activeConnect != null && activeConnect.isActive) activeConnect.cancel()

        runCatching { if (HevJniBridge.TProxyIsRunning()) HevJniBridge.TProxyStopService() }
        runCatching { tunFd?.close() }
        tunFd = null
        activeSocksPort = 0
        unregisterNetworkCallback()
        _state.value = VpnUiState()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }

        val graph = (application as? AetherApplication)?.graph
        if (stopEngines) {
            runCatching { (graph?.multiEngine ?: MultiEngineManager.getInstance(this)).emergencyStopAllSync() }
        }
        val scopeForCleanup = graph?.appScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scopeForCleanup.launch {
            graph?.let { g ->
                runCatching { g.networkManager.setManualAppProxyHostPort(null) }
                runCatching { g.xrayProcess.stop() }
            }
        }
        runCatching { stopSelf() }
        if (prev.connected || prev.connecting) {
            serviceScope.launch { recordEvent("DISCONNECT", prev.serverName, true, if (stopEngines) "Stopped TUN + all engines" else "Reconfiguring TUN") }
        }
    }

    override fun onRevoke() {
        _state.value = VpnUiState()
        cleanup(stopEngines = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        cleanup(stopEngines = true)
        serviceScope.cancel()
        instanceAlive = false
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        cleanup(stopEngines = true)
        super.onTaskRemoved(rootIntent)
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
            val app = application as? AetherApplication ?: return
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
        const val EXTRA_MTU = "mtu"

        @Volatile var instanceAlive: Boolean = false
            private set

        private val _state = MutableStateFlow(VpnUiState())
        val state: StateFlow<VpnUiState> = _state

        /** Set by the service instance so stopService() can cancel an in-flight connect synchronously. */
        @Volatile private var activeInstance: AetherVpnService? = null

        fun startService(context: Context, serverName: String, serverIpv4: String, dns1: String, dns2: String, socksPort: Int, mtu: Int = 1500) {
            val i = Intent(context, AetherVpnService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_SERVER_NAME, serverName)
                putExtra(EXTRA_SERVER_IPV4, serverIpv4)
                putExtra(EXTRA_DNS1, dns1)
                putExtra(EXTRA_DNS2, dns2)
                putExtra(EXTRA_SOCKS_PORT, socksPort)
                putExtra(EXTRA_MTU, mtu)
            }
            context.startForegroundService(i)
        }

        /**
         * Stops the System VPN immediately and synchronously:
         *  - flips the observable state to disconnected at once (UI reacts on the same tap),
         *  - cancels any in-flight connect job so a slow "connecting" can never resurrect the tunnel,
         *  - kills the native tunnel + every engine process,
         *  - tears down the VpnService instance (onDestroy → cleanup → stopSelf).
         */
        fun stopService(context: Context) {
            // Abort any in-flight connect (engine-first start runs before the TUN exists, so it polls this epoch).
            VpnStopSignal.bump()
            // Update UI state immediately so observers never see a stale connected=true flag.
            _state.value = VpnUiState()
            runCatching { activeInstance?.killForStop() }
            runCatching { MultiEngineManager.getInstance(context).emergencyStopAllSync() }
            runCatching { context.stopService(Intent(context, AetherVpnService::class.java)) }
        }
    }
}
