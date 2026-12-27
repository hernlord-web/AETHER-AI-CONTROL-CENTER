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
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.launch

class VpnFrontViewModel(private val graphRef: AppGraph) : BaseVm(graphRef) {
    val engineStates = graph.multiEngine.states
    val vpnState = AetherVpnService.state
    val proxyState: StateFlow<ProxyEngineState> = graph.proxyEngine.state
    val ipInfo: StateFlow<IpCountryInfo> = graph.ipIntel.info
    val tzState: StateFlow<TimezoneSpoofer.TzState> = graph.timezoneSpoofer.state

    private val prefs = graphRef.publicContext.getSharedPreferences("aether_vpn_front", Context.MODE_PRIVATE)

    // Per-engine settings are persisted (JSON in SharedPreferences) so the single power button
    // always reconnects with the protocol + exit location + key the user configured.
    private val _options = MutableStateFlow(loadOptions())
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

    /** True while Proxy-Only mode (local SOCKS5, no System VPN) is active — separate from the VPN state. */
    private val _proxyActive = MutableStateFlow(false)
    val proxyActive: StateFlow<Boolean> = _proxyActive

    private val _ipChecking = MutableStateFlow(false)
    val ipChecking: StateFlow<Boolean> = _ipChecking

    private val _vpnPending = MutableStateFlow<Pair<EngineId, EngineOptions>?>(null)
    val vpnPending: StateFlow<Pair<EngineId, EngineOptions>?> = _vpnPending

    private val _connectionMode = MutableStateFlow(prefs.getString("connection_mode", "VPN") ?: "VPN") // VPN by default; PROXY only when user chooses
    val connectionMode: StateFlow<String> = _connectionMode.asStateFlow()

    private val _selectedEngine = MutableStateFlow(
        runCatching { EngineId.valueOf(prefs.getString("selected_engine", "AETHER") ?: "AETHER") }.getOrDefault(EngineId.AETHER)
    )
    val selectedEngine: StateFlow<EngineId> = _selectedEngine.asStateFlow()
    /** Public context for the settings sheet (persistence helpers). */
    val appContext: Context get() = graphRef.publicContext

    /** Generation counters so a newer toggle always wins over a slow in-flight start. */
    private var vpnGen = 0
    private var proxyGen = 0

    fun setSelectedEngine(e: EngineId) {
        _selectedEngine.value = e
        prefs.edit().putString("selected_engine", e.name).commit()
    }

    // ---- Persistence of per-engine settings ----
    // kotlinx.serialization (the data class is @Serializable) is used instead of reflection:
    // a missing field falls back to its default and new fields never break an old save file.
    private fun loadOptions(): Map<EngineId, EngineOptions> {
        val raw = prefs.getString("engine_options_json", null)
        val parsed = runCatching {
            if (raw.isNullOrBlank()) emptyMap() else {
                val root = appJson.parseToJsonElement(raw).jsonObject
                val out = LinkedHashMap<EngineId, EngineOptions>()
                for (eng in EngineId.entries) {
                    val o = root[eng.name]?.jsonObject ?: continue
                    out[eng] = runCatching { appJson.decodeFromJsonElement(EngineOptions.serializer(), o) }
                        .getOrElse { EngineOptions() }
                }
                out
            }
        }.getOrDefault(emptyMap())
        return EngineId.entries.associate { it to (parsed[it] ?: EngineOptions()) }
    }

    private fun persistOptions() {
        runCatching {
            val root = buildJsonObject {
                EngineId.entries.forEach { eng ->
                    val o = _options.value[eng] ?: return@forEach
                    put(eng.name, appJson.encodeToJsonElement(EngineOptions.serializer(), o))
                }
            }
            prefs.edit().putString("engine_options_json", root.toString()).commit()
        }
    }

    fun updateOptions(engine: EngineId, transform: (EngineOptions) -> EngineOptions) {
        _options.value = _options.value + (engine to transform(_options.value[engine] ?: EngineOptions()))
        persistOptions()
    }

    /** One exit-location pick that works for whichever protocol is selected (and every protocol). */
    fun setExitLocation(loc: String) {
        val norm = com.aether.controlcenter.network.AetherArgs.normalizeExitLoc(loc).removePrefix("!")
        EngineId.entries.forEach { eng ->
            updateOptions(eng) { o -> clearExit(o).copy(exitLoc = norm) }
        }
    }

