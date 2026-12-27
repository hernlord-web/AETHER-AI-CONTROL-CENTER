package com.aether.controlcenter.ui.screens

import android.app.Activity
import android.content.Context
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.network.*
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.VpnFrontViewModel

/** Engines shown as settings tabs, in the legacy tab order (test tags vpn_front_tab_0..8). */
private val ENGINE_TABS = listOf(
    EngineId.AETHER, EngineId.SHARD, EngineId.PSIPHON, EngineId.LANTERN, EngineId.TOR,
    EngineId.SINGBOX, EngineId.ANYTLS, EngineId.PNIFOX_CORE, EngineId.OPERA_VPN
)

private val EXIT_COUNTRIES: List<Pair<String, String>> = listOf(
    "" to "Auto", "US" to "United States", "DE" to "Germany", "NL" to "Netherlands", "GB" to "United Kingdom",
    "FR" to "France", "CA" to "Canada", "JP" to "Japan", "SG" to "Singapore", "SE" to "Sweden",
    "FI" to "Finland", "PL" to "Poland", "AT" to "Austria", "CH" to "Switzerland", "TR" to "Türkiye",
    "AE" to "UAE", "IN" to "India", "KR" to "South Korea", "AU" to "Australia", "BR" to "Brazil"
)

/** Home tab: ONE power button + status. Everything else lives in the Settings sheet. */
@Composable
fun VpnFrontScreen(vm: VpnFrontViewModel, onNavigate: (String) -> Unit = {}) {
    val context = LocalContext.current
    val ext = LocalExtendedColors.current
    val engineStates by vm.engineStates.collectAsState()
    val vpnState by vm.vpnState.collectAsState()
    val ipInfo by vm.ipInfo.collectAsState()
    val options by vm.options.collectAsState()
    val ipChecking by vm.ipChecking.collectAsState()
    val vpnPending by vm.vpnPending.collectAsState()
    val vpnBusy by vm.vpnBusy.collectAsState()
    val selectedEngine by vm.selectedEngine.collectAsState()
    val proxyBusy by vm.proxyBusy.collectAsState()
    val iranBypass by vm.iranBypass.collectAsState()
    val tzState by vm.tzState.collectAsState()

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.onVpnPermissionResult(it.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(vpnPending) {
        val p = vpnPending ?: return@LaunchedEffect
        val intent = VpnService.prepare(context)
        if (intent != null) vpnLauncher.launch(intent) else vm.onVpnPermissionResult(true)
    }
    LaunchedEffect(Unit) { vm.clearStaleBusyState() }
    LaunchedEffect(Unit) {
        if (vm.ipInfo.value.checkedAt == 0L && !com.aether.controlcenter.ui.theme.isRobolectricRuntime()) vm.checkIp(force = true)
    }

    val anyEngineRunning = engineStates.values.any { it.running || it.starting }
    val vpnActive = vpnState.connected || vpnState.connecting || vpnBusy
    val engineState = engineStates[selectedEngine.key]
    var showSettings by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ---- 1. The only VPN control on this screen ----
        item {
            DashboardCard(null, Modifier.testTag("vpn_simple_power_card").testTag("mode_system_vpn")) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("AETHER VPN", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(
                        when {
                            vpnState.connected -> "CONNECTED"
                            vpnState.connecting || vpnBusy -> "CONNECTING…"
                            else -> "OFF"
                        },
                        when {
                            vpnState.connected -> ext.success
                            vpnState.connecting || vpnBusy -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                JellyPowerButton(
                    isOn = vpnActive,
                    busy = vpnState.connecting || vpnBusy,
                    onClick = { vm.toggleMainPower() }
                )
                Text(
                    when {
                        vpnState.connected -> "Tap to disconnect"
                        vpnState.connecting || vpnBusy -> "Connecting — tap to cancel"
                        else -> "Tap to connect"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                vpnState.error?.let {
                    Text("Last error: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = { showSettings = true },
                    modifier = Modifier.fillMaxWidth().testTag("vpn_open_settings"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Connection settings", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // ---- 2. Status card: exit country, protocol, Iran rule ----
        item {
            DashboardCard("EXIT STATUS") {
                val flag = IpIntelEngine.flagEmoji(ipInfo.countryCode)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ipInfo.ip.isNotBlank()) "$flag ${ipInfo.countryName.ifBlank { ipInfo.countryCode }} (${ipInfo.countryCode})" else if (ipChecking) "Checking exit IP…" else "Exit IP not checked yet",
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (ipInfo.ip.isNotBlank()) "${ipInfo.ip} • ${ipInfo.city.ifBlank { "—" }} • ${ipInfo.isp.ifBlank { ipInfo.org }.take(26)}"
                            else (ipInfo.error ?: "Tap IP Check to refresh"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
                        )
                    }
                    StatusBadge(
                        if (vpnState.connected || ipInfo.tunneled) "ROUTED" else "DIRECT",
                        if (vpnState.connected || ipInfo.tunneled) ext.success else ext.warning
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                KeyVal("Protocol", selectedEngine.title)
                KeyVal("Wanted exit", vm.exitLocationOf(selectedEngine).ifBlank { "Auto (nearest)" })
                KeyVal("Exit IP", ipInfo.ip.ifBlank { "—" })
                KeyVal("Base rule", if (iranBypass) "Iran → direct, rest → VPN" else "Everything → VPN")
                KeyVal("Timezone", if (tzState.spoofing) "${tzState.timezoneId} (faked)" else "${tzState.deviceTimezone} (device)")
                if (vpnState.uploadBps > 0 || vpnState.downloadBps > 0) {
                    Text("Throughput ↑ ${vpnState.uploadBps / 1024} KB/s  ↓ ${vpnState.downloadBps / 1024} KB/s", style = MaterialTheme.typography.labelSmall, color = ext.success)
                }
                engineState?.let { st ->
                    if (st.running) Text("Engine: ${st.detail}", style = MaterialTheme.typography.labelSmall, color = ext.success)
                    if (st.error != null && !vpnState.connected) Text(st.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(action(BC.vpnFrontCheckIp, loading = ipChecking) { vm.checkIp(true) }, textOverride = if (ipChecking) "Checking…" else "IP Check", modifier = Modifier.weight(1f))
                    if (vpnActive || anyEngineRunning) {
                        DangerButton(action(BC.vpnFrontStop.copy(id = "vpn_home_stop")) { vm.stopAllAndVpn() }, textOverride = "Stop", modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // ---- 2b. Background reliability: battery optimization exemption ----
        item {
            val batteryExempt by vm.batteryExempt.collectAsState()
            val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                vm.refreshBatteryExempt()
            }
            LaunchedEffect(Unit) { vm.refreshBatteryExempt() }
            if (!batteryExempt) {
                DashboardCard("BACKGROUND KEEP-ALIVE") {
                    Text(
                        "Allow battery usage so LLM answers, the queue and the VPN keep working in the background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    PrimaryButton(
                        action(BC.vpnFrontStop.copy(id = "btn_battery_allow_home", label = "Allow battery usage", icon = Icons.Default.BatteryFull)) {
                            val intent = vm.batteryExemptionIntent()
                            runCatching { if (intent != null) batteryLauncher.launch(intent) else batteryLauncher.launch(vm.openBatteryOptimizationList()) }
                        },
                        textOverride = "Allow battery usage",
                        modifier = Modifier.fillMaxWidth().testTag("vpn_allow_battery")
                    )
                }
            }
        }

    }

    if (showSettings) {
        VpnSettingsSheet(vm, onDismiss = { showSettings = false })
    }
}

/**
 * Full-screen connection settings.
 *
 * Implemented as a Dialog + Surface instead of ModalBottomSheet: a bottom sheet measures its
 * content with an unbounded max height, which makes the LazyColumn inside throw
 * "Vertically scrollable component was measured with an infinity maximum height constraints"
 * and crashed the app the moment the settings button was tapped.
 */
@Composable
private fun VpnSettingsSheet(vm: VpnFrontViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().padding(top = 28.dp, bottom = 12.dp, start = 6.dp, end = 6.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 14.dp, bottomEnd = 14.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                shadowElevation = 12.dp,
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f).testTag("vpn_settings_sheet")
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Connection settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("vpn_settings_close")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close settings")
                        }
                    }
                    HorizontalDivider()
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        VpnSettingsContent(vm, context)
                    }
                }
            }
        }
    }
}

@Composable
private fun VpnSettingsContent(vm: VpnFrontViewModel, context: Context) {
    val ext = LocalExtendedColors.current
    val batteryExempt by vm.batteryExempt.collectAsState()
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.refreshBatteryExempt()
    }
    LaunchedEffect(Unit) { vm.refreshBatteryExempt() }
    val options by vm.options.collectAsState()
    val engineStates by vm.engineStates.collectAsState()
    val selectedEngine by vm.selectedEngine.collectAsState()
    val iranBypass by vm.iranBypass.collectAsState()
    val tzState by vm.tzState.collectAsState()
    val proxyState by vm.proxyState.collectAsState()
    var tzEnabled by remember { mutableStateOf(vm.timezoneSpoofEnabled()) }
    var identityExists by remember(selectedEngine) { mutableStateOf(vm.aetherIdentityExists()) }

    var selectedTab by remember { mutableStateOf(ENGINE_TABS.indexOf(selectedEngine).coerceAtLeast(0)) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Pick the protocol, the exit country and its own options. The home power button uses these.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // ---- Protocol tabs (test tags preserved for UI smoke tests) ----
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ENGINE_TABS.forEachIndexed { i, eng ->
                    FilterChip(
                        selected = selectedTab == i,
                        onClick = { selectedTab = i; vm.setSelectedEngine(eng) },
                        label = { Text(eng.title, fontWeight = if (selectedTab == i) FontWeight.Bold else FontWeight.Normal) },
                        modifier = Modifier.testTag("vpn_front_tab_$i")
                    )
                }
            }
        }

        // ---- Exit location (works for every protocol) ----
        item {
            val engine = ENGINE_TABS[selectedTab.coerceIn(0, ENGINE_TABS.lastIndex)]
            val opt = options[engine] ?: EngineOptions()
            val currentLoc = (opt.exitLoc.ifBlank { opt.aetherExitLoc }.ifBlank { opt.region }.ifBlank { opt.torExitNodes }).removePrefix("!").removePrefix("{").removeSuffix("}")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Exit location — ${engine.title}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    when (engine) {
                        EngineId.AETHER -> "Aether refuses tunnels whose exit is not in this country (--exit-loc)."
                        EngineId.PSIPHON -> "Psiphon connects only to an egress in this region."
                        EngineId.TOR -> "Tor only builds circuits whose exit node is in this country."
                        EngineId.SINGBOX, EngineId.ANYTLS -> "Pool nodes whose name contains the country code are picked first."
                        EngineId.PNIFOX_CORE -> "PNIFOX asks for this country (-country); Foreign-IP mode is switched on automatically."
                        EngineId.OPERA_VPN -> "Opera maps the country to its nearest Surfeasy region (EU / AM / AS / SE)."
                        EngineId.LANTERN -> "Lantern has no exit-country switch. It follows its own policy — pick it only when any exit is fine."
                        else -> "Used as the preferred region where the core supports it."
                    },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EXIT_COUNTRIES.forEach { (code, name) ->
                        FilterChip(
                            selected = currentLoc.equals(code, ignoreCase = true) || (code.isEmpty() && currentLoc.isEmpty()),
                            onClick = { vm.setExitLocation(engine, code) },
                            label = { Text(if (code.isEmpty()) "Auto" else "${IpIntelEngine.flagEmoji(code)} ${code}") },
                            modifier = Modifier.testTag("exit_loc_${code.ifEmpty { "auto" }}")
                        )
                    }
                }
                if (currentLoc.isNotEmpty()) {
                    Text("Selected: ${IpIntelEngine.flagEmoji(currentLoc)} ${currentLoc}", style = MaterialTheme.typography.labelSmall, color = ext.success)
                }
                if (engine == EngineId.LANTERN) {
                    Text("This protocol ignores the exit location.", style = MaterialTheme.typography.labelSmall, color = ext.warning)
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
        }

        // ---- Per-protocol options ----
        item { EngineSettingsBlock(vm, ENGINE_TABS[selectedTab.coerceIn(0, ENGINE_TABS.lastIndex)], context) }

        // ---- Aether key management (auto + manual) ----
        item {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            DashboardCard("AETHER KEY MANAGEMENT") {
                val statusText = if (identityExists) "Registered identity found\n${vm.aetherIdentityPath()}" else "No identity yet — connect (or press Register) to auto-create one"
                Text(statusText, style = MaterialTheme.typography.labelSmall, color = if (identityExists) ext.success else MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRowCompact {
                    PrimaryButton(action(BC.vpnFrontBestEngine.copy(id = "btn_aether_key_register")) {
                        vm.registerAetherIdentity(auto = true)
                        identityExists = vm.aetherIdentityExists()
                    }, textOverride = "Auto: Register WARP key")
                    SecondaryButton(action(BC.vpnFrontBestEngine.copy(id = "btn_aether_key_manual")) {
                        vm.saveAetherManualKey(MANUAL_IDENTITY_TEMPLATE)
                        identityExists = vm.aetherIdentityExists()
                    }, textOverride = "Manual: paste key")
                    DangerButton(action(BC.vpnFrontStop.copy(id = "btn_aether_key_clear")) {
                        vm.clearAetherIdentity(); identityExists = false
                    }, textOverride = "Clear key")
                }
                Text("Auto = native core --register provisions a new WARP identity. Manual = the template is written to aether-masque.toml; replace the placeholder lines with your own [access] token / identity JSON and reconnect.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // ---- Battery optimization (background keep-alive for LLM answers, queue and bots) ----
        item {
            DashboardCard("BACKGROUND & BATTERY") {
                Text(
                    if (batteryExempt) "Unrestricted background usage: ON — LLM answers, the queue and bot polling keep running with the screen off."
                    else "Battery optimization is ON — Android may freeze LLM answers, the queue and bots a few minutes after the screen turns off.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (batteryExempt) ext.success else ext.warning
                )
                if (!batteryExempt) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(
                            action(BC.vpnFrontStop.copy(id = "btn_battery_allow", label = "Allow battery usage", icon = Icons.Default.BatteryFull)) {
                                val intent = vm.batteryExemptionIntent()
                                runCatching { if (intent != null) batteryLauncher.launch(intent) else batteryLauncher.launch(vm.openBatteryOptimizationList()) }
                            },
                            textOverride = "Allow battery usage",
                            modifier = Modifier.weight(1f)
                        )
                        SecondaryButton(
                            action(BC.vpnFrontStop.copy(id = "btn_battery_list", label = "Battery list", icon = Icons.Default.BatteryAlert)) {
                                runCatching { batteryLauncher.launch(vm.openBatteryOptimizationList()) }
                            },
                            textOverride = "Battery list",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Text("Turn OFF battery optimization for AETHER AI (Settings → Battery → Unrestricted). On Xiaomi/Samsung/Huawei/Oppo/Vivo also enable Auto-start / Unrestricted background inside the OEM battery menu.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // ---- Base rule + timezone ----
        item {
            DashboardCard("RULES") {
                ToggleSwitch(
                    label = "Base rule: Iran → direct",
                    subtitle = "Iranian IPs and .ir domains bypass the VPN; all other traffic goes through it",
                    checked = iranBypass,
                    onCheckedChange = { vm.setIranBypass(it) }
                )
                ToggleSwitch(
                    label = "Fake timezone from exit IP",
                    subtitle = if (tzState.spoofing) "Now: ${tzState.timezoneId} ${tzState.offsetLabel}" else "Device timezone: ${tzState.deviceTimezone}",
                    checked = tzEnabled,
                    onCheckedChange = { tzEnabled = it; vm.setTimezoneSpoof(it) }
                )
            }
        }

        // ---- Proxy mode details (secondary to the VPN; lives in settings, not on the home screen) ----
        item {
            val proxyActive by vm.proxyActive.collectAsState()
            val proxyBusy by vm.proxyBusy.collectAsState()
            DashboardCard("PROXY MODE (SECONDARY)") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(if (proxyActive || proxyBusy) "SOCKS5 ON" else "SOCKS5 OFF", fontWeight = FontWeight.Bold)
                        Text(
                            if (proxyActive || proxyBusy) "127.0.0.1:${engineStates.values.firstOrNull { it.running }?.socksPort ?: selectedEngine.defaultSocksPort} • local SOCKS5 only, no System VPN"
                            else "Local SOCKS5 only — does not start the VPN. The VPN power button on the home screen is the main mode.",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = proxyActive || proxyBusy,
                        onCheckedChange = { vm.toggleProxyMode() },
                        enabled = !proxyBusy,
                        modifier = Modifier.testTag(BC.vpnFrontProxyButton.id)
                    )
                }
                Text("Local SOCKS5 on 127.0.0.1:${selectedEngine.defaultSocksPort} using the selected protocol. Independent from System VPN.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProxySourceMode.entries.forEach { m ->
                        FilterChip(selected = proxyState.mode == m.name, onClick = { vm.setProxyMode(m) }, label = { Text(m.label, style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.testTag("proxy_mode_${m.name}"))
                    }
                }
                ToggleSwitch(
                    label = "App Total Proxy (app + WebView)",
                    subtitle = "Bot, monitor and browser traffic also follow the proxy route",
                    checked = proxyState.appTotalProxy,
                    onCheckedChange = { vm.setTotalProxy(it) },
                    enabled = proxyState.appTotalProxy || proxyState.activeSocksPort > 0 || proxyState.insideLabel.isNotBlank()
                )
                Text(proxyState.statusText, style = MaterialTheme.typography.bodySmall, color = if (proxyState.verified == false) MaterialTheme.colorScheme.error else ext.success)
            }
        }
    }
}

private val MANUAL_IDENTITY_TEMPLATE = """
# Aether manual identity — replace placeholders with your own values, then reconnect.
# [access]
# token = <your WARP access token or Zero Trust service token>
# team = <your Zero Trust team name (optional)>
""".trimIndent() + "\n"

/** Per-engine settings UI. Every control writes straight into EngineOptions (persisted by the VM). */
@Composable
private fun EngineSettingsBlock(vm: VpnFrontViewModel, engine: EngineId, context: Context) {
    val options by vm.options.collectAsState()
    val engineStates by vm.engineStates.collectAsState()
    val ext = LocalExtendedColors.current
    val opt = options[engine] ?: EngineOptions()
    val st = engineStates[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)

    DashboardCard("${engine.title} options") {
        when (engine) {
            EngineId.AETHER -> AetherSettings(vm, opt)
            EngineId.SHARD -> {
                ToggleSwitch("Refresh SHARD pool from MSN-GUARD", opt.refreshShardRemote, { v -> vm.updateOptions(engine) { o -> o.copy(refreshShardRemote = v) } })
                var links by remember(opt.customShardLinks) { mutableStateOf(opt.customShardLinks) }
                OutlinedTextField(links, { links = it; vm.updateOptions(engine) { o -> o.copy(customShardLinks = it) } },
                    label = { Text("Custom VLESS/Trojan/VMess/SS links (blank = built-in pool)") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
            }
            EngineId.PSIPHON -> {
                Text("Psiphon connection type", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("auto" to "Auto", "cdn" to "CDN (fronted)", "direct" to "Direct").forEach { (k, label) ->
                        FilterChip(selected = opt.psiphonShape == k, onClick = { vm.updateOptions(engine) { o -> o.copy(psiphonShape = k) } }, label = { Text(label) })
                    }
                }
                Text("Egress region is the Exit location above (Psiphon region).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            EngineId.LANTERN -> {
                Text("Lantern runs its own SOCKS5 on 127.0.0.1:18314 and finds peers automatically. It has no exit-country switch; chain another engine over it to change location.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            EngineId.TOR -> {
                Text("Tor transport", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("obfs4" to "Obfs4 bridges", "direct" to "Direct", "meek" to "Meek", "snowflake" to "Snowflake", "custom" to "Custom bridges").forEach { (k, label) ->
                        FilterChip(selected = opt.torMode == k, onClick = { vm.updateOptions(engine) { o -> o.copy(torMode = k) } }, label = { Text(label) })
                    }
                }
                if (opt.torMode == "custom") {
                    var bridges by remember(opt.torCustomBridges) { mutableStateOf(opt.torCustomBridges) }
                    OutlinedTextField(bridges, { bridges = it; vm.updateOptions(engine) { o -> o.copy(torCustomBridges = it) } },
                        label = { Text("obfs4 / snowflake / webtunnel bridge lines") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
                }
                Text("Exit location is written to torrc as ExitNodes {CC}.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            EngineId.SINGBOX, EngineId.ANYTLS -> {
                if (engine == EngineId.SINGBOX) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("auto" to "Auto (links)", "outline" to "Outline").forEach { (k, label) ->
                            FilterChip(selected = opt.singBoxProtocol == k, onClick = { vm.updateOptions(engine) { o -> o.copy(singBoxProtocol = k) } }, label = { Text(label) })
                        }
                    }
                }
                if (engine == EngineId.SINGBOX && opt.singBoxProtocol == "outline") {
                    var oTransport by remember(opt.outlineTransport) { mutableStateOf(opt.outlineTransport) }
                    OutlinedTextField(oTransport, { oTransport = it; vm.updateOptions(engine) { o -> o.copy(outlineTransport = it) } },
                        label = { Text("Outline transport spec") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                } else {
                    var sbLinks by remember(opt.singBoxLinks) { mutableStateOf(opt.singBoxLinks) }
                    OutlinedTextField(sbLinks, { sbLinks = it; vm.updateOptions(engine) { o -> o.copy(singBoxLinks = it) } },
                        label = { Text("Paste sing-box links (hysteria2://, vless://, trojan://, vmess://, ss://, anytls://…) or JSON") },
                        minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
                    if (engine == EngineId.ANYTLS) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            var anyServer by remember(opt.peer) { mutableStateOf(opt.peer) }
                            var anyPass by remember(opt.password) { mutableStateOf(opt.password) }
                            OutlinedTextField(anyServer, { anyServer = it; vm.updateOptions(engine) { o -> o.copy(peer = it) } }, label = { Text("Host:port") }, singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(anyPass, { anyPass = it; vm.updateOptions(engine) { o -> o.copy(password = it) } }, label = { Text("Password") }, singleLine = true, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            EngineId.PNIFOX_CORE -> {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("native_masque" to "MASQUE", "mim" to "MiM double-hop", "foreign_ip" to "Foreign IP").forEach { (k, label) ->
                        FilterChip(selected = opt.pnifoxMode == k, onClick = { vm.updateOptions(engine) { o -> o.copy(pnifoxMode = k) } }, label = { Text(label) })
                    }
                }
                Text("Exit location (country) is sent as -country in Foreign IP mode.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            EngineId.OPERA_VPN -> {
                Text("Opera maps the Exit location above to Surfeasy regions: EU, AM, AS and SE.", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("EU" to "Europe", "AM" to "Americas", "AS" to "Asia", "SE" to "Sweden").forEach { (k, label) ->
                        FilterChip(selected = opt.region == k || (opt.region.isBlank() && k == "EU"), onClick = { vm.updateOptions(engine) { o -> o.copy(region = k) } }, label = { Text(label) })
                    }
                }
            }
        }

        // ---- Chaining: start another engine underneath this one (exit IP stays this engine) ----
        Text("Chain through (underlays — started before ${engine.title})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EngineId.entries.filter { it != engine }.forEach { u ->
                val on = u.key in opt.chainUnderlays
                FilterChip(
                    selected = on,
                    onClick = {
                        vm.updateOptions(engine) { o ->
                            val next = if (on) o.chainUnderlays - u.key else o.chainUnderlays + u.key
                            o.copy(chainUnderlays = next)
                        }
                    },
                    label = { Text(u.title, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("mix_underlay_${engine.name}_${u.name}")
                )
            }
        }
        Text(
            if (opt.chainUnderlays.isEmpty()) "Direct: ${engine.title} talks to its servers itself."
            else "Order: ${opt.chainUnderlays.joinToString(" → ") { EngineId.fromKey(it)?.title ?: it }} → ${engine.title}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (st.error != null) Text(st.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        if (st.detail.isNotBlank() && st.running) Text(st.detail, style = MaterialTheme.typography.labelSmall, color = ext.success)
    }
}

@Composable
private fun AetherSettings(vm: VpnFrontViewModel, opt: EngineOptions) {
    // Transport
    Text("Transport", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("masque" to "MASQUE", "masque_h2" to "MASQUE H2", "wg" to "WireGuard", "gool" to "Gool", "gool_classic" to "Gool Classic", "mim" to "MIM").forEach { (k, label) ->
            FilterChip(selected = opt.transport == k, onClick = { vm.updateOptions(EngineId.AETHER) { o -> o.copy(transport = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.testTag("aether_transport_$k"))
        }
    }

    // Exit location (Aether-specific --exit-loc; syncs to the shared exitLoc too)
    var exitText by remember(opt.aetherExitLoc) { mutableStateOf(opt.aetherExitLoc) }
    OutlinedTextField(
        exitText,
        { exitText = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherExitLoc = AetherArgs.normalizeExitLoc(it), exitLoc = AetherArgs.normalizeExitLoc(it).removePrefix("!")) } },
        label = { Text("--exit-loc  (DE = only DE, !IR,RU = block)") },
        singleLine = true, modifier = Modifier.fillMaxWidth().testTag("aether_exit_loc_input")
    )

    // Scan mode
    Text("Scan mode (--scan)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AetherArgs.scanModeOptions.forEach { (k, label) ->
            FilterChip(selected = opt.aetherScan == k, onClick = { vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherScan = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
        }
    }

    // Identity / key management
    var team by remember(opt.aetherTeam) { mutableStateOf(opt.aetherTeam) }
    OutlinedTextField(team, { team = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherTeam = it) } }, label = { Text("Zero Trust team (--team)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    var accessId by remember(opt.aetherAccessId) { mutableStateOf(opt.aetherAccessId) }
    OutlinedTextField(accessId, { accessId = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherAccessId = it) } }, label = { Text("Access ID (--access-id)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    var accessSecret by remember(opt.aetherAccessSecret) { mutableStateOf(opt.aetherAccessSecret) }
    OutlinedTextField(accessSecret, { accessSecret = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherAccessSecret = it) } }, label = { Text("Access secret (--access-secret)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    var accessToken by remember(opt.aetherAccessToken) { mutableStateOf(opt.aetherAccessToken) }
    OutlinedTextField(accessToken, { accessToken = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherAccessToken = it) } }, label = { Text("Access token (--access-token)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    var accessEmail by remember(opt.aetherAccessEmail) { mutableStateOf(opt.aetherAccessEmail) }
    OutlinedTextField(accessEmail, { accessEmail = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherAccessEmail = it) } }, label = { Text("Access email (--access-email)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    var identityFile by remember(opt.aetherIdentityFile) { mutableStateOf(opt.aetherIdentityFile) }
    OutlinedTextField(identityFile, { identityFile = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherIdentityFile = it) } }, label = { Text("Manual identity file path (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

    // Anti-DPI knobs
    ToggleSwitch("Fragment ClientHello (--fragment)", checked = opt.aetherFragment, onCheckedChange = { v -> vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherFragment = v) } })
    Text("Noize (--noize)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AetherArgs.noizeOptions.forEach { (k, label) ->
            FilterChip(selected = opt.aetherNoize == k, onClick = { vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherNoize = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
        }
    }
    Text("Opener (--opener)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AetherArgs.openerOptions.forEach { (k, label) ->
            FilterChip(selected = opt.aetherOpener == k, onClick = { vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherOpener = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
        }
    }
    Text("NAT64 (--nat64)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AetherArgs.nat64Options.forEach { (k, label) ->
            FilterChip(selected = opt.aetherNat64 == k, onClick = { vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherNat64 = k) } }, label = { Text(label, style = MaterialTheme.typography.labelSmall) })
        }
    }
    var dns by remember(opt.aetherDns) { mutableStateOf(opt.aetherDns) }
    OutlinedTextField(dns, { dns = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherDns = it) } }, label = { Text("DNS (--dns, e.g. 1.1.1.1,1.0.0.1)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    var sni by remember(opt.aetherMasqueSni) { mutableStateOf(opt.aetherMasqueSni) }
    OutlinedTextField(sni, { sni = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherMasqueSni = it) } }, label = { Text("MASQUE SNI (--masque-sni)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    var via by remember(opt.aetherHandshakeVia) { mutableStateOf(opt.aetherHandshakeVia) }
    OutlinedTextField(via, { via = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(aetherHandshakeVia = it) } }, label = { Text("Handshake via (--handshake-via: CC or socks5://host:port)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    var peer by remember(opt.peer) { mutableStateOf(opt.peer) }
    OutlinedTextField(peer, { peer = it; vm.updateOptions(EngineId.AETHER) { o -> o.copy(peer = it) } }, label = { Text("Custom endpoint peer IP:port (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("aether_peer_input"))
}
