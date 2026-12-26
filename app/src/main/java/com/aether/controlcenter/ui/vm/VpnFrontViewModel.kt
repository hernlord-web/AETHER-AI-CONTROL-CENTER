package com.aether.controlcenter.ui.vm

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.network.AetherVpnService
import com.aether.controlcenter.network.EngineId
import com.aether.controlcenter.network.EngineOptions
import com.aether.controlcenter.network.IpCountryInfo
import com.aether.controlcenter.network.ProxyEngineState
import com.aether.controlcenter.network.ProxySourceMode
import com.aether.controlcenter.network.TimezoneSpoofer
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class VpnFrontViewModel(private val graphRef: AppGraph) : BaseVm(graphRef) {
    val engineStates = graph.multiEngine.states
    val vpnState = AetherVpnService.state
    val proxyState: StateFlow<ProxyEngineState> = graph.proxyEngine.state
    val ipInfo: StateFlow<IpCountryInfo> = graph.ipIntel.info
    val tzState: StateFlow<TimezoneSpoofer.TzState> = graph.timezoneSpoofer.state

    private val _options = MutableStateFlow(EngineId.entries.associate { it to EngineOptions() })
    val options: StateFlow<Map<EngineId, EngineOptions>> = _options.asStateFlow()

    /** Key of the engine currently starting/stopping (for spinners). Null when idle. */
    private val _busyEngine = MutableStateFlow<String?>(null)
    val busyEngine: StateFlow<String?> = _busyEngine

    /** True while a VPN connect attempt is in flight (system VPN path). */
    private val _vpnBusy = MutableStateFlow(false)
    val vpnBusy: StateFlow<Boolean> = _vpnBusy

    /** True while a Proxy-Only connect attempt is in flight (SOCKS5 path). */
    private val _proxyBusy = MutableStateFlow(false)
    val proxyBusy: StateFlow<Boolean> = _proxyBusy

    private val _ipChecking = MutableStateFlow(false)
    val ipChecking: StateFlow<Boolean> = _ipChecking

    private val _vpnPending = MutableStateFlow<Pair<EngineId, EngineOptions>?>(null)
    val vpnPending: StateFlow<Pair<EngineId, EngineOptions>?> = _vpnPending

    private val prefs = graphRef.publicContext.getSharedPreferences("aether_vpn_front", Context.MODE_PRIVATE)
    private val _connectionMode = MutableStateFlow(prefs.getString("connection_mode", "VPN") ?: "VPN") // VPN by default; PROXY only when user chooses
    val connectionMode: StateFlow<String> = _connectionMode.asStateFlow()

    private val _selectedEngine = MutableStateFlow(EngineId.AETHER)
    val selectedEngine: StateFlow<EngineId> = _selectedEngine.asStateFlow()

    /** Generation counters so a newer toggle always wins over a slow in-flight start. */
    private var vpnGen = 0
    private var proxyGen = 0

    fun setSelectedEngine(e: EngineId) { _selectedEngine.value = e }

    /**
     * Selects the default mode (used by the System VPN / Proxy Only mode chips).
     * Switching the selected mode does NOT connect or disconnect anything — the two transports are
     * started and stopped by their own dedicated buttons (circular VPN power button / Proxy button).
     */
    fun setConnectionMode(mode: String) {
        val m = if (mode.uppercase() == "PROXY") "PROXY" else "VPN"
        _connectionMode.value = m
        prefs.edit().putString("connection_mode", m).apply()
    }

    /** Hard stop everything: system VPN, TUN, native engines, manual app proxy, and restore timezone. */
    fun stopAllAndVpn() {
        vpnGen++
        proxyGen++
        // Immediate, synchronous teardown — no waiting on coroutines so the UI reacts on the same tap.
        runCatching { AetherVpnService.stopService(graphRef.publicContext) }
        runCatching { graphRef.multiEngine.emergencyStopAllSync() }
        runCatching { graphRef.timezoneSpoofer.onTunnelStopped() }
        _vpnBusy.value = false
        _proxyBusy.value = false
        _busyEngine.value = null
        viewModelScope.launch {
            runCatching { graphRef.xrayProcess.stop() }
            runCatching { graphRef.networkManager.setManualAppProxyHostPort(null) }
            show("VPN and proxy stopped")
            checkIp(true)
        }
    }

    /**
     * VPN power button. Toggles ONLY the System VPN:
     *  - if VPN is connected / connecting → stop the VPN immediately (single tap).
     *  - if VPN is off → start it with the selected engine.
     * It never starts or stops Proxy-Only mode.
     */
    fun toggleMainPower() {
        val vpnOn = vpnState.value.connected || vpnState.value.connecting || _vpnBusy.value
        if (vpnOn) stopVpnNow() else connectVpn(_selectedEngine.value)
    }

    /** Stops ONLY the System VPN (immediate). Proxy-Only mode is left untouched if it is not involved. */
    fun stopVpnNow() {
        vpnGen++
        _vpnBusy.value = false
        _vpnPending.value = null
        runCatching { AetherVpnService.stopService(graphRef.publicContext) }
        runCatching { graphRef.multiEngine.emergencyStopAllSync() }
        runCatching { graphRef.timezoneSpoofer.onTunnelStopped() }
        _busyEngine.value = null
        viewModelScope.launch {
            runCatching { graphRef.xrayProcess.stop() }
            runCatching { graphRef.networkManager.setManualAppProxyHostPort(null) }
            show("VPN stopped")
            checkIp(true)
        }
    }

    /**
     * Proxy-mode button. Toggles ONLY Proxy-Only mode (local SOCKS5, no System VPN):
     *  - if a proxy engine is running / starting → stop it immediately.
     *  - otherwise → start the selected engine as a SOCKS5 proxy.
     * It never starts or stops the System VPN.
     */
    fun toggleProxyMode() {
        val proxyOn = proxyBusy.value || engineStates.value.values.any { it.running || it.starting }
        if (proxyOn) stopProxyNow() else connectProxy(_selectedEngine.value)
    }

    /** Stops ONLY Proxy-Only mode (immediate). */
    fun stopProxyNow() {
        proxyGen++
        _proxyBusy.value = false
        _busyEngine.value = null
        runCatching { graphRef.multiEngine.emergencyStopAllSync() }
        runCatching { graphRef.timezoneSpoofer.onTunnelStopped() }
        viewModelScope.launch {
            runCatching { graphRef.networkManager.setManualAppProxyHostPort(null) }
            show("Proxy stopped")
            checkIp(true)
        }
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
            result.onFailure {
                if (force) show("IP check: ${it.message?.take(100)}")
            }
            // Fake timezone follows the exit IP automatically whenever it is tunneled.
            result.onSuccess { info ->
                if (info.tunneled && info.timezone.isNotBlank()) {
                    runCatching { graph.timezoneSpoofer.applyForIp(info) }
                }
            }
            _ipChecking.value = false
        }
    }

    /** Proxy Only: start a local SOCKS5 engine. Does NOT touch the System VPN. */
    fun connectProxy(engine: EngineId) {
        if (_proxyBusy.value) return
        val gen = ++proxyGen
        viewModelScope.launch {
            _proxyBusy.value = true
            _busyEngine.value = engine.key
            val opts = _options.value[engine] ?: EngineOptions()
            try {
                val r = graph.multiEngine.start(engine, opts)
                if (gen != proxyGen) return@launch
                r.onSuccess { st ->
                    graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${st.socksPort}")
                    show("${engine.title} SOCKS5 verified on 127.0.0.1:${st.socksPort}")
                    checkIp(force = true)
                }.onFailure { if (it.message != "Stopped by user") show("${engine.title} failed: ${it.message?.take(140)}") }
            } finally {
                if (gen == proxyGen) { _proxyBusy.value = false; _busyEngine.value = null }
            }
        }
    }

    /** System VPN: start TUN + engine. Does NOT touch Proxy-Only mode (unless the same engine chain must be replaced). */
    fun connectVpn(engine: EngineId) {
        if (_vpnBusy.value) return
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
        val gen = ++vpnGen
        viewModelScope.launch {
            _vpnBusy.value = true
            _busyEngine.value = engine.key
            try {
                val r = graph.multiEngine.startWithSystemVpn(engine, opts)
                if (gen != vpnGen) return@launch
                r.onSuccess { st ->
                    graph.networkManager.setManualAppProxyHostPort("127.0.0.1:${st.socksPort}")
                    show("${engine.title} System VPN active • exit ${st.exitIp} (${st.exitCountry})")
                    checkIp(force = true)
                }.onFailure { if (it.message != "Stopped by user") show("${engine.title} VPN failed: ${it.message?.take(140)}") }
            } finally {
                if (gen == vpnGen) { _vpnBusy.value = false; _busyEngine.value = null }
            }
        }
    }

    fun stopEngine(engine: EngineId) {
        stopAllAndVpn()
    }

    /**
     * Clears leftover transient flags ("starting", busy) that can get stuck if the screen was left
     * mid-connect or the process was recreated. It never touches a genuinely running tunnel/engine.
     */
    fun clearStaleBusyState() {
        val vpnConnected = vpnState.value.connected
        if (!vpnConnected && !com.aether.controlcenter.network.AetherVpnService.instanceAlive) {
            _vpnBusy.value = false
            _vpnPending.value = null
        }
        if (_busyEngine.value == "stop_all" || _busyEngine.value == "auto_best") _busyEngine.value = null
        val anyReal = engineStates.value.values.any { it.running }
        if (!anyReal) _proxyBusy.value = false
    }

    /**
     * Auto-pick the best engine: probes every engine that can be measured and selects the one with
     * the lowest verified HTTPS exit latency + healthiest exit IP. Falls back to the fastest SHARD
     * candidate ranking when probing is not possible.
     */
    fun pickBestEngine() {
        if (_busyEngine.value == "auto_best" || _busyEngine.value != null) return
        viewModelScope.launch {
            _busyEngine.value = "auto_best"
            try {
                val report = graph.multiEngine.pickBestEngine(_options.value)
                if (report != null) {
                    _selectedEngine.value = report.engine
                    _options.value = _options.value + (report.engine to (_options.value[report.engine] ?: EngineOptions()))
                    show("Best: ${report.engine.title} • ${report.latencyMs} ms • exit ${report.exitIp.ifBlank { "?" }} ${report.exitCountry} • health ${report.healthScore}/100")
                } else {
                    show("No engine could be probed right now — try again")
                }
            } catch (e: Exception) {
                show("Auto-pick failed: ${e.message?.take(120)}")
            } finally {
                _busyEngine.value = null
            }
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

    // ---- Fake timezone controls ----
    fun setTimezoneSpoof(enabled: Boolean) {
        graph.timezoneSpoofer.enabled = enabled
        if (!enabled) {
            graph.timezoneSpoofer.restore()
            show("IP timezone spoofing off — device timezone restored")
        } else {
            val tz = ipInfo.value.timezone.ifBlank { ipInfo.value.countryCode }
            if (ipInfo.value.tunneled && tz.isNotBlank()) {
                graph.timezoneSpoofer.applyForIp(ipInfo.value)
                show("IP timezone spoofing on")
            } else {
                show("IP timezone spoofing on — it applies automatically when the VPN is connected")
            }
        }
    }

    fun timezoneSpoofEnabled(): Boolean = graph.timezoneSpoofer.enabled
}
