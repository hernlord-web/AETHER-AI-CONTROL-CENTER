package com.aether.controlcenter.ui.screens

import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.network.EngineId
import com.aether.controlcenter.network.EngineOptions
import com.aether.controlcenter.network.EngineUiState
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.NavDest
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.AetherEngineViewModel

@Composable
fun AetherEngineScreen(vm: AetherEngineViewModel, onNavigate: (String) -> Unit) {
    val states by vm.engineStates.collectAsState()
    val vpn by vm.vpnState.collectAsState()
    val appProxyHp by vm.appProxyHostPort.collectAsState()
    val busyKey by vm.busyEngine.collectAsState()
    val pendingConsent by vm.vpnConsentPending.collectAsState()
    val context = LocalContext.current
    val ext = LocalExtendedColors.current

    var logEngine by remember { mutableStateOf(EngineId.AETHER.key) }
    var showLogsFor by remember { mutableStateOf<String?>(null) }

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.onVpnPermissionResult(VpnService.prepare(context) == null)
    }

    LaunchedEffect(pendingConsent) {
        val p = pendingConsent ?: return@LaunchedEffect
        val intent = VpnService.prepare(context)
        if (intent != null) {
            runCatching { vpnLauncher.launch(intent) }.onFailure { vm.onVpnPermissionResult(false) }
        } else {
            vm.onVpnPermissionResult(true)
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(
                title = "Multi-Engine VPN Cores",
                headerTrailing = {
                    StatusBadge(
                        if (vpn.connected) "SYSTEM VPN ON" else if (states.values.any { it.running }) "ENGINE RUNNING" else "IDLE",
                        if (vpn.connected || states.values.any { it.running }) ext.success else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            ) {
                Text(
                    "Real native cores bundled in this APK: Aether (Cluvex WARP MASQUE/WireGuard), SHARD (Xray node pool with fm/cs/fp finalmask & cipher params), Lantern (radiance core), and Psiphon (tunnel-core). All ports and upstream traffic are verified live via HTTPS before reporting connected.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (appProxyHp != null) {
                    KeyValue("App-level proxy route", appProxyHp!!)
                }
                FlowRowCompact {
                    SecondaryButton(action(BC.engStop) { vm.stopAll() }, textOverride = "Stop All Engines & VPN")
                    SecondaryButton(action(BC.netConnectProvider.copy(id = "btn_open_network_mgr")) { onNavigate(NavDest.Network.route) }, textOverride = "Xray / Subscriptions")
                }
            }
        }

        item {
            AetherCard(
                state = states[EngineId.AETHER.key] ?: EngineUiState(EngineId.AETHER.key, socksPort = EngineId.AETHER.defaultSocksPort),
                busy = busyKey == EngineId.AETHER.key,
                appRouted = appProxyHp == "127.0.0.1:${EngineId.AETHER.defaultSocksPort}",
                onConnectProxy = { opts, route -> vm.connectProxy(EngineId.AETHER, opts, route) },
                onConnectVpn = { opts -> vm.connectSystemVpn(EngineId.AETHER, opts) },
                onStop = { vm.stop(EngineId.AETHER) },
                onRouteApps = { on -> vm.toggleRouteApps(EngineId.AETHER, on) },
                onToggleLogs = { showLogsFor = if (showLogsFor == EngineId.AETHER.key) null else EngineId.AETHER.key },
                logsOpen = showLogsFor == EngineId.AETHER.key
            )
        }

        item {
            ShardCard(
                state = states[EngineId.SHARD.key] ?: EngineUiState(EngineId.SHARD.key, socksPort = EngineId.SHARD.defaultSocksPort),
                busy = busyKey == EngineId.SHARD.key,
                appRouted = appProxyHp == "127.0.0.1:${EngineId.SHARD.defaultSocksPort}",
                onConnectProxy = { opts, route -> vm.connectProxy(EngineId.SHARD, opts, route) },
                onConnectVpn = { opts -> vm.connectSystemVpn(EngineId.SHARD, opts) },
                onStop = { vm.stop(EngineId.SHARD) },
                onRouteApps = { on -> vm.toggleRouteApps(EngineId.SHARD, on) },
                onToggleLogs = { showLogsFor = if (showLogsFor == EngineId.SHARD.key) null else EngineId.SHARD.key },
                logsOpen = showLogsFor == EngineId.SHARD.key
            )
        }

        item {
            LanternCard(
                state = states[EngineId.LANTERN.key] ?: EngineUiState(EngineId.LANTERN.key, socksPort = EngineId.LANTERN.defaultSocksPort),
                busy = busyKey == EngineId.LANTERN.key,
                appRouted = appProxyHp == "127.0.0.1:${EngineId.LANTERN.defaultSocksPort}",
                onConnectProxy = { route -> vm.connectProxy(EngineId.LANTERN, EngineOptions(), route) },
                onConnectVpn = { vm.connectSystemVpn(EngineId.LANTERN, EngineOptions()) },
                onStop = { vm.stop(EngineId.LANTERN) },
                onRouteApps = { on -> vm.toggleRouteApps(EngineId.LANTERN, on) },
                onToggleLogs = { showLogsFor = if (showLogsFor == EngineId.LANTERN.key) null else EngineId.LANTERN.key },
                logsOpen = showLogsFor == EngineId.LANTERN.key
            )
        }

        item {
            PsiphonCard(
                state = states[EngineId.PSIPHON.key] ?: EngineUiState(EngineId.PSIPHON.key, socksPort = EngineId.PSIPHON.defaultSocksPort),
                busy = busyKey == EngineId.PSIPHON.key,
                appRouted = appProxyHp == "127.0.0.1:${EngineId.PSIPHON.defaultSocksPort}",
                onConnectProxy = { opts, route -> vm.connectProxy(EngineId.PSIPHON, opts, route) },
                onConnectVpn = { opts -> vm.connectSystemVpn(EngineId.PSIPHON, opts) },
                onStop = { vm.stop(EngineId.PSIPHON) },
                onRouteApps = { on -> vm.toggleRouteApps(EngineId.PSIPHON, on) },
                onToggleLogs = { showLogsFor = if (showLogsFor == EngineId.PSIPHON.key) null else EngineId.PSIPHON.key },
                logsOpen = showLogsFor == EngineId.PSIPHON.key
            )
        }
    }
}

private fun statusBadgeFor(st: EngineUiState): Pair<String, String> = when {
    st.starting -> "CONNECTING" to "CONNECTING"
    st.running -> "CONNECTED" to "CONNECTED"
    st.error != null -> "ERROR" to "ERROR"
    else -> "STOPPED" to "IDLE"
}

@Composable
private fun EngineCommonFooter(
    engine: EngineId, st: EngineUiState, appRouted: Boolean, busy: Boolean,
    onRouteApps: (Boolean) -> Unit, onToggleLogs: () -> Unit, logsOpen: Boolean
) {
    val routeOn = appRouted && st.running
    if (st.exitIp.isNotBlank() || st.exitCountry.isNotBlank()) {
        KeyValue("Exit IP / Country", "${st.exitIp.ifBlank { "?" }} / ${st.exitCountry.ifBlank { "?" }}")
    }
    st.error?.takeIf { !st.running }?.let { ErrorState(it) }
    if (st.detail.isNotBlank()) Text(st.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (st.running) ToggleSwitch("Route AETHER bots, AI & monitor via this engine", routeOn, onRouteApps, subtitle = "Local SOCKS5 127.0.0.1:${st.socksPort} (VPN mode also covers whole phone)")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Port 127.0.0.1:${st.socksPort}", style = MaterialTheme.typography.labelMedium)
        TextButton(onClick = onToggleLogs) { Text(if (logsOpen) "Hide Logs" else "Show Live Logs") }
    }
    if (logsOpen) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
            SelectionContainerScrollable(st.logs)
        }
    }
}

