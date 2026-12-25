package com.aether.controlcenter.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.aether.controlcenter.data.db.ProxyServerEntity
import com.aether.controlcenter.data.db.SubscriptionEntity
import com.aether.controlcenter.network.ProviderConnectionState
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.NetworkViewModel
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@Composable
fun NetworkManagerScreen(vm: NetworkViewModel, onNavigate: (String) -> Unit) {
    val subscriptions by vm.subscriptions.collectAsState()
    val servers by vm.servers.collectAsState()
    val statuses by vm.statuses.collectAsState()
    val vpn by vm.vpnState.collectAsState()
    val events by vm.events.collectAsState(initial = emptyList())
    val settings by vm.settings.collectAsState()
    val busyKey by vm.busyKey.collectAsState()
    val context = LocalContext.current
    val ext = LocalExtendedColors.current

    var selectedProvider by remember { mutableStateOf("xray_app_proxy") }
    var search by remember { mutableStateOf("") }
    var visibleCount by remember { mutableStateOf(40) }

    var dns1 by remember(settings.dns1) { mutableStateOf(settings.dns1) }
    var dns2 by remember(settings.dns2) { mutableStateOf(settings.dns2) }
    var timeoutMs by remember(settings.connectTimeoutMs) { mutableStateOf(settings.connectTimeoutMs.toString()) }
    var socksPort by remember(settings.socksPort) { mutableStateOf(settings.socksPort.toString()) }
    var autoRec by remember(settings.autoReconnect) { mutableStateOf(settings.autoReconnect) }
    var tgProxy by remember { mutableStateOf("") }
    var masqueEp by remember(settings.masqueEndpoint) { mutableStateOf(settings.masqueEndpoint) }
    var mtlsUrl by remember(settings.mtlsEndpointUrl) { mutableStateOf(settings.mtlsEndpointUrl) }
    var mtlsCertUri by remember(settings.mtlsCertUri) { mutableStateOf(settings.mtlsCertUri) }
    var mtlsPass by remember { mutableStateOf("") }

    var editSrv by remember { mutableStateOf<ProxyServerEntity?>(null) }
    var eName by remember { mutableStateOf("") }
    var eAddr by remember { mutableStateOf("") }
    var ePort by remember { mutableStateOf("") }
    var eSni by remember { mutableStateOf("") }
    var ePath by remember { mutableStateOf("") }
    var eHost by remember { mutableStateOf("") }
    var eTls by remember { mutableStateOf(false) }

    var qrSrv by remember { mutableStateOf<Pair<ProxyServerEntity, Bitmap>?>(null) }
    var importOpen by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var scannerOpen by remember { mutableStateOf(false) }

    val vpnPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // System VPN consent dialog result; user can tap Connect again.
    }
    val mtlsCertLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            runCatching { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            mtlsCertUri = it.toString()
        }
    }

    if (scannerOpen) {
        QrScannerDialog(
            onDismiss = { scannerOpen = false },
            onScanned = { text -> scannerOpen = false; vm.importScannedQr(text) }
        )
    }

    qrSrv?.let { (srv, bmp) ->
        AlertDialog(
            onDismissRequest = { qrSrv = null },
            title = { Text("Share QR • ${srv.name}") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(bmp.asImageBitmap(), contentDescription = "Server share QR", modifier = Modifier.size(220.dp))
                    Text(vm.shareLinkText(srv), style = MaterialTheme.typography.labelSmall, maxLines = 3)
                }
            },
            confirmButton = { SecondaryButton(action(BC.dialogCancel) { qrSrv = null }, textOverride = "Close") }
        )
    }

    if (importOpen) {
        AlertDialog(
            onDismissRequest = { importOpen = false },
            title = { Text("Import Proxy Config Links") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Paste vmess://, vless://, trojan://, ss://, socks://, http:// links (or a base64 subscription body).", style = MaterialTheme.typography.bodySmall)
                    InputField(importText, { importText = it }, "Config links", singleLine = false, minLines = 4, maxLines = 7)
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.subImportText, enabled = importText.isNotBlank()) { vm.importConfigs(importText); importText = ""; importOpen = false })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { importOpen = false }) }
        )
    }

    editSrv?.let { s ->
        AlertDialog(
            onDismissRequest = { editSrv = null },
            title = { Text("Edit ${s.protocol.uppercase()} Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InputField(eName, { eName = it }, "Remarks / name")
                    InputField(eAddr, { eAddr = it }, "Server address")
                    InputField(ePort, { ePort = it.filter { c -> c.isDigit() } }, "Port")
                    InputField(eSni, { eSni = it }, "SNI")
                    InputField(ePath, { ePath = it }, "Transport path")
                    InputField(eHost, { eHost = it }, "Host header")
                    ToggleSwitch("TLS enabled", eTls, { eTls = it })
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.netSaveServerEdit, enabled = eAddr.isNotBlank() && (ePort.toIntOrNull() ?: 0) in 1..65535) {
                    vm.editServer(s, eName, eAddr, ePort.toInt(), eSni, eTls, ePath, eHost); editSrv = null
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { editSrv = null }) }
        )
    }

    val filtered = servers.filter { s ->
        search.isBlank() || s.name.contains(search, true) || s.address.contains(search, true) || s.protocol.contains(search, true)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Aether, SHARD, Lantern & Psiphon Engines", headerTrailing = { StatusBadge("4 BUNDLED CORES", LocalExtendedColors.current.success) }) {
                Text("Run the native Aether (WARP MASQUE/WireGuard), SHARD (fm/cs/fp pool), Lantern and Psiphon cores directly — as System VPN (TUN) or app-level proxy.", style = MaterialTheme.typography.bodySmall)
                PrimaryButton(action(BC.netOpenSubs.copy(id = "btn_open_aether_engines_from_net")) { onNavigate("aether_engine") }, textOverride = "Open Aether Engine & VPN Cores")
            }
        }
        item {
            DashboardCard(title = "Unified Network Providers", headerTrailing = { StatusBadge(if (vpn.connected) "VPN RUNNING" else "VPN STOPPED", statusColor(if (vpn.connected) "CONNECTED" else "IDLE")) }) {
                ChoiceChips(options = vm.providers.map { p -> p.id to if (p.bundledAvailable) p.displayName else "${p.displayName} (Unavailable)" }, selected = selectedProvider, onSelect = { selectedProvider = it })
                val st = statuses[selectedProvider]
                val prov = vm.providers.firstOrNull { it.id == selectedProvider }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(prov?.displayName ?: selectedProvider, style = MaterialTheme.typography.titleSmall)
                    StatusBadge(st?.state?.name ?: "DISCONNECTED", statusColor(st?.state?.name ?: "IDLE"))
                }
                Text("Mode: ${prov?.mode?.label} • Active core: ${st?.activeCore ?: "—"} • Server: ${st?.activeServer ?: "None"}", style = MaterialTheme.typography.bodySmall)
                st?.detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                st?.error?.let { ErrorState(it) }
                if (prov != null && !prov.bundledAvailable) {
                    Text("Provider SDK is not bundled. Connect returns an explicit unsupported-provider error instead of faking a tunnel.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                FlowRowCompact {
                    PrimaryButton(action(BC.netConnectProvider, enabled = busyKey == null, loading = busyKey?.startsWith("connect:") == true) {
                        if (VpnService.prepare(context) != null && (selectedProvider == "aether_vpn")) {
                            vpnPermLauncher.launch(VpnService.prepare(context))
                        } else vm.connectProvider(selectedProvider)
                    })
                    SecondaryButton(action(BC.netDisconnectProvider, loading = busyKey?.startsWith("disc:") == true) { vm.disconnectProvider(selectedProvider) })
                    SecondaryButton(action(BC.netTestProvider, loading = busyKey?.startsWith("test:") == true) { vm.testProvider(selectedProvider) })
                    SecondaryButton(action(BC.netGrantVpnPermission) { VpnService.prepare(context)?.let { vpnPermLauncher.launch(it) } })
                    SecondaryButton(action(BC.netOpenSubs) { onNavigate("subscriptions") })
                }
            }
        }

        item {
            DashboardCard(title = "Aether VPN Tunnel Metrics (hev-socks5-tunnel)") {
                Text("Connected: ${vpn.connected} • Connecting: ${vpn.connecting} • Server: ${vpn.serverName.ifBlank { "None" }}", style = MaterialTheme.typography.bodySmall)
                Text("Upload: ${vpn.uploadBytes / 1024} KB (${vpn.uploadBps / 1024} KB/s) • Download: ${vpn.downloadBytes / 1024} KB (${vpn.downloadBps / 1024} KB/s)", style = MaterialTheme.typography.bodySmall)
                vpn.error?.let { ErrorState(it) }
            }
        }

        item {
            DashboardCard(title = "Proxy Servers (${servers.size})") {
                FlowRowCompact {
                    SecondaryButton(action(BC.netImportConfigs) { importOpen = true })
                    SecondaryButton(action(BC.netScanQr) { scannerOpen = true })
                    SecondaryButton(action(BC.netExportServersJson, enabled = servers.isNotEmpty()) { vm.exportAllServersJson(servers) })
                    SecondaryButton(action(BC.netDisconnectServer) { vm.disconnectServers() })
                }
                SearchField(search, { search = it; visibleCount = 40 }, "Search name, host or protocol…")
            }
        }
        items(filtered.take(visibleCount), key = { it.id }) { s ->
            DashboardCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(s.name.ifBlank { s.address }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    StatusBadge(s.protocol.uppercase(), MaterialTheme.colorScheme.secondary)
                }
                Text("${s.address}:${s.port} • net=${s.network} • TLS=${s.tls}${if (s.sni.isNotBlank()) " • SNI=${s.sni}" else ""}", style = MaterialTheme.typography.bodySmall)
                Text("Latency: ${s.latencyMs?.let { "${it} ms" } ?: "Untested"}", style = MaterialTheme.typography.labelSmall)
                FlowRowCompact {
                    PrimaryButton(action(BC.netConnectServer.forItem(s.id), loading = busyKey == "srv-connect") {
                        val pid = if (selectedProvider == "aether_vpn") "aether_vpn" else "xray_app_proxy"
                        vm.connectServer(s, pid)
                    })
                    SecondaryButton(action(BC.netLatency.forItem(s.id)) { vm.testLatency(s.id) })
                    TextActionButton(action(BC.netFavorite.forItem(s.id)) { vm.toggleFavorite(s) }, textOverride = if (s.favorite) "★ Fav" else "☆ Fav")
                    TextActionButton(action(BC.netShowQr.forItem(s.id)) { runCatching { qrSrv = s to vm.generateQrForServer(s) } })
                    TextActionButton(action(BC.netExportServer.forItem(s.id)) { vm.exportServerJson(s) })
                    TextActionButton(action(BC.netEditServer.forItem(s.id)) {
                        editSrv = s; eName = s.name; eAddr = s.address; ePort = s.port.toString(); eSni = s.sni; ePath = s.path; eHost = s.host; eTls = s.tls
                    })
                    TextActionButton(action(BC.netDeleteServer.forItem(s.id)) { vm.deleteServer(s) })
                }
            }
        }
        if (filtered.size > visibleCount) {
            item { SecondaryButton(action(BC.netLoadMore) { visibleCount += 40 }, modifier = Modifier.fillMaxWidth(), textOverride = "Load More (${filtered.size - visibleCount} remaining)") }
        }

        item {
            SettingsCard("Network & DNS Settings") {
                InputField(dns1, { dns1 = it }, "Primary DNS (VPN)")
                InputField(dns2, { dns2 = it }, "Secondary DNS (VPN)")
                InputField(timeoutMs, { timeoutMs = it.filter { c -> c.isDigit() } }, "Connect timeout (ms)")
                InputField(socksPort, { socksPort = it.filter { c -> c.isDigit() } }, "Local Xray SOCKS5 port")
                ToggleSwitch("Auto reconnect", autoRec, { autoRec = it })
                PrimaryButton(action(BC.netSaveSettings, enabled = dns1.isNotBlank()) { vm.saveNetworkSettings(dns1, dns2, timeoutMs.toIntOrNull() ?: 15000, autoRec, socksPort.toIntOrNull() ?: 10808) })
            }
        }

        item {
            SettingsCard("Telegram Proxy (App-managed / tg:// deep link)") {
                Text("Supports socks5://host:port?username=&password= or MTProto tg://proxy?server=... links. SOCKS5 is verified against api.telegram.org before marking connected.", style = MaterialTheme.typography.bodySmall)
                InputField(tgProxy, { tgProxy = it }, "socks5://host:1080 or tg://proxy link")
                FlowRowCompact {
                    PrimaryButton(action(BC.netSaveTelegramProxy, enabled = tgProxy.isNotBlank()) { vm.saveTelegramProxy(tgProxy) })
                    SecondaryButton(action(BC.netOpenTgLink, enabled = tgProxy.isNotBlank()) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(tgProxy))) }
                    })
                }
            }
        }

        item {
            SettingsCard("MASQUE & Zero Trust (mTLS App-Layer)") {
                Text("MASQUE requires a local MASQUE client exposing a SOCKS5 endpoint; Aether validates the SOCKS5 + HTTPS path rather than emulating HTTP/3.", style = MaterialTheme.typography.bodySmall)
                InputField(masqueEp, { masqueEp = it }, "MASQUE local SOCKS5 host:port")
                PrimaryButton(action(BC.netSaveMasque, enabled = masqueEp.isNotBlank()) { vm.saveMasqueEndpoint(masqueEp) })
                HorizontalDivider()
                Text("Zero Trust mTLS verifies a client certificate handshake against your HTTPS endpoint. It is an app-layer authenticated channel, not a system VPN.", style = MaterialTheme.typography.bodySmall)
                InputField(mtlsUrl, { mtlsUrl = it }, "HTTPS endpoint URL for mTLS check")
                SecondaryButton(action(BC.netSaveSettings.forItem("certpick")) { mtlsCertLauncher.launch(arrayOf("*/*")) }, textOverride = if (mtlsCertUri.isBlank()) "Pick PKCS#12 Client Cert" else "Change Client Cert")
                if (mtlsCertUri.isNotBlank()) Text(mtlsCertUri, style = MaterialTheme.typography.labelSmall)
                InputField(mtlsPass, { mtlsPass = it }, "PKCS#12 password (stored encrypted)")
                PrimaryButton(action(BC.netSaveZeroTrust) { vm.saveZeroTrustConfig(mtlsUrl, mtlsCertUri, mtlsPass); mtlsPass = "" })
            }
        }

        item {
            DashboardCard(title = "Recent Connection Events (${events.size})") {
                events.take(25).forEach { e ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${e.providerId} • ${e.action}", style = MaterialTheme.typography.bodySmall)
                        StatusBadge(if (e.success) "OK" else "FAIL", statusColor(if (e.success) "OK" else "FAILED"))
                    }
                    Text(e.detail.take(140), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun QrScannerDialog(onDismiss: () -> Unit, onScanned: (String) -> Unit) {
    val context = LocalContext.current
    var hasCamPerm by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    val camPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> hasCamPerm = granted }
    LaunchedEffect(Unit) { if (!hasCamPerm) camPermLauncher.launch(Manifest.permission.CAMERA) }

    var manualQr by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Point camera at a share QR code") }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val detected = remember { arrayOf(false) }

    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan Proxy / Subscription QR") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasCamPerm) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        factory = { ctx ->
                            val pv = PreviewView(ctx)
                            val future = ProcessCameraProvider.getInstance(ctx)
                            future.addListener({
                                runCatching {
                                    val provider = future.get()
                                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                                    val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                                    analysis.setAnalyzer(executor) { image ->
                                        try {
                                            if (!detected[0] && image.format == ImageFormat.YUV_420_888) {
                                                val plane = image.planes[0]
                                                val buf = plane.buffer
                                                val bytes = ByteArray(buf.remaining())
                                                buf.get(bytes)
                                                val w = image.width; val h = image.height
                                                val src = PlanarYUVLuminanceSource(bytes, plane.rowStride, h, 0, 0, w, h, false)
                                                val res = runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src))).text }.getOrNull()
                                                if (!res.isNullOrBlank() && !detected[0]) {
                                                    detected[0] = true
                                                    pv.post { onScanned(res) }
                                                }
                                            }
                                        } catch (_: Exception) {
                                        } finally {
                                            image.close()
                                        }
                                    }
                                    provider.unbindAll()
                                    provider.bindToLifecycle(context as androidx.lifecycle.LifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            pv
                        }
                    )
                    Text(status, style = MaterialTheme.typography.labelSmall)
                } else {
                    Text("Camera permission denied. You can paste QR link text below instead.", style = MaterialTheme.typography.bodySmall)
                    SecondaryButton(action(BC.netGrantVpnPermission.forItem("reqcam")) { camPermLauncher.launch(Manifest.permission.CAMERA) }, textOverride = "Request Camera Permission")
                }
                InputField(manualQr, { manualQr = it }, "Or paste QR content manually")
            }
        },
        confirmButton = { PrimaryButton(action(BC.dialogConfirm.forItem("qrmanual"), enabled = manualQr.isNotBlank()) { onScanned(manualQr) }) },
        dismissButton = { SecondaryButton(action(BC.dialogCancel) { onDismiss() }) }
    )
}

