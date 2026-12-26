package com.aether.controlcenter.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ai.EngineStatus
import com.aether.controlcenter.data.db.ModelEntity
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.NavDest
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.vm.DashboardViewModel
import com.aether.controlcenter.ui.vm.ModelLibraryViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(vm: DashboardViewModel, onNavigate: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val models by vm.models.collectAsState()
    val engine by vm.engine.collectAsState()
    val bots by vm.bots.collectAsState()
    val queueCounts by vm.queueCounts.collectAsState()
    val vpn by vm.vpnState.collectAsState()
    val netStatuses by vm.netStatuses.collectAsState()
    val sites by vm.monitorSites.collectAsState()
    val changes by vm.recentChanges.collectAsState()
    val autoRt by vm.automationRuntime.collectAsState()
    val busy by vm.busy.collectAsState()

    var activeDialog by remember { mutableStateOf<String?>(null) }
    var botName by remember { mutableStateOf("") }
    var botPlatform by remember { mutableStateOf("TELEGRAM") }
    var botToken by remember { mutableStateOf("") }
    var siteName by remember { mutableStateOf("") }
    var siteUrl by remember { mutableStateOf("") }
    var subName by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Quick Actions") {
                FlowRowCompact {
                    PrimaryButton(action(BC.dashLoadModel, enabled = busy == null && models.isNotEmpty(), loading = busy == "model") { vm.loadModel() })
                    SecondaryButton(action(BC.dashUnloadModel, enabled = busy == null && engine.isModelLoaded) { vm.unloadModel() })
                    SecondaryButton(action(BC.modelStartEngine, enabled = busy == null, loading = busy == "llama_init") { vm.startLlamaEngine() })
                    SecondaryButton(action(BC.modelOpenStorage) { StorageActions.openDeviceFolderPicker(ctx) }, textOverride = "Open Storage")
                    PrimaryButton(action(BC.dashStartAuto, enabled = busy == null && bots.isNotEmpty()) { vm.startAutomation() })
                    SecondaryButton(action(BC.dashPauseAuto, enabled = busy == null && (autoRt.runningLoops > 0 || bots.any { it.active })) { vm.pauseAutomation() })
                    SecondaryButton(action(BC.dashAddBot) { activeDialog = "bot" })
                    SecondaryButton(action(BC.dashAddWebsite) { activeDialog = "site" })
                    SecondaryButton(action(BC.dashAddSub) { activeDialog = "sub" })
                    SecondaryButton(action(BC.dashOpenQueue) { onNavigate(NavDest.Queue.route) })
                    SecondaryButton(action(BC.dashOpenModels) { onNavigate(NavDest.Models.route) })
                }
            }
        }

        item {
            DashboardCard(title = "AI ENGINE", headerTrailing = { StatusBadge(engine.status.name, statusColor(engine.status.name)) }) {
                KeyVal("Model", engine.modelName.ifBlank { "None" })
                KeyVal("Loaded status", if (engine.isModelLoaded) "Loaded in memory" else "Not loaded (lazy init)")
                KeyVal("Inference state", engine.status.name)
                KeyVal("Process RAM (VmRSS)", if (engine.ramBytes > 0) "${engine.ramBytes / 1048576} MB" else "Measured after model load")
                if (engine.tokensGenerated > 0 && engine.generationElapsedMs > 0) {
                    KeyVal("Last generation speed", String.format(Locale.US, "%.1f tok/s (%d tokens in %.1fs)", engine.tokensGenerated / (engine.generationElapsedMs / 1000f), engine.tokensGenerated, engine.generationElapsedMs / 1000f))
                }
                Text("Runtime: ${engine.systemInfo} • State: ${engine.status.name}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                engine.lastError?.let { ErrorState(it) }
                SecondaryButton(action(com.aether.controlcenter.ui.ButtonCatalog.modelStudioOpenContract) { onNavigate(NavDest.AiStudio.route) }, textOverride = "Open AI Studio")
            }
        }

        item {
            DashboardCard(title = "BOT STATUS", headerTrailing = { StatusBadge(if (autoRt.runningLoops > 0) "RUNNING" else "IDLE", statusColor(if (autoRt.runningLoops > 0) "RUNNING" else "IDLE")) }) {
                listOf("TELEGRAM", "DISCORD", "YOUTUBE").forEach { platform ->
                    val pb = bots.filter { it.platform == platform }
                    val active = pb.count { it.active }
                    KeyVal(platform, if (pb.isEmpty()) "No bots configured" else "$active active / ${pb.size} configured • ${pb.joinToString(", ") { it.status }}")
                }
                SecondaryButton(action(BC.botAdd) { activeDialog = "bot" })
            }
        }

        item {
            DashboardCard(title = "QUEUE (concurrency = 1)") {
                KeyVal("Pending tasks", "${queueCounts["PENDING"] ?: 0} (+ ${queueCounts["PAUSED"] ?: 0} paused)")
                KeyVal("Processing", "${queueCounts["PROCESSING"] ?: 0}")
                KeyVal("Completed", "${queueCounts["COMPLETED"] ?: 0}")
                KeyVal("Failed", "${queueCounts["FAILED"] ?: 0}")
                KeyVal("Awaiting approval", "${queueCounts["WAITING_APPROVAL"] ?: 0}")
                SecondaryButton(action(BC.dashOpenQueue) { onNavigate(NavDest.Queue.route) })
            }
        }

        item {
            val appProxy = netStatuses["xray_app_proxy"]
            val vpnOn = vpn.connected || appProxy?.state?.name == "CONNECTED"
            val net = com.aether.controlcenter.ui.theme.LocalExtendedColors.current
            // One VPN card, one button: everything about the VPN lives on the VPN screen.
            DashboardCard(title = "VPN", headerTrailing = { StatusBadge(if (vpnOn) "CONNECTED" else "OFF", if (vpnOn) net.success else MaterialTheme.colorScheme.onSurfaceVariant) }) {
                Text(
                    when {
                        vpn.connected -> "Connected • ${vpn.serverName.ifBlank { "System VPN" }}"
                        vpn.connecting -> "Connecting…"
                        else -> "Disconnected — tap to open the VPN screen and connect"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                SecondaryButton(action(BC.navAether) { onNavigate(NavDest.VpnFront.route) }, textOverride = "Open VPN")
            }
        }

        item {
            val activeSites = sites.count { it.active }
            val failedChecks = sites.count { it.lastStatus == "ERROR" || it.lastStatus == "PARTIAL_NOT_FOUND" }
            DashboardCard(title = "WEB MONITOR", headerTrailing = { StatusBadge("$activeSites active", LocalColorsPrimary()) }) {
                KeyVal("Active websites", "$activeSites of ${sites.size}")
                KeyVal("Recent changes", "${changes.size}")
                KeyVal("Failed checks", "$failedChecks")
                changes.take(3).forEach { Text("• ${it.summary}", style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                SecondaryButton(action(BC.monSelectArea) { onNavigate(NavDest.Monitor.route) }, textOverride = "Open Monitor")
            }
        }
    }

    if (activeDialog == "bot") {
        AlertDialog(onDismissRequest = { activeDialog = null }, title = { Text("Add Bot") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChips(listOf("TELEGRAM" to "Telegram", "DISCORD" to "Discord", "YOUTUBE" to "YouTube"), botPlatform, { botPlatform = it })
                InputField(botName, { botName = it }, "Bot name")
                InputField(botToken, { botToken = it }, if (botPlatform == "YOUTUBE") "OAuth access token (or connect via OAuth in Bot Manager)" else "Bot token (encrypted with Keystore)")
            }
        }, confirmButton = { PrimaryButton(action(BC.botSave, enabled = botToken.isNotBlank() || botPlatform != "YOUTUBE" && botToken.isNotBlank()) { vm.quickAddBot(botName, botPlatform, botToken); botToken = ""; activeDialog = null }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { activeDialog = null }) })
    }
    if (activeDialog == "site") {
        AlertDialog(onDismissRequest = { activeDialog = null }, title = { Text("Add Website to Monitor") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InputField(siteName, { siteName = it }, "Label (e.g. Product price)")
                InputField(siteUrl, { siteUrl = it }, "https://example.com/page")
            }
        }, confirmButton = { PrimaryButton(action(BC.monSaveSite, enabled = siteUrl.isNotBlank()) { vm.quickAddWebsite(siteName, siteUrl, 30); siteUrl = ""; activeDialog = null }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { activeDialog = null }) })
    }
    if (activeDialog == "sub") {
        AlertDialog(onDismissRequest = { activeDialog = null }, title = { Text("Add V2Ray Subscription") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InputField(subName, { subName = it }, "Subscription name")
                InputField(subUrl, { subUrl = it }, "https://subscription-url")
            }
        }, confirmButton = { PrimaryButton(action(BC.subSaveNew, enabled = subUrl.startsWith("http")) { vm.quickAddSubscription(subName, subUrl); subUrl = ""; activeDialog = null }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { activeDialog = null }) })
    }
}

