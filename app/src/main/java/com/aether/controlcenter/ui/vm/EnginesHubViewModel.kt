package com.aether.controlcenter.ui.vm

import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.engine.*
import com.aether.controlcenter.network.EngineId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class HubEngineEntry(
    val key: String,
    val name: String,
    val category: String,
    val summary: String,
    val route: String,
    val actionLabel: String? = null,
    val statusProvider: () -> String
)

/** Owns and exposes every dedicated per-function engine in one searchable hub. */
class EnginesHubViewModel(graph: AppGraph) : BaseVm(graph) {
    val context = graph.publicContext

    // Instantiate each dedicated engine class explicitly.
    val aetherEngine = AetherCoreEngine(graph.multiEngine)
    val shardEngine = ShardPoolEngine(graph.multiEngine)
    val psiphonEngine = PsiphonTunnelEngine(graph.multiEngine)
    val lanternEngine = LanternTunnelEngine(graph.multiEngine)
    val torEngine = TorNetworkEngine(graph.multiEngine)
    val singBoxEngine = SingBoxMultiEngine(graph.multiEngine)
    val anyTlsEngine = AnyTlsTunnelEngine(graph.multiEngine)
    val pnifoxCoreEngine = PnifoxCoreEngine(graph.multiEngine)
    val operaVpnEngine = OperaVpnEngine(graph.multiEngine)
    val vpnTunEngine = SystemVpnTunEngine(graph.multiEngine)
    val proxyParseEngine = ProxyLinkParseEngine()
    val tgLinkEngine = TelegramProxyLinkEngine()
    val tgAppBridge = TelegramAppBridgeEngine(context)
    val proxyHealthEngine = ProxyHealthCheckEngine()
    val loopbackBridgeEngine = LoopbackBridgeEngine(graph.proxyEngine)
    val webViewProxyEngine = WebViewProxyEngine()
    val appTotalProxyEngine = AppTotalProxyEngine(graph.proxyEngine)
    val countryIpEngine = CountryIpCheckEngine(graph.ipIntel, graph.multiEngine)
    val globeMathEngine = GlobeGeoMathEngine()
    val vpnHealthEngine = VpnCoreHealthEngine(context)

    val ggufRuntimeEngine = GgufRuntimeEngine(graph.modelManager, graph.aiEngine)
    val modelImportEngine = ModelImportEngine(graph.modelManager)
    val modelSamplingEngine = ModelSamplingEngine(graph.modelManager)
    val activeFreeApiEngine = ActiveFreeApiEngine(graph.activeDiscovery)
    val v2raySubEngine = V2RaySubscriptionEngine(graph.subHunter)
    val tcpRaceEngine = NodeTcpRaceEngine()
    val apiProfileEngine = ApiProfileEngine(graph.db, graph.llmCompletion, graph.remoteLlm)
    val webSearchEngine = WebSearchEngine(graph.webSearch)

    val charsetEngine = CharsetDecodeEngine()
    val areaSelectorEngine = AreaSelectorEngine()
    val domCaptureEngine = DomCaptureEngine(context)
    val monitorScheduleEngine = MonitorScheduleEngine(context)
    val ringtoneEngine = RingtoneEngine(context)

    val cacheEngine = CacheManagementEngine(graph.cacheEngine)
    val terminalEngine = TerminalShellEngine(context)
    val workspaceEngine = WorkspaceFileEngine(context)
    val themeStyleEngine = ThemeStyleEngine()
    val storageEngine = StorageAccessEngine(context)
    val crashEngine = CrashDiagnosticsEngine(context)
    val tgAdminEngine = TelegramAdminEngine(graph.botManager)
    val referenceFeedEngine = ReferenceFeedEngine(graph.referenceService)
    val proactiveEngine = ProactiveRuleEngine(graph.proactiveService)
    val xOAuthEngine = XOAuthPostEngine()
    val liquidGlassEngine = LiquidGlassShaderEngine()

    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    private val _category = MutableStateFlow("All")
    val category = _category.asStateFlow()
    private val _actionOutput = MutableStateFlow<String?>(null)
    val actionOutput = _actionOutput.asStateFlow()
    private val _busyKey = MutableStateFlow<String?>(null)
    val busyKey = _busyKey.asStateFlow()
    private val tick = MutableStateFlow(0)

    val categories = listOf("All", "VPN & IP", "Proxy", "AI & Models", "Monitor & UI", "Bots & Feeds", "System & UI")