@Composable
fun SubscriptionManagementScreen(vm: NetworkViewModel) {
    val subs by vm.subscriptions.collectAsState()
    val busyKey by vm.busyKey.collectAsState()

    var addOpen by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var auto by remember { mutableStateOf(true) }
    var hours by remember { mutableStateOf("24") }

    var editSub by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var editName by remember { mutableStateOf("") }
    var editHours by remember { mutableStateOf("24") }
    var editEnabled by remember { mutableStateOf(true) }
    var editAuto by remember { mutableStateOf(true) }
    var editNewUrl by remember { mutableStateOf("") }

    var importOpen by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }

    if (addOpen) {
        AlertDialog(
            onDismissRequest = { addOpen = false },
            title = { Text("Add V2Ray / Xray Subscription") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The subscription URL is encrypted with Android Keystore. It is fetched and verified before saving — failed initial fetches are rolled back and never shown as fake empty subscriptions.", style = MaterialTheme.typography.bodySmall)
                    InputField(name, { name = it }, "Subscription name")
                    InputField(url, { url = it }, "https:// subscription URL")
                    ToggleSwitch("Auto update", auto, { auto = it })
                    InputField(hours, { hours = it.filter { c -> c.isDigit() } }, "Update interval (hours, min 1)")
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.subSaveNew, enabled = name.isNotBlank() && url.startsWith("http"), loading = busyKey == "sub-add") {
                    vm.addSubscription(name, url, auto, (hours.toIntOrNull() ?: 24).coerceAtLeast(1)); addOpen = false; url = ""
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { addOpen = false }) }
        )
    }

    editSub?.let { s ->
        AlertDialog(
            onDismissRequest = { editSub = null },
            title = { Text("Edit Subscription") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputField(editName, { editName = it }, "Name")
                    InputField(editNewUrl, { editNewUrl = it }, "Replace URL (leave blank to keep)")
                    InputField(editHours, { editHours = it.filter { c -> c.isDigit() } }, "Interval (hours)")
                    ToggleSwitch("Enabled", editEnabled, { editEnabled = it })
                    ToggleSwitch("Auto update", editAuto, { editAuto = it })
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.subSaveEdit) { vm.editSubscription(s.id, editName, editEnabled, editAuto, editHours.toIntOrNull() ?: 24, editNewUrl.ifBlank { null }); editSub = null })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { editSub = null }) }
        )
    }

    if (importOpen) {
        AlertDialog(
            onDismissRequest = { importOpen = false },
            title = { Text("Import Config Links / Base64 Subscription") },
            text = { InputField(importText, { importText = it }, "Links or base64 body", singleLine = false, minLines = 5, maxLines = 8) },
            confirmButton = { PrimaryButton(action(BC.subImportText, enabled = importText.isNotBlank()) { vm.importConfigs(importText); importText = ""; importOpen = false }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { importOpen = false }) }
        )
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            FlowRowCompact {
                PrimaryButton(action(BC.subAdd) { name = ""; url = ""; addOpen = true })
                SecondaryButton(action(BC.netImportConfigs) { importOpen = true })
                SecondaryButton(action(BC.netScanQr.forItem("subqr")) {
                    // Paste via manual dialog is also supported; open add dialog pre-filled for scanning convenience
                    addOpen = true
                })
            }
        }
        if (subs.isEmpty()) item { EmptyState("No subscriptions saved", "Add a V2Ray/Xray subscription URL. Configs are parsed for VMess, VLESS, Trojan, Shadowsocks, SOCKS and HTTP.") }
        items(subs, key = { it.id }) { s ->
            DashboardCard(title = s.name, headerTrailing = { StatusBadge(s.status, statusColor(s.status)) }) {
                Text(vm.labelForSubscription(s), style = MaterialTheme.typography.bodySmall)
                Text("Servers: ${s.serverCount} • Enabled: ${s.enabled} • Auto: ${s.autoUpdate} every ${s.intervalHours}h", style = MaterialTheme.typography.bodySmall)
                Text("Last update: ${s.lastUpdateAt?.let { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(it)) } ?: "Never"}", style = MaterialTheme.typography.labelSmall)
                if (s.userInfo.isNotBlank()) Text("Plan traffic / expiry: ${s.userInfo}", style = MaterialTheme.typography.bodySmall)
                s.lastError?.let { ErrorState(it) }
                FlowRowCompact {
                    PrimaryButton(action(BC.subRefresh.forItem(s.id), loading = busyKey == "sub-ref:${s.id}", enabled = busyKey == null) { vm.refreshSubscription(s.id) })
                    SecondaryButton(action(BC.subToggle.forItem(s.id)) { vm.editSubscription(s.id, s.name, !s.enabled, s.autoUpdate, s.intervalHours, null) }, textOverride = if (s.enabled) "Disable" else "Enable")
                    SecondaryButton(action(BC.subEdit.forItem(s.id)) {
                        editSub = s; editName = s.name; editHours = s.intervalHours.toString(); editEnabled = s.enabled; editAuto = s.autoUpdate; editNewUrl = ""
                    })
                    DangerButton(action(BC.subDelete.forItem(s.id)) { vm.deleteSubscription(s) })
                }
            }
        }
    }
}