@Composable
fun ModelLibraryScreen(vm: ModelLibraryViewModel, onOpenStudio: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val models by vm.models.collectAsState()
    val engine by vm.engine.collectAsState()
    val busy by vm.busy.collectAsState()
    val progress by vm.importProgress.collectAsState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importGguf(uri)
    }
    val multiPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) vm.importMultiple(uris)
    }
    var urlDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var pathDialog by remember { mutableStateOf(false) }
    var configModel by remember { mutableStateOf<ModelEntity?>(null) }
    var pathInput by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Local GGUF Model Library") {
                Text("Import .gguf files from device storage. Metadata and quantization are parsed from the GGUF header; models are copied into app-private storage and loaded lazily into a single llama.cpp runtime instance.", style = MaterialTheme.typography.bodySmall)
                FlowRowCompact {
                    PrimaryButton(action(BC.modelImport, loading = busy) { picker.launch(arrayOf("*/*")) })
                    SecondaryButton(action(BC.modelImport.copy(id = "btn_model_import_shards"), enabled = !busy) { multiPicker.launch(arrayOf("*/*")) }, textOverride = "Import All Shards (Qwen/Unsloth)")
                    SecondaryButton(action(BC.modelImport.copy(id = "btn_model_url_download"), enabled = !busy) { urlDialog = true }, textOverride = "Download from URL")
                    SecondaryButton(action(BC.modelImportPath, enabled = !busy) { pathDialog = true })
                    SecondaryButton(action(BC.modelStartEngine, enabled = !busy, loading = busy) { vm.startLlamaEngine() }, textOverride = "Start llama.cpp Engine")
                    SecondaryButton(action(BC.modelStopEngine, enabled = engine.isModelLoaded && !busy) { vm.unload() }, textOverride = "Stop llama.cpp Engine")
                    SecondaryButton(action(BC.modelOpenStorage) { StorageActions.openDeviceFolderPicker(context, "Download") }, textOverride = "Open Storage Folder")
                    SecondaryButton(action(BC.modelOpenStorage.copy(id = "btn_model_storage_settings")) { StorageActions.openSystemStorageSettings(context) }, textOverride = "System Storage Settings")
                    SecondaryButton(action(BC.modelAllFilesPerm) { StorageActions.openAllFilesAccessSettings(context) }, textOverride = "All Files Access (Path)")
                    SecondaryButton(action(BC.modelUseInStudio) { onOpenStudio() })
                }
                if (progress != null) {
                    ProgressIndicator(progress)
                    Text("Copying & validating: ${(progress!! * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
                Text("Runtime: ${engine.systemInfo} • State: ${engine.status.name}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                engine.lastError?.let { ErrorState(it) }
            }
        }
        item {
            DashboardCard(title = "Default & Recommended GGUF Models") {
                Text("Start with the tiny default model (SmolLM2 135M, ~100 MB) — loads in seconds on any Android phone and powers chat + JEV decisions. Need bigger Qwen or Unsloth models? Use presets or Download from URL / Import All Shards (supports multi-part GGUF and Q8 KV cache for long contexts).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                com.aether.controlcenter.ai.ModelCatalog.presets.forEach { preset ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(preset.title + if (preset.isDefault) "  (DEFAULT)" else "", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(preset.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        PrimaryButton(action(BC.modelImport.copy(id = "btn_dl_${preset.id}"), enabled = !busy, loading = busy) { vm.downloadPreset(preset) }, textOverride = if (preset.isDefault) "Install Tiny Default" else "Download")
                    }
                }
            }
        }
        if (models.isEmpty()) item { EmptyState("No GGUF models imported yet", "Tap 'Install Tiny Default' above for an instant 100 MB model, or Import GGUF for your own Qwen/Unsloth files.") }
        items(models, key = { it.id }) { m ->
            DashboardCard(title = m.displayName, headerTrailing = { StatusBadge(m.status, statusColor(m.status)) }) {
                KeyVal("Quantization", m.quantization)
                KeyVal("Architecture", m.architecture)
                KeyVal("Parameters / tensors", "${m.parameterLabel} • ${m.tensorCount} tensors")
                KeyVal("Size", String.format(Locale.US, "%.1f MB", m.sizeBytes / 1048576f))
                KeyVal("Context / threads", "${m.contextSize} tokens / ${m.threads} CPU threads")
                KeyVal("Sampling", "maxTokens=${m.maxTokens}, temp=${m.temperature}, topP=${m.topP}, topK=${m.topK}, repPen=${m.repeatPenalty}")
                if (m.lastError != null) ErrorState(m.lastError)
                FlowRowCompact {
                    PrimaryButton(action(BC.modelLoad.forItem(m.id), enabled = !busy && !engine.isBusy) { vm.load(m.id) }, textOverride = "Load")
                    SecondaryButton(action(BC.modelSaveConfig.forItem(m.id)) { configModel = m })
                    SecondaryButton(action(BC.modelUseInStudio) { onOpenStudio() }, textOverride = "Use in Studio")
                    DangerButton(action(BC.modelDelete.forItem(m.id), enabled = !busy) { vm.delete(m) })
                }
            }
        }
    }

    if (urlDialog) {
        AlertDialog(onDismissRequest = { urlDialog = false }, title = { Text("Download GGUF from Direct URL") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InputField(urlInput, { urlInput = it }, "https://huggingface.co/.../model-q4_k_m.gguf")
                Text("Large files stream directly to disk and are validated with the streaming GGUF header parser.", style = MaterialTheme.typography.labelSmall)
            }
        }, confirmButton = { PrimaryButton(action(BC.modelImport.copy(id = "btn_url_dl_confirm"), enabled = urlInput.startsWith("http")) { vm.downloadUrl(urlInput); urlDialog = false }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { urlDialog = false }) })
    }

    if (pathDialog) {
        AlertDialog(onDismissRequest = { pathDialog = false }, title = { Text("Import GGUF by File Path") }, text = {
            InputField(pathInput, { pathInput = it }, "/sdcard/Download/model.gguf")
        }, confirmButton = { PrimaryButton(action(BC.modelImportPath, enabled = pathInput.isNotBlank()) { vm.importPath(pathInput); pathDialog = false }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { pathDialog = false }) })
    }

    configModel?.let { m ->
        var ctx by remember(m.id) { mutableStateOf(m.contextSize.toString()) }
        var threads by remember(m.id) { mutableStateOf(m.threads.toString()) }
        var maxTok by remember(m.id) { mutableStateOf(m.maxTokens.toString()) }
        var temp by remember(m.id) { mutableStateOf(m.temperature.toString()) }
        var topP by remember(m.id) { mutableStateOf(m.topP.toString()) }
        var topK by remember(m.id) { mutableStateOf(m.topK.toString()) }
        var repPen by remember(m.id) { mutableStateOf(m.repeatPenalty.toString()) }
        AlertDialog(onDismissRequest = { configModel = null }, title = { Text("Context & Sampling: ${m.displayName}") }, text = {
            androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { InputField(ctx, { ctx = it.filter { c -> c.isDigit() } }, "Context window tokens (512–32768)") }
                item { InputField(threads, { threads = it.filter { c -> c.isDigit() } }, "CPU threads (1–16)") }
                item { InputField(maxTok, { maxTok = it.filter { c -> c.isDigit() } }, "Max output tokens (16–8192)") }
                item { InputField(temp, { temp = it }, "Temperature (0.0–2.0, e.g. 0.7)") }
                item { InputField(topP, { topP = it }, "Top-P nucleus sampling (0.05–1.0, e.g. 0.95)") }
                item { InputField(topK, { topK = it.filter { c -> c.isDigit() } }, "Top-K (1–200, e.g. 40)") }
                item { InputField(repPen, { repPen = it }, "Repeat penalty (1.0–2.0, e.g. 1.1)") }
                item { Text("Sampling settings apply natively via llama.cpp sampler chain. Low-RAM tip: context 2048–4096, threads 4–6.", style = MaterialTheme.typography.bodySmall) }
            }
        }, confirmButton = { PrimaryButton(action(BC.modelSaveConfig) {
            vm.saveConfig(
                m, ctx.toIntOrNull() ?: 4096, threads.toIntOrNull() ?: 4,
                maxTok.toIntOrNull() ?: 512, temp.toFloatOrNull() ?: 0.7f,
                topP.toFloatOrNull() ?: 0.95f, topK.toIntOrNull() ?: 40, repPen.toFloatOrNull() ?: 1.1f
            ); configModel = null
        }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { configModel = null }) })
    }
}

@Composable
fun KeyVal(key: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(key, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.36f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.64f))
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun FlowRowCompact(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = { content() })
}

@Composable
fun LocalColorsPrimary() = MaterialTheme.colorScheme.primary