    /** Per-engine exit pick (does not touch the other protocols). */
    fun setExitLocation(engine: EngineId, loc: String) {
        val norm = com.aether.controlcenter.network.AetherArgs.normalizeExitLoc(loc).removePrefix("!")
        updateOptions(engine) { o -> clearExit(o).copy(exitLoc = norm) }
    }

    private fun clearExit(o: EngineOptions): EngineOptions = o.copy(
        exitLoc = "", aetherExitLoc = "", region = "", torExitNodes = ""
    )

    /** Effective exit country of the selected engine (what the home card shows). */
    fun exitLocationOf(engine: EngineId): String {
        val o = _options.value[engine] ?: EngineOptions()
        return o.exitLoc.ifBlank { o.aetherExitLoc.removePrefix("!") }.ifBlank { o.region }.ifBlank { o.torExitNodes.removePrefix("{").removeSuffix("}") }
    }

    /** Hard stop everything: system VPN, TUN, native engines, manual app proxy, and restore timezone. */
    fun stopAllAndVpn() {
        vpnGen++
        proxyGen++
        cancelPendingVpn()
        runCatching { AetherVpnService.stopService(graphRef.publicContext) }
        runCatching { graphRef.multiEngine.emergencyStopAllSync() }
        runCatching { graphRef.timezoneSpoofer.onTunnelStopped() }
        _vpnBusy.value = false
        _proxyBusy.value = false
        _proxyActive.value = false
        _busyEngine.value = null
        viewModelScope.launch {
            runCatching { graphRef.xrayProcess.stop() }
            runCatching { graphRef.networkManager.setManualAppProxyHostPort(null) }
            show("VPN and proxy stopped")
            checkIp(true)
        }
    }

    /**
     * The single home power button. Toggles ONLY the System VPN:
     *  - if VPN is connected / connecting → stop the VPN immediately.
     *  - if VPN is off → start it with the selected engine + saved settings.
     */
    fun toggleMainPower() {
        val vpnOn = vpnState.value.connected || vpnState.value.connecting || _vpnBusy.value
        if (vpnOn) stopVpnNow() else connectVpn(_selectedEngine.value)
    }