@Composable
private fun SelectionContainerScrollable(logs: List<String>) {
    val scroll = rememberScrollState()
    LaunchedEffect(logs.size) { scroll.scrollTo(scroll.maxValue) }
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(
            logs.takeLast(80).joinToString("\n").ifBlank { "No log lines yet" },
            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(scroll).padding(8.dp),
            style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun AetherCard(
    state: EngineUiState, busy: Boolean, appRouted: Boolean,
    onConnectProxy: (EngineOptions, Boolean) -> Unit, onConnectVpn: (EngineOptions) -> Unit, onStop: () -> Unit,
    onRouteApps: (Boolean) -> Unit, onToggleLogs: () -> Unit, logsOpen: Boolean
) {
    var transport by remember { mutableStateOf("masque") }
    var peer by remember { mutableStateOf("") }
    var upstream by remember { mutableStateOf("") }
    var routeApps by remember { mutableStateOf(true) }
    val opts = EngineOptions(transport = transport, peer = peer, chainUpstream = upstream)
    val (label, colorKey) = statusBadgeFor(state)

    DashboardCard(title = "Aether Engine (Cluvex WARP Core)", headerTrailing = { StatusBadge(label, statusColor(colorKey)) }) {
        ChoiceChips(
            options = listOf(
                "masque" to "MASQUE (QUIC/H3)", "masque_h2" to "MASQUE TCP/H2", "wg" to "WireGuard",
                "gool" to "Gool (WG-in-MASQUE)", "gool_classic" to "WARP-in-WARP", "mim" to "MASQUE-in-MASQUE"
            ),
            selected = transport, onSelect = { transport = it }
        )
        InputField(peer, { peer = it }, "Custom WARP endpoint peer host:port (optional)")
        InputField(upstream, { upstream = it }, "Chain upstream SOCKS5 (optional, e.g. 127.0.0.1:18312)")
        FlowRowCompact {
            TextButton(onClick = { upstream = "socks5://127.0.0.1:${EngineId.PSIPHON.defaultSocksPort}" }) { Text("Chain via Psiphon") }
            TextButton(onClick = { upstream = "socks5://127.0.0.1:${EngineId.SHARD.defaultSocksPort}" }) { Text("Chain via SHARD") }
        }
        ToggleSwitch("Route AETHER app traffic via this engine", routeApps, { routeApps = it })
        FlowRowCompact {
            PrimaryButton(action(BC.engConnectVpn.forItem("aether"), enabled = !busy, loading = busy && state.starting) { onConnectVpn(opts) }, textOverride = "Connect System VPN")
            SecondaryButton(action(BC.engConnectProxy.forItem("aether"), enabled = !busy) { onConnectProxy(opts, routeApps) }, textOverride = "Proxy Only")
            DangerButton(action(BC.engStop.forItem("aether")) { onStop() }, textOverride = "Stop")
        }
        EngineCommonFooter(EngineId.AETHER, state, appRouted, busy, onRouteApps, onToggleLogs, logsOpen)
    }
}

@Composable
private fun ShardCard(
    state: EngineUiState, busy: Boolean, appRouted: Boolean,
    onConnectProxy: (EngineOptions, Boolean) -> Unit, onConnectVpn: (EngineOptions) -> Unit, onStop: () -> Unit,
    onRouteApps: (Boolean) -> Unit, onToggleLogs: () -> Unit, logsOpen: Boolean
) {
    var customLinks by remember { mutableStateOf("") }
    var refreshRemote by remember { mutableStateOf(true) }
    var routeApps by remember { mutableStateOf(true) }
    val opts = EngineOptions(customShardLinks = customLinks, refreshShardRemote = refreshRemote)
    val (label, colorKey) = statusBadgeFor(state)

    DashboardCard(title = "SHARD Engine (Xray + fm / cs / fp Pool)", headerTrailing = { StatusBadge(label, statusColor(colorKey)) }) {
        Text("Uses MSN-GUARD SHARD node pool with finalmask (fm), cipherSuites (cs), fingerprint (fp) support via bundled Xray-core. Races node TCP reachability, balances fastest nodes via leastPing + observatory.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ToggleSwitch("Refresh live pool from GitHub (fallback to bundled 57+ seeds)", refreshRemote, { refreshRemote = it })
        InputField(customLinks, { customLinks = it }, "Optional custom vless:// / trojan:// links (one per line)", singleLine = false, minLines = 2, maxLines = 5)
        ToggleSwitch("Route AETHER app traffic via SHARD", routeApps, { routeApps = it })
        FlowRowCompact {
            PrimaryButton(action(BC.engConnectVpn.forItem("shard"), enabled = !busy, loading = busy && state.starting) { onConnectVpn(opts) }, textOverride = "Connect System VPN")
            SecondaryButton(action(BC.engConnectProxy.forItem("shard"), enabled = !busy) { onConnectProxy(opts, routeApps) }, textOverride = "Proxy Only")
            DangerButton(action(BC.engStop.forItem("shard")) { onStop() }, textOverride = "Stop")
        }
        EngineCommonFooter(EngineId.SHARD, state, appRouted, busy, onRouteApps, onToggleLogs, logsOpen)
    }
}

@Composable
private fun LanternCard(
    state: EngineUiState, busy: Boolean, appRouted: Boolean,
    onConnectProxy: (Boolean) -> Unit, onConnectVpn: () -> Unit, onStop: () -> Unit,
    onRouteApps: (Boolean) -> Unit, onToggleLogs: () -> Unit, logsOpen: Boolean
) {
    var routeApps by remember { mutableStateOf(true) }
    val (label, colorKey) = statusBadgeFor(state)
    DashboardCard(title = "Lantern Engine (radiance Go Core)", headerTrailing = { StatusBadge(label, statusColor(colorKey)) }) {
        Text("Runs Lantern's real radiance VPN core (fronting, QUIC, uTLS, domain fronting auto-selection) with local SOCKS5/HTTP listener. First connection bootstraps Lantern network parameters (~20-90s).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ToggleSwitch("Route AETHER app traffic via Lantern", routeApps, { routeApps = it })
        FlowRowCompact {
            PrimaryButton(action(BC.engConnectVpn.forItem("lantern"), enabled = !busy, loading = busy && state.starting) { onConnectVpn() }, textOverride = "Connect System VPN")
            SecondaryButton(action(BC.engConnectProxy.forItem("lantern"), enabled = !busy) { onConnectProxy(routeApps) }, textOverride = "Proxy Only")
            DangerButton(action(BC.engStop.forItem("lantern")) { onStop() }, textOverride = "Stop")
        }
        EngineCommonFooter(EngineId.LANTERN, state, appRouted, busy, onRouteApps, onToggleLogs, logsOpen)
    }
}

@Composable
private fun PsiphonCard(
    state: EngineUiState, busy: Boolean, appRouted: Boolean,
    onConnectProxy: (EngineOptions, Boolean) -> Unit, onConnectVpn: (EngineOptions) -> Unit, onStop: () -> Unit,
    onRouteApps: (Boolean) -> Unit, onToggleLogs: () -> Unit, logsOpen: Boolean
) {
    var region by remember { mutableStateOf("") }
    var shape by remember { mutableStateOf("auto") }
    var routeApps by remember { mutableStateOf(true) }
    val opts = EngineOptions(region = region, psiphonShape = shape)
    val (label, colorKey) = statusBadgeFor(state)
    val regionOptions = listOf("" to "Automatic (fastest available)") + listOf("US", "GB", "DE", "NL", "FR", "CA", "JP", "SG", "TR", "AU", "CH", "SE").map { it to "$it — $it" }

    DashboardCard(title = "Psiphon Engine (psiphon-tunnel-core)", headerTrailing = { StatusBadge(label, statusColor(colorKey)) }) {
        Text("Uses MSN-GUARD's exact Psiphon config, server list signature key, bundled initial server entries, and MEEK/QUIC/OSSH fronting protocols.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DropdownMenu("Egress Region", regionOptions.firstOrNull { it.first == region }?.second ?: "Automatic", regionOptions, { region = it })
        ChoiceChips(options = listOf("auto" to "Auto Protocols", "cdn" to "CDN Fronted Only", "direct" to "Direct Protocols"), selected = shape, onSelect = { shape = it })
        ToggleSwitch("Route AETHER app traffic via Psiphon", routeApps, { routeApps = it })
        FlowRowCompact {
            PrimaryButton(action(BC.engConnectVpn.forItem("psiphon"), enabled = !busy, loading = busy && state.starting) { onConnectVpn(opts) }, textOverride = "Connect System VPN")
            SecondaryButton(action(BC.engConnectProxy.forItem("psiphon"), enabled = !busy) { onConnectProxy(opts, routeApps) }, textOverride = "Proxy Only")
            DangerButton(action(BC.engStop.forItem("psiphon")) { onStop() }, textOverride = "Stop")
        }
        EngineCommonFooter(EngineId.PSIPHON, state, appRouted, busy, onRouteApps, onToggleLogs, logsOpen)
    }
}

@Composable
private fun KeyValue(k: String, v: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(k, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(v, style = MaterialTheme.typography.bodySmall)
    }
}
