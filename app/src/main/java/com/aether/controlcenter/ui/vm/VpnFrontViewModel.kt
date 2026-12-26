package com.aether.controlcenter.ui.vm

import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.network.AetherVpnService
import com.aether.controlcenter.network.EngineId
import com.aether.controlcenter.network.EngineOptions
import com.aether.controlcenter.network.IpCountryInfo
import com.aether.controlcenter.network.IpIntelEngine
import com.aether.controlcenter.network.ProxyEngineState
import com.aether.controlcenter.network.ProxySourceMode
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class VpnFrontViewModel(private val graphRef: AppGraph) : BaseVm(graphRef) {
    val engineStates = graph.multiEngine.states
    val vpnState = AetherVpnService.state
    val proxyState: StateFlow<ProxyEngineState> = graph.proxyEngine.state
    val ipInfo: StateFlow<IpCountryInfo> = graph.ipIntel.info

    private val _options = MutableStateFlow(EngineId.entries.associate { it to EngineOptions() })
    val options: StateFlow<Map<EngineId, EngineOptions>> = _options.asStateFlow()

    private val _busyEngine = MutableStateFlow<String?>(null)
    val busyEngine: StateFlow<String?> = _busyEngine

    private val _ipChecking = MutableStateFlow(false)
    val ipChecking: StateFlow<Boolean> = _ipChecking

    private val _vpnPending = MutableStateFlow<Pair<EngineId, EngineOptions>?>(null)
    val vpnPending: StateFlow<Pair<EngineId, EngineOptions>?> = _vpnPending

    private val prefs = graphRef.publicContext.getSharedPreferences("aether_vpn_front", android.content.Context.MODE_PRIVATE)
    private val _connectionMode = MutableStateFlow(prefs.getString("connection_mode", "VPN") ?: "VPN") // VPN by default; PROXY only when user chooses
    val connectionMode: StateFlow<String> = _connectionMode.asStateFlow()

    private val _selectedEngine = MutableStateFlow(EngineId.AETHER)
    val selectedEngine: StateFlow<EngineId> = _selectedEngine.asStateFlow()

    fun setSelectedEngine(e: EngineId) { _selectedEngine.value = e }

    fun setConnectionMode(mode: String) {
        val m = if (mode.uppercase() == "PROXY") "PROXY" else "VPN"
        _connectionMode.value = m
        prefs.edit().putString("connection_mode", m).apply()
        // Switching explicitly to Proxy disconnects System VPN so the mode is never ambiguous.
        if (m == "PROXY" && vpnState.value.connected) {
            viewModelScope.launch {
                graphRef.multiEngine.stopSystemVpn(EngineId.AETHER)
                graphRef.multiEngine.stopAll()
                graphRef.networkManager.setManualAppProxyHostPort(null)
            }
        }
    }

    fun stopAllAndVpn() {
        viewModelScope.launch {
            _busyEngine.value = "stop_all"
            runCatching {
                graphRef.multiEngine.stopAll()
                graphRef.networkManager.setManualAppProxyHostPort(null)
            }
            show("VPN and proxy stopped")
            checkIp(true)
            _busyEngine.value = null
        }
    }

    fun toggleMainPower() {
        val anyActive = vpnState.value.connected || vpnState.value.connecting || engineStates.value.values.any { it.running || it.starting }
        if (anyActive) stopAllAndVpn()
        else if (_connectionMode.value == "PROXY") connectProxy(_selectedEngine.value)
        else connectVpn(_selectedEngine.value)
    }

    fun updateOptions(engine: EngineId, transform: (EngineOptions) -> EngineOptions) {
        _options.value = _options.value + (engine to transform(_options.value[engine] ?: EngineOptions()))
    }

    fun checkIp(force: Boolean = true) {
        viewModelScope.launch {
            _ipChecking.value = true
            val exitPair = graph.multiEngine.activeSocksProxy()
            val routeLabel = when {
                exitPair != null -> "${EngineId.fromKey(exitPair.second.id)?.title ?: exitPair.second.id} Exit${if (vpnState.value.connected) " • System VPN" else " • SOCKS"}"
                vpnState.value.connected -> "System VPN (Xray)"
                proxyState.value.mode == ProxySourceMode.INSIDE.name && proxyState.value.verified == true -> "Inside Proxy"
                else -> "Direct"
            }
            val result = if (exitPair != null) {
                graph.ipIntel.checkWithProxy(exitPair.first, force = force, routeLabel = routeLabel, explicitProxy = true)
            } else if (vpnState.value.connected && graph.xrayProcess.currentStatus().running) {
                val xp = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", graph.xrayProcess.currentStatus().socksPort))
                graph.ipIntel.checkWithProxy(xp, force = force, routeLabel = routeLabel, explicitProxy = true)
            } else {
                graph.ipIntel.check(force = force, routeLabel = routeLabel)
            }
            result.onFailure { show("IP check: ${it.message?.take(100)}") }
            _ipChecking.value = false
        }
    }

    fun connectProxy(engine: EngineId) {
        if (_busyEngine.value != null) return
        viewModelScope.launch {
            _busyEngine.value = engine.key
            val opts = _options.value[engine] ?: EngineOptions()
            val r = graph.multiEngine.start(engine, opts)
            r.onSuccess { st ->
                graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${st.socksPort}")
                show("${engine.title} SOCKS5 verified on 127.0.0.1:${st.socksPort}")
                checkIp(force = true)
            }.onFailure { if (it.message != "Stopped by user") show("${engine.title} failed: ${it.message?.take(140)}") }
            _busyEngine.value = null
        }
    }

    fun connectVpn(engine: EngineId) {
        if (_busyEngine.value != null) return
        val opts = _options.value[engine] ?: EngineOptions()
        if (graph.networkManager.needsVpnPermission()) {
            _vpnPending.value = engine to opts
            return
        }
        startVpnNow(engine, opts)
    }

    fun onVpnPermissionResult(granted: Boolean) {
        val p = _vpnPending.value
        _vpnPending.value = null
        if (!granted) { show("Android VPN permission was denied"); return }
        if (p != null) startVpnNow(p.first, p.second)
    }

    private fun startVpnNow(engine: EngineId, opts: EngineOptions) {
        viewModelScope.launch {
            _busyEngine.value = engine.key
            val r = graph.multiEngine.startWithSystemVpn(engine, opts)
            r.onSuccess { st ->
                graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${st.socksPort}")
                show("${engine.title} System VPN active • exit ${st.exitIp} (${st.exitCountry})")
                checkIp(force = true)
            }.onFailure { if (it.message != "Stopped by user") show("${engine.title} VPN failed: ${it.message?.take(140)}") }
            _busyEngine.value = null
        }
    }

    fun stopEngine(engine: EngineId) {
        viewModelScope.launch {
            _busyEngine.value = "stop_all"
            graph.multiEngine.stopAll()
            graph.networkManager.setManualAppProxyHostPort(null)
            show("VPN, chain and all engines stopped")
            checkIp(force = true)
            _busyEngine.value = null
        }
    }

    fun applyInsideProxy(input: String) {
        viewModelScope.launch {
            graph.proxyEngine.saveInsideProxy(input)
                .onSuccess { show(it) }
                .onFailure { show("Inside proxy: ${it.message?.take(140)}") }
            checkIp(force = true)
        }
    }

    fun setProxyMode(mode: ProxySourceMode) {
        viewModelScope.launch {
            runCatching { graph.proxyEngine.setMode(mode) }
                .onSuccess { show("App proxy mode: ${mode.label}"); checkIp(force = true) }
                .onFailure { show(it.message ?: "Could not switch proxy mode") }
        }
    }

    fun setTotalProxy(enabled: Boolean) {
        viewModelScope.launch {
            graph.proxyEngine.setAppTotalProxy(enabled)
                .onSuccess { show(it) }
                .onFailure { show("App Total Proxy: ${it.message}") }
        }
    }

    fun verifyProxy() {
        viewModelScope.launch { graph.proxyEngine.verifyCurrent() }
    }

    fun openTelegramProxy(input: String) {
        val r = graph.proxyEngine.openInTelegram(input)
        show(r.getOrElse { "Could not open Telegram: ${it.message}" })
    }

    fun shareTelegramProxy(input: String): String? = runCatching { graph.proxyEngine.telegramShareUrl(input) }.getOrNull()
}