    /** Stops ONLY the System VPN (immediate). */
    fun stopVpnNow() {
        vpnGen++
        _vpnBusy.value = false
        _vpnPending.value = null
        cancelPendingVpn()
        // Stopping the VPN tears down every managed engine, so a Proxy-Only session cannot survive it.
        _proxyActive.value = false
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

    /** Proxy-mode switch. Toggles ONLY Proxy-Only mode (local SOCKS5, no System VPN). */
    fun toggleProxyMode() {
        val proxyOn = _proxyActive.value || proxyBusy.value
        if (proxyOn) stopProxyNow() else connectProxy(_selectedEngine.value)
    }

    /** Stops ONLY Proxy-Only mode (immediate). */
    fun stopProxyNow() {
        proxyGen++
        _proxyBusy.value = false
        _proxyActive.value = false
        _busyEngine.value = null
        runCatching { graphRef.multiEngine.emergencyStopAllSync() }
        runCatching { graphRef.timezoneSpoofer.onTunnelStopped() }
        viewModelScope.launch {
            runCatching { graphRef.networkManager.setManualAppProxyHostPort(null) }
            show("Proxy stopped")
            checkIp(true)
        }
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

    /**
     * Selects the default transport (VPN / PROXY) without connecting or disconnecting anything.
     * Kept for compatibility with the mode chips; the home screen no longer needs it.
     */
    fun setConnectionMode(mode: String) {
        val m = if (mode.uppercase() == "PROXY") "PROXY" else "VPN"
        _connectionMode.value = m
        prefs.edit().putString("connection_mode", m).apply()
    }

    /** Proxy Only: start a local SOCKS5 engine. Does NOT touch the System VPN. */
    fun connectProxy(engine: EngineId) {
        if (_proxyBusy.value) return
        val gen = ++proxyGen
        viewModelScope.launch {
            _proxyBusy.value = true
            _busyEngine.value = engine.key
            val opts = graph.multiEngine.applyExitLoc(engine, _options.value[engine] ?: EngineOptions())
            try {
                val r = graph.multiEngine.start(engine, opts)
                if (gen != proxyGen) return@launch
                r.onSuccess { st ->
                    _proxyActive.value = true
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
        val opts = graph.multiEngine.applyExitLoc(engine, _options.value[engine] ?: EngineOptions())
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

    /** The in-flight System-VPN connect job; cancelled by stopVpnNow()/stopAllAndVpn() for an instant stop. */
    private var vpnConnectJob: Job? = null

    private fun startVpnNow(engine: EngineId, opts: EngineOptions) {
        val gen = ++vpnGen
        vpnConnectJob?.cancel()
        vpnConnectJob = viewModelScope.launch {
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
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (gen == vpnGen) { _vpnBusy.value = false; _busyEngine.value = null }
            }
        }
    }

    private fun cancelPendingVpn() {
        vpnConnectJob?.cancel()
        vpnConnectJob = null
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
        if (!anyReal) { _proxyBusy.value = false; _proxyActive.value = false }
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

    // ---- Base rule "Iran": bypass Iranian traffic direct (default ON) ----
    private val _iranBypass = MutableStateFlow(com.aether.controlcenter.network.VpnPrefs.iranBypassEnabled(graphRef.publicContext))
    val iranBypass: StateFlow<Boolean> = _iranBypass.asStateFlow()

    fun setIranBypass(enabled: Boolean) {
        com.aether.controlcenter.network.VpnPrefs.setIranBypass(graphRef.publicContext, enabled)
        com.aether.controlcenter.network.IranBypass.routingEnabled = enabled
        _iranBypass.value = enabled
        show(if (enabled) "Iran bypass ON — Iranian traffic goes direct, everything else via VPN" else "Iran bypass OFF — all traffic via VPN")
    }

    // ---- Battery optimization exemption (background LLM / queue / VPN keep-alive) ----
    private val _batteryExempt = MutableStateFlow(com.aether.controlcenter.work.BatteryOptimizationHelper.isExempt(graphRef.publicContext))
    val batteryExempt: StateFlow<Boolean> = _batteryExempt.asStateFlow()

    /** Re-checks the Doze exemption (call when returning to the screen). */
    fun refreshBatteryExempt(): Boolean {
        val v = com.aether.controlcenter.work.BatteryOptimizationHelper.isExempt(graphRef.publicContext)
        _batteryExempt.value = v
        return v
    }

    /**
     * Asks Android to allow unrestricted background usage:
     *  - REQUEST_IGNORE_BATTERY_OPTIMIZATIONS dialog if the firmware allows it,
     *  - otherwise the battery-optimization list / app details page.
     * Returns the intent to launch, or null when the app is already exempt.
     */
    fun batteryExemptionIntent(): android.content.Intent? {
        if (refreshBatteryExempt()) { show("Battery restriction already off — background LLM is allowed"); return null }
        com.aether.controlcenter.work.BatteryOptimizationHelper.markAsked(graphRef.publicContext)
        return com.aether.controlcenter.work.BatteryOptimizationHelper.directRequestIntent(graphRef.publicContext)
    }

    fun openBatteryOptimizationList(): android.content.Intent =
        com.aether.controlcenter.work.BatteryOptimizationHelper.batterySettingsIntent(graphRef.publicContext)

    /** Aether identity file status (auto-generated by the native core's --register, or manual). */
    fun aetherIdentityPath(): String {
        val dir = java.io.File(graphRef.publicContext.filesDir, "engine-work/${EngineId.AETHER.key}")
        return java.io.File(dir, "aether-masque.toml").absolutePath
    }

    fun aetherIdentityExists(): Boolean = java.io.File(aetherIdentityPath()).exists()

    /** Auto key management: runs the native core with --register to provision a fresh WARP identity. */
    fun registerAetherIdentity(auto: Boolean = true) {
        viewModelScope.launch {
            _busyEngine.value = "aether_register"
            try {
                val r = graph.multiEngine.registerAetherIdentity()
                r.onSuccess { show("Aether WARP identity registered ($it)") }
                    .onFailure { show("Aether key registration failed: ${it.message?.take(160)}") }
            } finally { _busyEngine.value = null }
        }
    }

    /** Manual key management: write a user-supplied identity (masque/wg toml content or access token/team). */
    fun saveAetherManualKey(identityContent: String) {
        val dir = java.io.File(graphRef.publicContext.filesDir, "engine-work/${EngineId.AETHER.key}").apply { mkdirs() }
        runCatching {
            java.io.File(dir, "aether-masque.toml").writeText(identityContent)
        }.onSuccess { show("Aether identity saved manually") }
            .onFailure { show("Could not save identity: ${it.message}") }
    }

    fun clearAetherIdentity() {
        val dir = java.io.File(graphRef.publicContext.filesDir, "engine-work/${EngineId.AETHER.key}")
        runCatching {
            java.io.File(dir, "aether-masque.toml").delete()
            java.io.File(dir, "aether-wg.toml").delete()
        }
        show("Aether identity cleared — next connect will auto-register a new key")
    }
}
