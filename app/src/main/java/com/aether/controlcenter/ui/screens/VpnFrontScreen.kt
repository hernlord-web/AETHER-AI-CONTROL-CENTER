package com.aether.controlcenter.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.network.*
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.theme.AetherPrimary
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.theme.LocalLiquidGlass
import com.aether.controlcenter.ui.vm.VpnFrontViewModel
import androidx.compose.ui.text.style.TextAlign

@Composable
fun VpnFrontScreen(vm: VpnFrontViewModel, onNavigate: (String) -> Unit = {}) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val ext = LocalExtendedColors.current
    val glass = LocalLiquidGlass.current
    val engineStates by vm.engineStates.collectAsState()
    val vpnState by vm.vpnState.collectAsState()
    val proxyState by vm.proxyState.collectAsState()
    val ipInfo by vm.ipInfo.collectAsState()
    val options by vm.options.collectAsState()
    val busyEngine by vm.busyEngine.collectAsState()
    val ipChecking by vm.ipChecking.collectAsState()
    val vpnPending by vm.vpnPending.collectAsState()

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Android returns RESULT_OK (-1) when user approves VPN dialog
        vm.onVpnPermissionResult(it.resultCode == android.app.Activity.RESULT_OK)
    }
    LaunchedEffect(vpnPending) {
        val p = vpnPending ?: return@LaunchedEffect
        val intent = android.net.VpnService.prepare(context)
        if (intent != null) vpnLauncher.launch(intent) else vm.onVpnPermissionResult(true)
    }

    // If the screen was left while a connect was still spinning (e.g. process went to background),
    // clear the transient busy flags so the buttons never stay stuck.
    LaunchedEffect(Unit) {
        vm.clearStaleBusyState()
    }

    LaunchedEffect(Unit) {
        if (vm.ipInfo.value.checkedAt == 0L && !com.aether.controlcenter.ui.theme.isRobolectricRuntime()) vm.checkIp(force = true)
    }
    val connectionMode by vm.connectionMode.collectAsState()
    val selectedEngine by vm.selectedEngine.collectAsState()
    val vpnBusy by vm.vpnBusy.collectAsState()
    val proxyBusy by vm.proxyBusy.collectAsState()
    val tzState by vm.tzState.collectAsState()
    val anyEngineRunning = engineStates.values.any { it.running || it.starting }
    val vpnActive = vpnState.connected || vpnState.connecting || vpnBusy
    val proxyActive = anyEngineRunning || proxyBusy

    // Keep globe auto-centered on country when a fresh IP result arrives
    var centerToken by remember { mutableStateOf(0) }
    LaunchedEffect(ipInfo.checkedAt) { if (ipInfo.checkedAt > 0L) centerToken++ }

    var selectedTab by remember { mutableStateOf(0) } // 0 Aether, 1 SHARD, 2 Psiphon, 3 Lantern
    var peerInput by remember(options[EngineId.AETHER]?.peer) { mutableStateOf(options[EngineId.AETHER]?.peer.orEmpty()) }
    var insideInput by remember(proxyState.insideInput) { mutableStateOf(proxyState.insideInput) }
    var showLogs by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Front-and-center simple VPN control: VPN circular button and Proxy button are fully independent.
        item {
            DashboardCard(
                title = null,
                modifier = Modifier.testTag("vpn_simple_power_card")
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("AETHER VPN", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(
                        when {
                            vpnState.connected && proxyActive -> "VPN + PROXY ON"
                            vpnState.connected -> "VPN CONNECTED"
                            vpnState.connecting || vpnBusy -> "STARTING VPN…"
                            proxyActive -> "PROXY ON"
                            else -> "DISCONNECTED"
                        },
                        when {
                            vpnState.connected -> ext.success
                            vpnState.connecting || vpnBusy -> MaterialTheme.colorScheme.secondary
                            proxyActive -> ext.warning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                // Circular VPN power button — toggles ONLY the System VPN; a single tap while connected stops it immediately.
                JellyPowerButton(
                    isOn = vpnActive,
                    busy = vpnState.connecting || vpnBusy,
                    onClick = { vm.toggleMainPower() }
                )
                Text(
                    when {
                        vpnState.connected -> "System VPN active • single tap the circle to disconnect immediately"
                        vpnState.connecting || vpnBusy -> "Starting System VPN — tap the circle to cancel"
                        vpnState.error != null -> "VPN error: ${vpnState.error}"
                        else -> "Tap the circle to start System VPN (TUN) • engine: ${selectedEngine.title}"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                // Dedicated Proxy-Only toggle — completely independent from the circular VPN button.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SecondaryButton(
                        action(BC.vpnFrontProxyButton.forItem(selectedEngine.key), loading = proxyBusy, enabled = !proxyBusy) { vm.toggleProxyMode() },
                        textOverride = when {
                            proxyBusy -> "Starting Proxy…"
                            anyEngineRunning -> "Stop Proxy Mode"
                            else -> "Start Proxy Mode (SOCKS5)"
                        }
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (anyEngineRunning) "Proxy Only ON • SOCKS5 127.0.0.1:${engineStates.values.firstOrNull { it.running }?.socksPort ?: selectedEngine.defaultSocksPort}"
                            else "Proxy Only OFF • local SOCKS5, no System VPN",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (anyEngineRunning) ext.success else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    "The circle (VPN) and the proxy button are independent: one never starts or stops the other.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                // Mode selector chips: chooses the default transport for the engine card below (does not connect).
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = connectionMode == "VPN",
                        onClick = { vm.setConnectionMode("VPN") },
                        label = { Text("System VPN", fontWeight = FontWeight.Bold) },
                        modifier = Modifier.weight(1f).testTag("mode_system_vpn")
                    )
                    FilterChip(
                        selected = connectionMode == "PROXY",
                        onClick = { vm.setConnectionMode("PROXY") },
                        label = { Text("Proxy Only") },
                        modifier = Modifier.weight(1f).testTag("mode_proxy_only")
                    )
                }
                Text("Engine:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EngineId.entries.forEach { eng ->
                        FilterChip(
                            selected = selectedEngine == eng,
                            onClick = { vm.setSelectedEngine(eng) },
                            label = { Text(eng.title) },
                            modifier = Modifier.testTag("simple_engine_${eng.name}")
                        )
                    }
                }
                // Fake IP timezone status line
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("IP timezone (fake location)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                tzState.spoofing -> "Timezone set to ${tzState.timezoneId} ${tzState.offsetLabel} ${if (tzState.appliedToSystem) "• system clock" else "• app/WebView"} (was ${tzState.deviceTimezone})"
                                else -> "Device timezone: ${tzState.deviceTimezone} • changes automatically to VPN exit IP timezone"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (tzState.spoofing) ext.success else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = vm.timezoneSpoofEnabled(),
                        onCheckedChange = { vm.setTimezoneSpoof(it) },
                        modifier = Modifier.testTag(BC.vpnFrontTimezoneToggle.id)
                    )
                }
            }
        }

        // Whalepunk globe + IP country card
        item {
            Box(
                modifier = Modifier.fillMaxWidth().height(370.dp)
                    .background(Color(0xFF0C1218).copy(alpha = if (glass.enabled) 0.82f else 1f), RoundedCornerShape(20.dp))
                    .border(1.dp, Color(0xFFC9A05B).copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            ) {
                WhalepunkGlobe(
                    latitude = ipInfo.latitude,
                    longitude = ipInfo.longitude,
                    markerLabel = ipInfo.countryCode,
                    accentColor = glass.accent,
                    centerToken = centerToken,
                    modifier = Modifier.fillMaxSize().padding(bottom = 26.dp)
                )
                // Top-left cartograph plate
                Column(Modifier.align(Alignment.TopStart).padding(14.dp)) {
                    Text("WHALE-OIL CARTOGRAPH", color = Color(0xFFC9A05B), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text("EXIT IP INTELLIGENCE", color = Color(0xFF8FA6AD), style = MaterialTheme.typography.labelSmall)
                }
                Row(Modifier.align(Alignment.TopEnd).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SecondaryButton(action(BC.vpnFrontCenterGlobe.copy(id = "btn_globe_center")) { centerToken++ }, textOverride = "Center")
                    PrimaryButton(action(BC.vpnFrontCheckIp, loading = ipChecking) { vm.checkIp(true) }, textOverride = if (ipChecking) "…" else "IP Check")
                }
                // Bottom IP readout strip
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Color(0xE6121A22))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        val flag = IpIntelEngine.flagEmoji(ipInfo.countryCode)
                        Text(
                            if (ipInfo.ip.isNotBlank()) "$flag ${ipInfo.countryName.ifBlank { ipInfo.countryCode }} (${ipInfo.countryCode})" else if (ipChecking) "Locating exit country…" else "Country not resolved — tap IP Check",
                            color = Color(0xFFF4E6C8), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            if (ipInfo.ip.isNotBlank()) "${ipInfo.ip}  •  ${ipInfo.city.ifBlank { "—" }}  •  ${ipInfo.isp.ifBlank { ipInfo.org }.take(28)}" else (ipInfo.error ?: "Route: ${if (vpnState.connected) "System VPN" else "Direct / App Proxy"}"),
                            color = Color(0xFF9BB2B8), style = MaterialTheme.typography.labelSmall, maxLines = 1
                        )
                    }
                    StatusBadge(
                        text = if (ipInfo.tunneled || vpnState.connected || proxyState.activeSocksPort > 0) "ROUTED" else "DIRECT",
                        color = if (ipInfo.tunneled || vpnState.connected || proxyState.activeSocksPort > 0) ext.success else ext.warning
                    )
                }
            }
        }

        // VPN Status strip
        item {
            DashboardCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("VPN FRONT CONSOLE", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text("SOCKS5: Aether :18311 • Psiphon :18312 • SHARD :18313 • Lantern :18314 • Tor :18315 • sing-box :18316 • AnyTLS :18317 • PNIFOX :18318 • Opera :18319", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusBadge(
                        if (vpnState.connected) "SYSTEM VPN ON" else if (engineStates.values.any { it.running }) "PROXY ACTIVE" else "OFF",
                        if (vpnState.connected) ext.success else if (engineStates.values.any { it.running }) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (vpnState.connected || engineStates.values.any { it.running || it.starting }) {
                    DangerButton(action(BC.vpnFrontStop.forItem("vpn_console_stop_all")) { vm.stopAllAndVpn() }, textOverride = "Disconnect & Stop All Engines")
                }
                if (vpnState.uploadBps > 0 || vpnState.downloadBps > 0) {
                    Text("TUN throughput ↑ ${vpnState.uploadBps / 1024} KB/s  ↓ ${vpnState.downloadBps / 1024} KB/s", style = MaterialTheme.typography.labelSmall, color = ext.success)
                }
            }
        }

        item {
            DashboardCard(title = "Dedicated Engine Hub — All Functions") {
                Text("Every feature runs in its own separate engine class. Test, run or open any engine in one place.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PrimaryButton(action(BC.dashOpenModels.copy(id = "btn_vpn_open_engines_hub")) { onNavigate("engines_hub") }, textOverride = "Open Engines Hub (All Engines)")
            }
        }

        // Engine selector tabs — Aether FIRST and default
        item {
            val tabs = listOf("Aether (Front)", "SHARD Pool", "Psiphon", "Lantern", "Tor", "sing-box", "AnyTLS", "PNIFOX Core", "Opera VPN")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tabs.forEachIndexed { i, t ->
                    FilterChip(
                        selected = selectedTab == i,
                        onClick = { selectedTab = i },
                        label = { Text(t, fontWeight = if (selectedTab == i) FontWeight.Bold else FontWeight.Normal) },
                        modifier = Modifier.testTag("vpn_front_tab_$i")
                    )
                }
            }
        }

        item {
            val tabEngines = listOf(EngineId.AETHER, EngineId.SHARD, EngineId.PSIPHON, EngineId.LANTERN, EngineId.TOR, EngineId.SINGBOX, EngineId.ANYTLS, EngineId.PNIFOX_CORE, EngineId.OPERA_VPN)
            val engine = tabEngines[selectedTab.coerceIn(0, tabEngines.lastIndex)]
            val st = engineStates[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)
            val opt = options[engine] ?: EngineOptions()
            val isBusy = busyEngine == engine.key || st.starting || vpnState.connecting

            DashboardCard(
                title = when (engine) {
                    EngineId.AETHER -> "Aether Core • WARP MASQUE / WireGuard / Gool / MIM"
                    EngineId.SHARD -> "SHARD Pool • Xray fm/cs/fp Node Pool"
                    EngineId.PSIPHON -> "Psiphon Tunnel Core • CDN / Direct / Region"
                    EngineId.LANTERN -> "Lantern Radiance • Go Circumvention Core"
                    EngineId.TOR -> "Tor Network • Obfs4 / Meek / Snowflake Bridges"
                    EngineId.SINGBOX -> "sing-box Multi-Protocol • Hysteria2 / TUIC / VLESS / Outline"
                    EngineId.ANYTLS -> "AnyTLS Protocol • sing-box Core"
                    EngineId.PNIFOX_CORE -> "PNIFOX Core • Native MASQUE / MiM / Foreign-IP"
                    EngineId.OPERA_VPN -> "Opera VPN • Surfeasy Exit (EU / AM / AS)"
                },
                headerTrailing = { StatusBadge(if (st.running) "CONNECTED" else if (st.starting || isBusy) "STARTING" else if (st.error != null) "ERROR" else "STOPPED", statusColor(if (st.running) "CONNECTED" else if (st.starting) "STARTING" else if (st.error != null) "ERROR" else "IDLE")) }
            ) {
                if (engine == EngineId.AETHER) {
                    Text("Transport", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    val transports = listOf("masque" to "MASQUE", "masque_h2" to "MASQUE H2", "wg" to "WireGuard", "gool" to "Gool", "gool_classic" to "Gool Classic", "mim" to "MIM")
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        transports.forEach { (k, label) ->
                            FilterChip(selected = opt.transport == k, onClick = { vm.updateOptions(engine) { o -> o.copy(transport = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.testTag("aether_transport_$k"))
                        }
                    }
                    Text("Upstream Chain (route Aether through another proxy)", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("" to "None", "socks5://127.0.0.1:18312" to "via Psiphon", "socks5://127.0.0.1:18313" to "via SHARD").forEach { (k, label) ->
                            FilterChip(selected = opt.chainUpstream == k, onClick = { vm.updateOptions(engine) { o -> o.copy(chainUpstream = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
                        }
                    }
                    OutlinedTextField(
                        value = peerInput,
                        onValueChange = { peerInput = it; vm.updateOptions(engine) { o -> o.copy(peer = it) } },
                        label = { Text("Custom endpoint peer IP:port (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("aether_peer_input")
                    )
                } else if (engine == EngineId.SHARD) {
                    ToggleSwitch("Refresh remote SHARD pool from MSN-GUARD", opt.refreshShardRemote, { v -> vm.updateOptions(engine) { o -> o.copy(refreshShardRemote = v) } })
                    var customLinks by remember { mutableStateOf(opt.customShardLinks) }
                    OutlinedTextField(
                        value = customLinks,
                        onValueChange = { customLinks = it; vm.updateOptions(engine) { o -> o.copy(customShardLinks = it) } },
                        label = { Text("Custom VLESS/Trojan/VMess/SS links (blank = pool)") },
                        minLines = 2, maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (engine == EngineId.PSIPHON) {
                    Text("Egress country region", style = MaterialTheme.typography.labelMedium)
                    val regions = listOf("" to "Auto", "US" to "US", "DE" to "DE", "NL" to "NL", "GB" to "UK", "FR" to "FR", "CA" to "CA", "JP" to "JP", "SG" to "SG")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        regions.forEach { (k, label) ->
                            FilterChip(selected = opt.region == k, onClick = { vm.updateOptions(engine) { o -> o.copy(region = k) } }, label = { Text(label) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("auto" to "Auto", "cdn" to "CDN", "direct" to "Direct").forEach { (k, label) ->
                            FilterChip(selected = opt.psiphonShape == k, onClick = { vm.updateOptions(engine) { o -> o.copy(psiphonShape = k) } }, label = { Text(label) })
                        }
                    }
                } else if (engine == EngineId.LANTERN) {
                    Text("Lantern radiance runs its own local SOCKS5 proxy on 127.0.0.1:18314 and finds circumvention peers automatically. It can also serve as an underlay for other engines.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (engine == EngineId.TOR) {
                    Text("Transport mode", style = MaterialTheme.typography.labelMedium)
                    val torModes = listOf("obfs4" to "Obfs4 Bridges", "direct" to "Direct Tor", "meek" to "Meek CDN", "snowflake" to "Snowflake", "custom" to "Custom Bridges")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        torModes.forEach { (k, label) ->
                            FilterChip(selected = opt.torMode == k, onClick = { vm.updateOptions(engine) { o -> o.copy(torMode = k) } }, label = { Text(label) })
                        }
                    }
                    if (opt.torMode == "custom") {
                        var bridgesInput by remember { mutableStateOf(opt.torCustomBridges) }
                        OutlinedTextField(
                            value = bridgesInput,
                            onValueChange = { bridgesInput = it; vm.updateOptions(engine) { o -> o.copy(torCustomBridges = it) } },
                            label = { Text("Custom obfs4 / snowflake / webtunnel bridge lines") },
                            minLines = 2, maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (engine == EngineId.SINGBOX) {
                    Text("Core mode", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("auto" to "Auto (link)", "outline" to "Outline Anti-DPI").forEach { (k, label) ->
                            FilterChip(selected = opt.singBoxProtocol == k, onClick = { vm.updateOptions(engine) { o -> o.copy(singBoxProtocol = k) } }, label = { Text(label) })
                        }
                    }
                    if (opt.singBoxProtocol == "outline") {
                        var oTransport by remember { mutableStateOf(opt.outlineTransport) }
                        OutlinedTextField(
                            value = oTransport,
                            onValueChange = { oTransport = it; vm.updateOptions(engine) { o -> o.copy(outlineTransport = it) } },
                            label = { Text("Outline transport spec (e.g. split:3|tlsfrag:5 or ss://…)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        var sbLinks by remember { mutableStateOf(opt.singBoxLinks) }
                        OutlinedTextField(
                            value = sbLinks,
                            onValueChange = { sbLinks = it; vm.updateOptions(engine) { o -> o.copy(singBoxLinks = it) } },
                            label = { Text("Paste hysteria2://, tuic://, anytls://, vless://, trojan://, vmess://, ss://, ssh://, wireguard:// or sing-box JSON (multiple lines = auto pool)") },
                            minLines = 3, maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (engine == EngineId.ANYTLS) {
                    var anyLinks by remember { mutableStateOf(opt.singBoxLinks) }
                    OutlinedTextField(
                        value = anyLinks,
                        onValueChange = { anyLinks = it; vm.updateOptions(engine) { o -> o.copy(singBoxLinks = it) } },
                        label = { Text("anytls://password@server:port?sni=… (or paste below host + password)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    var anyServer by remember { mutableStateOf(opt.peer) }
                    var anyPass by remember { mutableStateOf(opt.password) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = anyServer, onValueChange = { anyServer = it; vm.updateOptions(engine) { o -> o.copy(peer = it) } }, label = { Text("Host:port (optional)") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = anyPass, onValueChange = { anyPass = it; vm.updateOptions(engine) { o -> o.copy(password = it) } }, label = { Text("Password") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                } else if (engine == EngineId.PNIFOX_CORE) {
                    Text("Tunnel mode (pnifox-core Go engine)", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("native_masque" to "MASQUE H3/H2", "mim" to "MiM Double-Hop", "foreign_ip" to "Foreign IP (Psiphon)").forEach { (k, label) ->
                            FilterChip(selected = opt.pnifoxMode == k, onClick = { vm.updateOptions(engine) { o -> o.copy(pnifoxMode = k) } }, label = { Text(label) })
                        }
                    }
                    if (opt.pnifoxMode == "foreign_ip") {
                        val pRegions = listOf("" to "Auto", "US" to "US", "DE" to "DE", "NL" to "NL", "GB" to "UK", "FR" to "FR", "CA" to "CA", "SG" to "SG")
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pRegions.forEach { (k, label) ->
                                FilterChip(selected = opt.region == k, onClick = { vm.updateOptions(engine) { o -> o.copy(region = k) } }, label = { Text(label) })
                            }
                        }
                    }
                } else if (engine == EngineId.OPERA_VPN) {
                    Text("Opera VPN region (Surfeasy location)", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("EU" to "Europe (EU)", "AM" to "Americas", "AS" to "Asia", "SE" to "Sweden").forEach { (k, label) ->
                            FilterChip(selected = opt.region == k || (opt.region.isBlank() && k == "EU"), onClick = { vm.updateOptions(engine) { o -> o.copy(region = k) } }, label = { Text(label) })
                        }
                    }
                    Text("Opera exposes HTTP CONNECT locally and is auto-bridged to SOCKS5 on 127.0.0.1:18319 for System VPN and mixing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                // Mix / chain underlays: works with all protocols and all buttons below.
                Text("Mix Protocols (Chain Underlays)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("Select other engines to run UNDER ${engine.title}. ${engine.title} is the final exit (its IP is shown); each underlay carries the next hop's traffic. Leave all off for standalone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRowCompact {
                    EngineId.entries.filter { it != engine }.forEach { u ->
                        val selected = opt.chainUnderlays.contains(u.key)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                vm.updateOptions(engine) { o ->
                                    val next = if (selected) o.chainUnderlays - u.key else o.chainUnderlays + u.key
                                    o.copy(chainUnderlays = next)
                                }
                            },
                            label = { Text(u.title) },
                            modifier = Modifier.testTag("mix_underlay_${engine.name}_${u.name}")
                        )
                    }
                }
                if (opt.chainUnderlays.isNotEmpty()) {
                    val underTitles = opt.chainUnderlays.mapNotNull { EngineId.fromKey(it)?.title }
                    Text("Chain path: You → ${(underTitles + engine.title).joinToString(" → ")} → Internet (exit IP = ${engine.title})", style = MaterialTheme.typography.labelMedium, color = ext.success)
                }

                if (st.detail.isNotBlank() || st.error != null) {
                    Text(st.error ?: st.detail, style = MaterialTheme.typography.bodySmall, color = if (st.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (st.exitIp.isNotBlank()) {
                    Text("Engine exit: ${st.exitIp}  •  Country ${st.exitCountry.ifBlank { "?" }}", style = MaterialTheme.typography.labelMedium, color = ext.success)
                }

                FlowRowCompact {
                    PrimaryButton(action(BC.vpnFrontConnectVpn.forItem(engine.key), loading = isBusy) { vm.setConnectionMode("VPN"); vm.setSelectedEngine(engine); vm.connectVpn(engine) }, textOverride = "System VPN")
                    SecondaryButton(action(BC.vpnFrontConnectProxy.forItem(engine.key), enabled = !isBusy, loading = isBusy) { vm.setConnectionMode("PROXY"); vm.setSelectedEngine(engine); vm.connectProxy(engine) }, textOverride = "Proxy Only")
                    DangerButton(action(BC.vpnFrontStop.forItem(engine.key), enabled = true) { vm.stopEngine(engine) }, textOverride = "Stop All")
                    SecondaryButton(action(BC.vpnFrontBestEngine) { vm.pickBestEngine() }, textOverride = "Auto Best Engine")
                }
                if (busyEngine == "auto_best") {
                    Text("Probing engines for lowest latency + healthiest exit…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showLogs = !showLogs }, modifier = Modifier.testTag("btn_engine_logs_toggle")) { Text(if (showLogs) "Hide Core Logs" else "Show Core Logs (${st.logs.size})") }
                    TextButton(onClick = { clipboard.setText(AnnotatedString(st.logs.joinToString("\n"))); android.widget.Toast.makeText(context, "Engine logs copied", android.widget.Toast.LENGTH_SHORT).show() }, enabled = st.logs.isNotEmpty(), modifier = Modifier.testTag("btn_copy_engine_logs")) { Text("Copy Logs") }
                }
                if (showLogs && st.logs.isNotEmpty()) {
                    SelectionContainer {
                        Text(st.logs.takeLast(45).joinToString("\n"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth().background(Color(0xFF090D12)).padding(8.dp))
                    }
                }
            }
        }

        // Telegram-style Inside Proxy & App Total Proxy
        item {
            DashboardCard(title = "Inside Proxy & App Total Proxy (Telegram-style)") {
                Text("Paste a SOCKS5 link, host:port, tg://proxy or https://t.me/proxy link. 'Open in Telegram' sends it straight into Telegram's own proxy settings, just like Telegram inside proxy.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = insideInput,
                    onValueChange = { insideInput = it },
                    label = { Text("socks5://host:1080  or  tg://proxy?server=…&port=…&secret=…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("inside_proxy_input")
                )
                FlowRowCompact {
                    PrimaryButton(action(BC.proxyInsideSave, enabled = insideInput.isNotBlank(), loading = proxyState.checking) { vm.applyInsideProxy(insideInput) }, textOverride = "Apply to App")
                    SecondaryButton(action(BC.proxyOpenTelegram, enabled = insideInput.isNotBlank()) { vm.openTelegramProxy(insideInput) }, textOverride = "Open in Telegram")
                    SecondaryButton(action(BC.proxyInsideVerify, loading = proxyState.checking) { vm.verifyProxy() }, textOverride = "Verify Route")
                    SecondaryButton(action(BC.proxyInsideSave.copy(id = "btn_proxy_share_tg")) {
                        val url = vm.shareTelegramProxy(insideInput)
                        if (url != null) {
                            val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url) }
                            context.startActivity(Intent.createChooser(send, "Share Proxy Link"))
                        }
                    }, textOverride = "Share Link")
                }
                Text("App HTTP route source:", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProxySourceMode.entries.forEach { m ->
                        FilterChip(selected = proxyState.mode == m.name, onClick = { vm.setProxyMode(m) }, label = { Text(m.label, style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.testTag("proxy_mode_${m.name}"))
                    }
                }
                ToggleSwitch(
                    label = "App Total Proxy (All App + WebView)",
                    subtitle = "Routes bots, monitor, search AND in-app browser traffic through the selected proxy route",
                    checked = proxyState.appTotalProxy,
                    onCheckedChange = { vm.setTotalProxy(it) },
                    enabled = proxyState.appTotalProxy || proxyState.activeSocksPort > 0 || proxyState.insideLabel.isNotBlank()
                )
                Text(proxyState.statusText, style = MaterialTheme.typography.bodySmall, color = if (proxyState.verified == false) MaterialTheme.colorScheme.error else ext.success)
                if (proxyState.webviewProxyApplied) Text("WebView ProxyOverride: ACTIVE", style = MaterialTheme.typography.labelSmall, color = ext.success)
            }
        }

        // Quick links to related engines
        item {
            DashboardCard(title = "More Engines & Tools") {
                FlowRowCompact {
                    SecondaryButton(action(BC.dashOpenModels.copy(id = "btn_vpn_open_subs")) { onNavigate("subscriptions") }, textOverride = "V2Ray Subscriptions")
                    SecondaryButton(action(BC.huntStartSub.copy(id = "btn_vpn_open_hunter_nav")) { onNavigate("active_search") }, textOverride = "Active AI Discovery (LLM)")
                    SecondaryButton(action(BC.dashOpenModels.copy(id = "btn_vpn_open_apis_nav")) { onNavigate("api_providers") }, textOverride = "Free/Custom API Providers")
                }
            }
        }
    }
}
