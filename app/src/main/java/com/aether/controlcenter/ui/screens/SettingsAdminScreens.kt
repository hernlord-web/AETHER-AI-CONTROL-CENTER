package com.aether.controlcenter.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ai.LlamaNativeBridge
import com.aether.controlcenter.data.db.PersonaEntity
import com.aether.controlcenter.knowledge.MemoryScope
import com.aether.controlcenter.network.HevJniBridge
import com.aether.controlcenter.security.Role
import com.aether.controlcenter.ui.ActionBus
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.ButtonCatalog
import com.aether.controlcenter.ui.NavDest
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.KnowledgeViewModel
import com.aether.controlcenter.ui.vm.SettingsAdminViewModel
import com.aether.controlcenter.ui.vm.graphViewModel
import com.aether.controlcenter.work.Scheduler
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(vm: SettingsAdminViewModel, onNavigate: (String) -> Unit) {
    val themeMode by vm.themeMode.collectAsState()
    val themeAccent by vm.themeAccent.collectAsState()
    val themeFontScale by vm.themeFontScale.collectAsState()
    val ns by vm.notifSettings.collectAsState()
    val role by vm.role.collectAsState()
    val hasPin by vm.hasPin.collectAsState()
    val context = LocalContext.current
    val ext = LocalExtendedColors.current

    var sound by remember(ns) { mutableStateOf(ns.sound) }
    var vibration by remember(ns) { mutableStateOf(ns.vibration) }
    var quiet by remember(ns) { mutableStateOf(ns.quietHoursEnabled) }
    var qStart by remember(ns) { mutableStateOf((ns.quietStartMinutes / 60).toString()) }
    var qEnd by remember(ns) { mutableStateOf((ns.quietEndMinutes / 60).toString()) }
    var catWeb by remember(ns) { mutableStateOf(ns.categoryWeb) }
    var catBots by remember(ns) { mutableStateOf(ns.categoryBots) }
    var catNet by remember(ns) { mutableStateOf(ns.categoryNetwork) }
    var catQueue by remember(ns) { mutableStateOf(ns.categoryQueue) }

    var newPin by remember { mutableStateOf("") }
    var unlockPin by remember { mutableStateOf("") }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SettingsCard("Theme Studio & Appearance") {
                Text("Active theme mode: $themeMode • Accent #$themeAccent", style = MaterialTheme.typography.bodySmall)
                FlowRowCompact {
                    PrimaryButton(action(BC.settingsThemeDark) { vm.setTheme("DARK") })
                    SecondaryButton(action(BC.settingsThemeLight) { vm.setTheme("LIGHT") })
                    SecondaryButton(action(ButtonCatalog.themeSystem) { vm.setTheme("SYSTEM") })
                }
                Spacer(Modifier.height(8.dp))
                Text("Accent Color Presets", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf("19C6B3" to "Teal", "5599FF" to "Blue", "A67BFF" to "Purple", "38C98B" to "Emerald", "F06292" to "Rose", "F2A65A" to "Amber").forEach { (hex, name) ->
                        Box(
                            modifier = Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(10.dp))
                                .background(androidx.compose.ui.graphics.Color(0xFF000000L or hex.toLong(16)))
                                .clickable { vm.setThemeAccent(hex) }
                                .testTag("theme_swatch_$hex"),
                            contentAlignment = Alignment.Center
                        ) { Text(name.take(3), color = Color.Black.copy(alpha = 0.75f), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold) }
                    }
                }
                var customHex by remember(themeAccent) { mutableStateOf(themeAccent) }
                InputField(customHex, { customHex = it }, "Custom accent hex (RRGGBB)")
                Spacer(Modifier.height(6.dp))
                PrimaryButton(action(BC.settingsThemeLight.copy(id = "btn_theme_apply_accent")) { vm.setThemeAccent(customHex) }, textOverride = "Apply Accent Color")
                Spacer(Modifier.height(8.dp))
                Text("Font scale: ${String.format(java.util.Locale.US, "%.2f", themeFontScale)}x", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = themeFontScale, onValueChange = { vm.setThemeFontScale(it) },
                    valueRange = 0.85f..1.3f, steps = 8,
                    modifier = Modifier.testTag("slider_theme_font_scale")
                )
                val liquidGlass by vm.liquidGlassEnabled.collectAsState()
                val glassStyle by vm.glassStyle.collectAsState()
                ToggleSwitch("Liquid Glass Material & Spring Physics", liquidGlass, { vm.setLiquidGlass(it) }, subtitle = "Refraction, spectral dispersion, specular rims and moerat press-stretch springs")
                if (liquidGlass) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                        listOf("JELLY" to "Jelly", "CYBER" to "Cyber", "CLEAR" to "Clear", "FROSTED" to "Frosted").forEach { (k, label) ->
                            FilterChip(selected = glassStyle == k, onClick = { vm.setGlassStyle(k) }, label = { Text(label) }, modifier = Modifier.testTag("glass_style_$k"))
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Theme Gallery (16 Presets • Jelly Glass)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                val themePalette by vm.themePalette.collectAsState()
                com.aether.controlcenter.ui.theme.ThemePalettes.presets.chunked(2).forEach { rowPair ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowPair.forEach { preset ->
                            val bg = Color(0xFF000000L or preset.bgHex)
                            val acc = Color(0xFF000000L or (preset.accentHex.toLongOrNull(16) ?: 0x19C6B3L))
                            Card(
                                modifier = Modifier.weight(1f).clickable { vm.applyThemePreset(preset.key) }.testTag("theme_preset_${preset.key}"),
                                colors = CardDefaults.cardColors(containerColor = bg),
                                border = if (themePalette == preset.key) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(Modifier.size(16.dp).background(acc, RoundedCornerShape(4.dp)))
                                        Box(Modifier.size(16.dp).background(Color(0xFF000000L or preset.surface2Hex), RoundedCornerShape(4.dp)))
                                        Box(Modifier.size(16.dp).background(Color(0xFF000000L or preset.secondaryHex), RoundedCornerShape(4.dp)))
                                    }
                                    Text(preset.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = Color(0xFFF1F3F5).let { if (preset.mode == "LIGHT") Color(0xFF14181E) else it }, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            SettingsCard("Notifications, Sound, Vibration & Quiet Hours") {
                ToggleSwitch("Sound", sound, { sound = it })
                ToggleSwitch("Vibration", vibration, { vibration = it })
                ToggleSwitch("Quiet hours (priority >= 2 critical alerts still deliver)", quiet, { quiet = it })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { InputField(qStart, { qStart = it.filter { c -> c.isDigit() } }, "Start hour (0-23)") }
                    Box(Modifier.weight(1f)) { InputField(qEnd, { qEnd = it.filter { c -> c.isDigit() } }, "End hour (0-23)") }
                }
                ToggleSwitch("Web Monitor changes", catWeb, { catWeb = it })
                ToggleSwitch("Bot messages", catBots, { catBots = it })
                ToggleSwitch("Network / VPN events", catNet, { catNet = it })
                ToggleSwitch("Queue & task failures", catQueue, { catQueue = it })
                FlowRowCompact {
                    PrimaryButton(action(BC.settingsSaveNotif) {
                        vm.saveNotificationSettings(
                            ns.copy(
                                sound = sound, vibration = vibration, quietHoursEnabled = quiet,
                                quietStartMinutes = ((qStart.toIntOrNull() ?: 23).coerceIn(0, 23)) * 60,
                                quietEndMinutes = ((qEnd.toIntOrNull() ?: 7).coerceIn(0, 23)) * 60,
                                categoryWeb = catWeb, categoryBots = catBots, categoryNetwork = catNet, categoryQueue = catQueue
                            )
                        )
                    })
                    SecondaryButton(action(BC.settingsRequestNotifPerm) {
                        if (Build.VERSION.SDK_INT >= 33) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    })
                    SecondaryButton(action(BC.settingsTestNotif) { vm.sendTestNotification() })
                }
            }
        }

        item {
            DashboardCard("Zero Trust Session & PIN", headerTrailing = { StatusBadge(role.name, if (role == Role.ADMIN) ext.success else ext.warning) }) {
                Text(if (hasPin) "Admin PIN is configured (PBKDF2-SHA256 120k iterations). Session auto-expires after 15 minutes." else "No Admin PIN set yet. Initial role is ADMIN until a PIN is set; after that, fresh sessions start as OPERATOR.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = newPin, onValueChange = { newPin = it }, label = { Text("New PIN (min 6 chars)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                PrimaryButton(action(BC.settingsSetPin, enabled = newPin.length >= 6) { vm.setPin(newPin); newPin = "" })
                OutlinedTextField(value = unlockPin, onValueChange = { unlockPin = it }, label = { Text("Unlock PIN") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRowCompact {
                    SecondaryButton(action(BC.settingsUnlockAdmin, enabled = unlockPin.isNotBlank()) { vm.unlock(unlockPin); unlockPin = "" })
                    SecondaryButton(action(BC.settingsLock, enabled = role != Role.VIEWER) { vm.lock() })
                }
            }
        }

        item {
            SettingsCard("Background Scheduling, Storage & Audit Export") {
                FlowRowCompact {
                    SecondaryButton(action(BC.modelOpenStorage.copy(id = "btn_settings_open_storage_files")) { StorageActions.openDeviceFolderPicker(context) }, textOverride = "Open Storage Folder")
                    SecondaryButton(action(BC.modelOpenStorage.copy(id = "btn_settings_open_storage_sys")) { StorageActions.openSystemStorageSettings(context) }, textOverride = "Storage Settings")
                    SecondaryButton(action(BC.cacheClear) { vm.clearEngineCache() }, textOverride = "Clear Engine Cache")
                }
                Text("WorkManager jobs: queue drain (15m), website monitor (15m), subscription refresh (hourly, honoring per-sub intervals), expired-memory cleanup (daily), boot recovery.", style = MaterialTheme.typography.bodySmall)
                PrimaryButton(action(BC.settingsScheduleWorkers) { Scheduler.scheduleAll(context); vm.measureStorage() })
            }
        }

        item {
            DashboardCard(title = "Open Sub-Modules") {
                val links = listOf(NavDest.Admin, NavDest.Models, NavDest.Subscriptions, NavDest.Notifications, NavDest.Queue, NavDest.Personas, NavDest.Developer)
                links.chunked(3).forEach { row ->
                    FlowRowCompact {
                        row.forEach { d ->
                            val c = ButtonCatalog.drawerFor(d.route)
                            SecondaryButton(action(c.copy(id = "btn_settings_open_${d.route}")) { onNavigate(d.route) }, textOverride = d.label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminPanelScreen(vm: SettingsAdminViewModel, onNavigate: (String) -> Unit) {
    val role by vm.role.collectAsState()
    val personas by vm.personas.collectAsState()
    val queueTasks by vm.queueTasks.collectAsState(initial = emptyList())
    val recentMsgs by vm.recentMessages.collectAsState()
    val auditLogs by vm.auditLogs.collectAsState()
    val storageText by vm.storageText.collectAsState()
    val ext = LocalExtendedColors.current
    val context = LocalContext.current

    var tab by remember { mutableStateOf("approvals") }
    val knowledgeVm: KnowledgeViewModel = graphViewModel { g, _ -> KnowledgeViewModel(g) }
    LaunchedEffect(Unit) { knowledgeVm.setScope(MemoryScope.ADMIN); vm.measureStorage() }
    val kDocs by knowledgeVm.docs.collectAsState()
    val kBusy by knowledgeVm.busy.collectAsState()
    var adminNoteTitle by remember { mutableStateOf("") }
    var adminNoteBody by remember { mutableStateOf("") }
    var promptDrafts by remember { mutableStateOf(mapOf<String, String>()) }

    Column(Modifier.fillMaxSize()) {
        ChoiceChips(
            options = listOf("approvals" to "Approvals", "knowledge" to "Admin Knowledge", "conversations" to "Conversations", "prompts" to "Prompts & Personas", "storage" to "Storage & Audit", "api" to "API & Security"),
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
        Text("Current RBAC role: ${role.name} (unlock ADMIN via Settings → PIN)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 14.dp))

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (tab) {
                "approvals" -> {
                    val pending = queueTasks.filter { it.status == "WAITING_APPROVAL" }
                    item { Text("Manual Approval Queue (${pending.size} waiting) — ${queueTasks.size} total tasks", style = MaterialTheme.typography.titleSmall) }
                    if (pending.isEmpty()) item { EmptyState("No drafts waiting for approval", "YouTube replies and bots with 'require approval' enabled appear here.") }
                    items(pending, key = { it.id }) { t ->
                        DashboardCard {
                            Text("${t.type} • target=${t.targetExternalId ?: "n/a"}", style = MaterialTheme.typography.labelSmall)
                            Text(t.result ?: t.prompt, style = MaterialTheme.typography.bodyMedium)
                            FlowRowCompact {
                                PrimaryButton(action(BC.queueApprove.forItem("adm" + t.id), enabled = !t.result.isNullOrBlank()) { vm.approveQueueTask(t.id, t.result ?: t.prompt) })
                                DangerButton(action(BC.queueReject.forItem("adm" + t.id)) { vm.rejectQueueTask(t.id) })
                                SecondaryButton(action(ButtonCatalog.drawerFor(NavDest.Queue.route).copy(id = "btn_adm_queue_edit_" + t.id.take(8))) { onNavigate(NavDest.Queue.route) }, textOverride = "Edit in Queue")
                            }
                        }
                    }
                }

                "knowledge" -> {
                    item {
                        DashboardCard(title = "Admin Knowledge Pool (Isolated)") {
                            Text("Documents saved in the ADMIN scope are never injected into public bot replies or default AI Studio retrieval. Access requires the ADMIN role.", style = MaterialTheme.typography.bodySmall)
                            if (role != Role.ADMIN) ErrorState("Current role is ${role.name}. Unlock ADMIN session in Settings before adding or reading admin knowledge.")
                            InputField(adminNoteTitle, { adminNoteTitle = it }, "Admin note title")
                            InputField(adminNoteBody, { adminNoteBody = it }, "Confidential admin knowledge", singleLine = false, minLines = 3, maxLines = 6)
                            PrimaryButton(action(BC.kbAdminSaveNote, enabled = role == Role.ADMIN && adminNoteTitle.isNotBlank() && adminNoteBody.isNotBlank(), loading = kBusy) {
                                knowledgeVm.addNote(adminNoteTitle, adminNoteBody); adminNoteTitle = ""; adminNoteBody = ""
                            })
                            SecondaryButton(action(ButtonCatalog.drawerFor(NavDest.Knowledge.route).copy(id = "btn_admin_open_kb")) { onNavigate(NavDest.Knowledge.route) }, textOverride = "Open Full Knowledge Base (Admin Scope)")
                        }
                    }
                    val adminDocs = kDocs.filter { it.scope == MemoryScope.ADMIN.name }
                    items(adminDocs, key = { it.id }) { d ->
                        DashboardCard {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(d.title, style = MaterialTheme.typography.titleSmall)
                                StatusBadge("ADMIN", ext.warning)
                            }
                            Text("${d.chunkCount} chunks • ${d.charCount} chars", style = MaterialTheme.typography.bodySmall)
                            DangerButton(action(BC.kbDeleteDoc.forItem("adm" + d.id), enabled = role == Role.ADMIN) { knowledgeVm.deleteDoc(d) })
                        }
                    }
                }

                "conversations" -> {
                    item { Text("Recent Message Review (${recentMsgs.size})", style = MaterialTheme.typography.titleSmall) }
                    items(recentMsgs, key = { it.id }) { m ->
                        DashboardCard {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${m.platform} • ${m.role}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                StatusBadge(m.status, statusColor(m.status))
                            }
                            Text(m.text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                "prompts" -> {
                    items(personas, key = { it.id }) { p ->
                        val draft = promptDrafts[p.id] ?: p.systemPrompt
                        DashboardCard(title = p.name, headerTrailing = { if (p.isActive) StatusBadge("ACTIVE", ext.success) }) {
                            InputField(draft, { v -> promptDrafts = promptDrafts + (p.id to v) }, "System prompt", singleLine = false, minLines = 3, maxLines = 6)
                            ToggleSwitch("Allow persona knowledge", p.allowKnowledge, { vm.togglePersonaAllowKnowledge(p) })
                            SecondaryButton(action(BC.adminTogglePersonaAdmin.forItem(p.id)) { vm.togglePersonaAdminKnowledge(p) }, textOverride = "Admin Knowledge Access: ${if (p.allowAdminKnowledge) "ALLOWED (tap to revoke)" else "DENIED (tap to allow)"}")
                            PrimaryButton(action(BC.adminTabSavePrompt.forItem(p.id), enabled = draft.isNotBlank()) { vm.savePersonaPrompt(p, draft) })
                        }
                    }
                }

                "storage" -> {
                    item {
                        SettingsCard("Storage & Data Retention") {
                            Text(storageText, style = MaterialTheme.typography.bodySmall)
                            FlowRowCompact {
                                SecondaryButton(action(BC.adminExportDbInfo) { vm.measureStorage() })
                                SecondaryButton(action(BC.modelOpenStorage.copy(id = "btn_admin_open_storage_files")) { StorageActions.openDeviceFolderPicker(context) }, textOverride = "Open Storage Folder")
                                SecondaryButton(action(BC.cacheClear.copy(id = "btn_admin_clear_cache")) { vm.clearEngineCache() }, textOverride = "Clear Engine Cache")
                                DangerButton(action(BC.adminPruneQueue) { vm.pruneOldQueue() })
                            }
                        }
                    }
                    item {
                        SettingsCard("Audit Trail (${auditLogs.size})") {
                            SecondaryButton(action(BC.settingsClearAudit.forItem("admin")) { vm.shareAuditLogs() })
                            auditLogs.take(80).forEach { a ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Text("${a.actorRole} • ${a.action} • ${if (a.success) "OK" else "DENIED/FAIL"}", style = MaterialTheme.typography.labelSmall, color = if (a.success) ext.success else MaterialTheme.colorScheme.error)
                                    Text(a.detail.take(140), style = MaterialTheme.typography.bodySmall)
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }

                "api" -> {
                    item {
                        DashboardCard(title = "External Credentials & Service Setup (Real Values Required)") {
                            Text("• Telegram: create a bot with @BotFather → paste Bot Token in Bot Manager → Test Connection → Activate.", style = MaterialTheme.typography.bodySmall)
                            Text("• Discord: Discord Developer Portal → Bot Token; enable Privileged Gateway Intents → Message Content Intent (required, close code 4014 otherwise); invite bot via OAuth2 URL with bot scope and Send Messages permission.", style = MaterialTheme.typography.bodySmall)
                            Text("• YouTube: Google Cloud Console → enable YouTube Data API v3 → OAuth 2.0 Client (Mobile/Desktop) → paste Client ID in Bot Manager → Authorize in browser → redirect aether://oauth/youtube returns auth code → Exchange OAuth Code. Comments sync every 5 minutes; all replies default to manual approval.", style = MaterialTheme.typography.bodySmall)
                            Text("• V2Ray/Xray: VLESS (incl. Reality/Vision), VMess, Trojan, Shadowsocks, SOCKS5, HTTP. Subscriptions encrypted at rest; Xray-core v26.12.22 bundled.", style = MaterialTheme.typography.bodySmall)
                            Text("• Local LLM: llama.cpp (tag v1.2.0) runs GGUF models on CPU with configurable context (512–32768) and threads (1–16). GPU/Vulkan backend is not compiled in this build.", style = MaterialTheme.typography.bodySmall)
                            Text("• Non-bundled SDKs: Psiphon, Lantern and Shard VPN SDKs are proprietary/not bundled — their provider entries return an explicit UNAVAILABLE status rather than simulating a connection.", style = MaterialTheme.typography.bodySmall)
                            SecondaryButton(action(ButtonCatalog.drawerFor(NavDest.Bots.route).copy(id = "btn_admin_go_bots")) { onNavigate(NavDest.Bots.route) }, textOverride = "Open Bot Manager")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NotificationHistoryScreen(vm: SettingsAdminViewModel) {
    val items by vm.notifications.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Notification History (${items.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                SecondaryButton(action(BC.notifMarkAllRead, enabled = items.any { !it.isRead }) { vm.markAllRead() })
            }
            Text("'Delivered' means posted to the Android status bar; entries held back by quiet hours, category toggles or deduplication still appear here as persistent history.", style = MaterialTheme.typography.bodySmall)
        }
        if (items.isEmpty()) item { EmptyState("No notifications recorded", "Change alerts, bot events and system notifications are logged here.") }
        items(items, key = { it.id }) { n ->
            DashboardCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(n.category, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    StatusBadge(if (n.delivered) "DELIVERED" else "HISTORY ONLY", if (n.delivered) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(n.title + if (n.isRead) "" else "  •  (unread)", style = MaterialTheme.typography.titleSmall, fontWeight = if (n.isRead) FontWeight.Normal else FontWeight.Bold)
                Text(n.body, style = MaterialTheme.typography.bodySmall)
                Text(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(n.createdAt)), style = MaterialTheme.typography.labelSmall)
                if (!n.isRead) SecondaryButton(action(BC.notifMarkOne.forItem(n.id)) { vm.markRead(n.id) })
            }
        }
    }
}

@Composable
fun DeveloperModeScreen(vm: SettingsAdminViewModel, onNavigate: (String) -> Unit) {
    val selfLines by vm.selfTestLines.collectAsState()
    val selfRunning by vm.selfTestRunning.collectAsState()
    val context = LocalContext.current
    val ext = LocalExtendedColors.current

    var refreshTick by remember { mutableIntStateOf(0) }
    var contractQuery by remember { mutableStateOf("") }
    var nativeReport by remember { mutableStateOf("Not checked yet") }

    val manifestErrors = remember(refreshTick) {
        ActionBus.verifyManifest(ButtonCatalog.catalogSnapshot(), BC.KNOWN_SERVICES)
    }
    val snapshot = remember(refreshTick) { ButtonCatalog.catalogSnapshot().distinctBy { it.id } }
    val boundNow = remember(refreshTick) { ActionBus.boundIds() }
    val clickCounts = ActionBus.clickCounts
    val clickLog = ActionBus.clickLog

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Button Binding & Contract Audit", headerTrailing = { StatusBadge(if (manifestErrors.isEmpty()) "PASS" else "FAIL", if (manifestErrors.isEmpty()) ext.success else MaterialTheme.colorScheme.error) }) {
                Text("Catalog contracts (unique static + drawer): ${ButtonCatalog.all.size}", style = MaterialTheme.typography.bodySmall)
                Text("Snapshot size (incl. runtime per-item contracts): ${ButtonCatalog.catalogSnapshot().size}", style = MaterialTheme.typography.bodySmall)
                Text("Live bound handlers right now on mounted composition: ${boundNow.size} • Click events dispatched: ${clickCounts.values.sum()}", style = MaterialTheme.typography.bodySmall)
                Text("Note: only composables currently on screen (plus dialogs open) register live ActionBus handlers. Unmounted routes register when navigated to.", style = MaterialTheme.typography.labelSmall)
                if (manifestErrors.isNotEmpty()) manifestErrors.forEach { ErrorState(it) }
                FlowRowCompact {
                    PrimaryButton(action(BC.devReverifyButtons) { refreshTick++ })
                    PrimaryButton(action(BC.devRunSelfTest, loading = selfRunning) {
                        refreshTick++
                        vm.runSelfTest {
                            ActionBus.verifyManifest(ButtonCatalog.catalogSnapshot(), BC.KNOWN_SERVICES).take(5)
                        }
                    })
                    SecondaryButton(action(BC.devSeedDemoSite) {
                        val html = """
                            <html><body style='font-family:sans-serif;padding:20px'>
                            <h1>AETHER Monitor Test Page</h1>
                            <div class='product-card'><h2>Mechanical Keyboard</h2><span class='price'>$120</span><span class='stock'>In Stock</span></div>
                            <div class='product-card'><h2>USB-C Hub</h2><span class='price'>$49</span><span class='stock'>In Stock</span></div>
                            </body></html>
                        """.trimIndent()
                        val f = File(context.cacheDir, "aether_monitor_test.html")
                        f.writeText(html)
                        val target = "file://${f.absolutePath}"
                        com.aether.controlcenter.ui.screens.MonitorLaunchBus.pendingUrl.value = target
                        ToastBusShow("Test page loaded in LLM WebMonitor. Tap Select Area on a price to monitor it.")
                        onNavigate(NavDest.Monitor.route)
                    })
                }
            }
        }

        if (selfLines.isNotEmpty() || selfRunning) {
            item {
                DashboardCard(title = "Backend Self-Test Results") {
                    if (selfRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
                    selfLines.forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall, color = if (line.startsWith("PASS")) ext.success else MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        item {
            DashboardCard(title = "Native Runtimes & Build Info") {
                val pkgInfo = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull() }
                Text("Package: ${context.packageName} • Version: ${pkgInfo?.versionName ?: "?"} • SDK Int: ${Build.VERSION.SDK_INT}", style = MaterialTheme.typography.bodySmall)
                Text(nativeReport, style = MaterialTheme.typography.bodySmall)
                SecondaryButton(action(ButtonCatalog.themeSave.copy(id = "btn_dev_check_native")) {
                    val llama = runCatching { LlamaNativeBridge.ensureLoaded(); "libaether-llama.so LOADED" }.getOrElse { "libaether-llama.so NOT LOADED (${it.message})" }
                    val hev = runCatching { HevJniBridge.load(); "libhev-socks5-tunnel.so LOADED" }.getOrElse { "libhev-socks5-tunnel.so NOT LOADED (${it.message})" }
                    val xrayFile = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
                    val xray = "libxray.so executable present=${xrayFile.exists()} executable=${xrayFile.canExecute()} size=${xrayFile.length()}"
                    nativeReport = "$llama\n$hev\n$xray"
                }, textOverride = "Probe Native Libraries")
            }
        }

        item {
            DashboardCard(title = "Live Action Dispatch Log (${clickLog.size})") {
                clickLog.take(20).forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
        }

        item {
            SearchField(contractQuery, { contractQuery = it }, "Filter button contracts by id, label, service, screen…")
        }
        items(snapshot.filter { c ->
            contractQuery.isBlank() || listOf(c.id, c.label, c.backendService, c.screen, c.purpose).any { it.contains(contractQuery, true) }
        }.take(250), key = { it.id }) { c ->
            DashboardCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(c.id, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    StatusBadge(if (ActionBus.isBound(c.id)) "BOUND NOW" else "NOT MOUNTED", if (ActionBus.isBound(c.id)) ext.success else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("${c.screen} (${c.route}) • Label: '${c.label}'", style = MaterialTheme.typography.bodySmall)
                Text("Service: ${c.backendService} • Permission: ${c.permission} • Clicks: ${clickCounts[c.id] ?: 0}", style = MaterialTheme.typography.labelSmall)
                Text("Purpose: ${c.purpose}", style = MaterialTheme.typography.bodySmall)
                Text("Input: ${c.inputParams} → Expected: ${c.expectedOutput}", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun ToastBusShow(msg: String) {
    com.aether.controlcenter.ui.ToastBus.messages.tryEmit(msg)
}