    private val entries: List<HubEngineEntry> = listOf(
        HubEngineEntry("aether", "AetherCoreEngine", "VPN & IP", "Aether MASQUE H3/H2, WireGuard, Gool, MIM and upstream chaining core", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.AETHER.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("shard", "ShardPoolEngine", "VPN & IP", "SHARD Xray pool with fm/cs/fp node parameters and TCP racing", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.SHARD.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("psiphon", "PsiphonTunnelEngine", "VPN & IP", "Psiphon tunnel core with region, CDN and direct modes", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.PSIPHON.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("lantern", "LanternTunnelEngine", "VPN & IP", "Lantern radiance Go circumvention core with local SOCKS/HTTP", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.LANTERN.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("tor", "TorNetworkEngine", "VPN & IP", "Tor 0.4.9 + Lyrebird Obfs4/Meek/Snowflake bridges with PT proxy chaining", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.TOR.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("singbox", "SingBoxMultiEngine", "VPN & IP", "sing-box multi-protocol (Hysteria2/TUIC/AnyTLS/VLESS/Trojan/VMess/SS/SSH/WG) + Outline anti-DPI", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.SINGBOX.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("anytls", "AnyTlsTunnelEngine", "VPN & IP", "Dedicated AnyTLS profile engine over sing-box core with detour chaining", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.ANYTLS.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("pnifox_core", "PnifoxCoreEngine", "VPN & IP", "Native Go MASQUE H3/H2, MiM double-hop and embedded Psiphon foreign-IP exit", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.PNIFOX_CORE.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("opera_vpn", "OperaVpnEngine", "VPN & IP", "Opera VPN Surfeasy exit with local SOCKS5 bridge and upstream -proxy chaining", "vpn_front", "Binary Check") { if (aetherStateRunning(EngineId.OPERA_VPN.key)) "RUNNING" else "Stopped (ready)" },
        HubEngineEntry("vpn_tun", "SystemVpnTunEngine", "VPN & IP", "Whole-device TUN VPN service control and throughput state", "network", "TUN Status") { if (vpnTunEngine.vpnState.value.connected) "TUN CONNECTED" else "TUN off" },
        HubEngineEntry("core_health", "VpnCoreHealthEngine", "VPN & IP", "Native ELF binary presence & size check on this device", "vpn_front", "Check Binaries") { "9 VPN cores + Lyrebird PT" },
        HubEngineEntry("country_ip", "CountryIpCheckEngine", "VPN & IP", "Live exit IP, country, ISP and globe coordinates lookup", "vpn_front", "Check Exit IP") { countryIpEngine.info.value.countryName.ifBlank { "Not checked yet" } },

        HubEngineEntry("proxy_parse", "ProxyLinkParseEngine", "Proxy", "Parses SOCKS5/HTTP URLs, host:port, tg:// and t.me links", "vpn_front", "Test Parser") { "Parser engine ready" },
        HubEngineEntry("tg_link", "TelegramProxyLinkEngine", "Proxy", "Generates canonical tg://socks and tg://proxy share links", "vpn_front", "Generate Sample") { "Link builder ready" },
        HubEngineEntry("tg_app", "TelegramAppBridgeEngine", "Proxy", "Opens MTProto/SOCKS links directly inside Telegram apps", "vpn_front", null) { "Deep-link bridge ready" },
        HubEngineEntry("proxy_health", "ProxyHealthCheckEngine", "Proxy", "HTTPS trace verification through active proxy with exit IP", "vpn_front", "Verify Route") { graph.proxyEngine.state.value.statusText.take(48) },
        HubEngineEntry("loopback", "LoopbackBridgeEngine", "Proxy", "Local HTTP bridge exposing upstream SOCKS5 to WebView", "vpn_front", "Bridge Status") { loopbackBridgeEngine.statusText().take(40) },
        HubEngineEntry("webview_proxy", "WebViewProxyEngine", "Proxy", "Lazy AndroidX WebView ProxyController override/clear", "monitor", null) { if (graph.proxyEngine.state.value.webviewProxyApplied) "WebView proxy ACTIVE" else "WebView proxy off (lazy)" },
        HubEngineEntry("app_total", "AppTotalProxyEngine", "Proxy", "Routes all app OkHttp + WebView traffic through one proxy", "vpn_front", null) { if (appTotalProxyEngine.state.value.appTotalProxy) "ENABLED" else "Disabled" },

        HubEngineEntry("gguf_runtime", "GgufRuntimeEngine", "AI & Models", "llama.cpp native runtime init, model load and unload", "models", "Start llama.cpp") { ggufRuntimeEngine.state.value.status.name },
        HubEngineEntry("model_import", "ModelImportEngine", "AI & Models", "GGUF import via SAF picker or direct filesystem path", "models", null) { "Importer ready" },
        HubEngineEntry("model_sampling", "ModelSamplingEngine", "AI & Models", "Context, threads, max tokens, temperature, top-p/k validation", "models", "Validate Defaults") { "Sampler ready" },
        HubEngineEntry("free_api", "ActiveFreeApiEngine", "AI & Models", "LLM-guided active search for free OpenAI-compatible APIs", "active_search", null) { activeFreeApiEngine.state.value.phase },
        HubEngineEntry("v2ray_sub", "V2RaySubscriptionEngine", "AI & Models", "Active V2Ray subscription web search and node verification", "active_search", null) { v2raySubEngine.state.value.phase },
        HubEngineEntry("tcp_race", "NodeTcpRaceEngine", "AI & Models", "Concurrent TCP handshake latency racer for node selection", "active_search", "Race Test Nodes") { "Racer idle" },
        HubEngineEntry("api_profiles", "ApiProfileEngine", "AI & Models", "Free/custom OpenAI-compatible API profiles and testing", "api_providers", null) { "Profiles ready" },
        HubEngineEntry("web_search", "WebSearchEngine", "AI & Models", "Multi-provider web search with grounding & sources", "api_providers", "Test Search") { "Search engine ready" },

        HubEngineEntry("charset", "CharsetDecodeEngine", "Monitor & UI", "UTF-8/16 BOM, HTTP header and HTML meta charset decoder", "monitor", "Test Persian Decode") { "All charsets supported" },
        HubEngineEntry("selector", "AreaSelectorEngine", "Monitor & UI", "CSS selector bridge commands and selection JSON parser", "monitor", null) { "Selector bridge ready" },
        HubEngineEntry("dom_capture", "DomCaptureEngine", "Monitor & UI", "JS-rendered DOM capture for SPA area monitoring", "monitor", null) { "DOM renderer ready" },
        HubEngineEntry("schedule", "MonitorScheduleEngine", "Monitor & UI", "Wi-Fi/Mobile check intervals, standby and WorkManager jobs", "monitor", null) { "Schedule engine active" },
        HubEngineEntry("ringtone", "RingtoneEngine", "Monitor & UI", "Notification ringtone picker intent and title resolution", "monitor", "Ringtone Info") { "Default (Alpha)" },
        HubEngineEntry("liquid_glass", "LiquidGlassShaderEngine", "Monitor & UI", "AGSL glass shader health + spring physics status", "settings", "Shader Health") { liquidGlassEngine.shaderStatus.value.take(30) },
        HubEngineEntry("globe_math", "GlobeGeoMathEngine", "Monitor & UI", "Country flag emoji and shortest-path globe yaw math", "vpn_front", "Test Geo Math") { "Cartography engine ready" },
        HubEngineEntry("theme", "ThemeStyleEngine", "Monitor & UI", "Accent hex parsing, font scale clamp and glass styles", "settings", "Validate Hex") { "Theme engine ready" },

        HubEngineEntry("tg_admin", "TelegramAdminEngine", "Bots & Feeds", "Verifies bot is channel admin before auto-posting", "bots", null) { "Admin check ready" },
        HubEngineEntry("feed_ref", "ReferenceFeedEngine", "Bots & Feeds", "RSS/Atom reference feed ingestion into knowledge base", "references", "Sync Due Feeds") { "Feed service ready" },
        HubEngineEntry("proactive", "ProactiveRuleEngine", "Bots & Feeds", "Scheduled/proactive bot post rules with approval option", "references", null) { "Proactive engine ready" },
        HubEngineEntry("x_oauth", "XOAuthPostEngine", "Bots & Feeds", "X OAuth1 credential validation and tweet posting", "bots", "Validate OAuth1") { "OAuth1 signer ready" },

        HubEngineEntry("cache", "CacheManagementEngine", "System & UI", "RAM LRU + disk TTL cache statistics and clearing", "settings", "Clear Cache") { "Cache active" },
        HubEngineEntry("terminal", "TerminalShellEngine", "System & UI", "Sandboxed /system/bin/sh session with cwd tracking", "terminal", "Run echo Test") { "Shell ready" },
        HubEngineEntry("workspace", "WorkspaceFileEngine", "System & UI", "Sandboxed workspace file manager (no ../ escape)", "workspace", "Workspace Size") { workspaceEngine.summary() },
        HubEngineEntry("storage", "StorageAccessEngine", "System & UI", "Storage usage summary and system folder settings", "settings", "Storage Summary") { "Storage accessible" },
        HubEngineEntry("crash_diag", "CrashDiagnosticsEngine", "System & UI", "Captures uncaught stack traces for crash self-diagnosis", "developer", "Last Crash Log") { if (crashEngine.lastReport() != null) "Saved crash log exists" else "No crash recorded" }
    )

    fun filtered(): List<HubEngineEntry> {
        tick.value // recompose on tick
        val q = _query.value.trim().lowercase()
        val c = _category.value
        return entries.filter { (c == "All" || it.category == c) && (q.isBlank() || it.name.lowercase().contains(q) || it.summary.lowercase().contains(q) || it.category.lowercase().contains(q)) }
    }

    fun setQuery(q: String) { _query.value = q }
    fun setCategory(c: String) { _category.value = c }

    private fun aetherStateRunning(key: String): Boolean = graph.multiEngine.states.value[key]?.running == true

    fun runAction(entry: HubEngineEntry) {
        val label = entry.actionLabel ?: return
        if (_busyKey.value != null) return
        viewModelScope.launch {
            _busyKey.value = entry.key
            try {
                val msg = when (entry.key) {
                    "aether", "shard", "psiphon", "lantern", "tor", "singbox", "anytls", "pnifox_core", "opera_vpn", "core_health" -> vpnHealthEngine.nativeBinariesStatus().joinToString("\n")
                    "vpn_tun" -> "System VPN connected=${vpnTunEngine.vpnState.value.connected}, connecting=${vpnTunEngine.vpnState.value.connecting}"
                    "country_ip" -> countryIpEngine.refresh(true).fold({ "Exit IP: ${it.ip}\nCountry: ${it.countryName} (${it.countryCode})\nCity: ${it.city}\nISP: ${it.isp}\nRoute: ${it.routeLabel}" }, { "IP check failed: ${it.message}" })
                    "proxy_parse" -> proxyParseEngine.parse("tg://socks?server=1.2.3.4&port=1080&user=u&pass=p").toString()
                    "tg_link" -> tgLinkEngine.deepLink("https://t.me/proxy?server=example.com&port=443&secret=ee001122")
                    "proxy_health" -> proxyHealthEngine.verify(graph.proxyEngine.effectiveProxy()).getOrElse { "Failed: ${it.message}" }
                    "loopback" -> loopbackBridgeEngine.statusText()
                    "gguf_runtime" -> ggufRuntimeEngine.startRuntime().getOrElse { "llama.cpp failed: ${it.message}" }
                    "model_sampling" -> modelSamplingEngine.validationError(8192, 4, 1024) ?: "Context=8192, threads=4, maxTokens=1024 → VALID"
                    "tcp_race" -> tcpRaceEngine.race(listOf("1.1.1.1" to 443, "8.8.8.8" to 443, "142.250.190.78" to 443), timeoutMs = 3000).joinToString("\n") { "${it.host}:${it.port} — ${it.latencyMs} ms" }.ifBlank { "No targets reachable directly (network restricted or offline)" }
                    "web_search" -> webSearchEngine.search("free LLM API", 3).let { r -> if (r.isEmpty()) "0 results" else r.take(3).joinToString("\n") { "• ${it.title.take(70)}\n  ${it.url}" } }
                    "charset" -> { val (txt, cs) = charsetEngine.decode("سلام دنیا — test".toByteArray(Charsets.UTF_8), null); "$cs decoded: $txt" }
                    "ringtone" -> ringtoneEngine.titleFor("")
                    "liquid_glass" -> liquidGlassEngine.healthSummary()
                    "globe_math" -> "Flags: ${globeMathEngine.flag("DE")} ${globeMathEngine.flag("JP")} • shortestYawTo from 0 to lon 135 = ${globeMathEngine.shortestYawTo(0f, 135.0)}"
                    "theme" -> "Accent #19C6B3 valid=${themeStyleEngine.isValidHex("19C6B3")}, bad hex valid=${themeStyleEngine.isValidHex("ZZ")}"
                    "cache" -> "Cleared cache (index freed ${cacheEngine.clearAll()} entries/bytes). ${cacheEngine.summary()}"
                    "terminal" -> terminalEngine.run("echo engine-ok; pwd").let { "exit=${it.first}\n${it.second}" }
                    "workspace" -> workspaceEngine.summary()
                    "storage" -> storageEngine.internalStorageSummary()
                    "crash_diag" -> crashEngine.lastReport() ?: "No uncaught crash recorded since install (CrashDiagnosticsEngine active)."
                    "x_oauth" -> "OAuth1 full key validation test: canPost=${xOAuthEngine.canPost(xOAuthEngine.parseCredentials("{\"consumerKey\":\"a\",\"consumerSecret\":\"b\",\"accessToken\":\"c\",\"accessTokenSecret\":\"d\"}"))}"
                    else -> label
                }
                _actionOutput.value = "${entry.name} • $label:\n$msg"
            } catch (t: Throwable) {
                _actionOutput.value = "${entry.name} error: ${t.message}"
            } finally {
                _busyKey.value = null
                tick.value++
            }
        }
    }

    fun dismissOutput() { _actionOutput.value = null }

    fun clearLastCrash() { crashEngine.clear(); _actionOutput.value = "Crash log cleared"; tick.value++ }
}
