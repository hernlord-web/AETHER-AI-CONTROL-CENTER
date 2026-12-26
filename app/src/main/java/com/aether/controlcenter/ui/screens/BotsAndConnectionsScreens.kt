package com.aether.controlcenter.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.bot.BotDraft
import com.aether.controlcenter.data.db.BotEntity
import com.aether.controlcenter.data.db.ConversationEntity
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.vm.BotViewModel
import com.aether.controlcenter.ui.vm.DeepLinkBus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BotManagerScreen(vm: BotViewModel) {
    val bots by vm.bots.collectAsState()
    val personas by vm.personas.collectAsState()
    val rt by vm.automationRuntime.collectAsState()
    val busyId by vm.busyBotId.collectAsState()
    val dcChannels by vm.discordChannels.collectAsState()
    val oauthUrl by vm.oauthAuthUrl.collectAsState()
    val context = LocalContext.current

    var activeDialog by remember { mutableStateOf<String?>(null) }
    var editingBot by remember { mutableStateOf<BotEntity?>(null) }
    var dcChannelsBot by remember { mutableStateOf<BotEntity?>(null) }

    // Deep link OAuth callback bus
    val oauthRedirect by DeepLinkBus.oauthRedirect.collectAsState()
    LaunchedEffect(oauthRedirect) {
        oauthRedirect?.let { vm.handleDeepLink(it); DeepLinkBus.oauthRedirect.value = null }
    }

    LaunchedEffect(Unit) { activeDialog = null }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Automation Engine", headerTrailing = { StatusBadge(if (rt.runningLoops > 0) "ACTIVE" else "STOPPED", statusColor(if (rt.runningLoops > 0) "ACTIVE" else "IDLE")) }) {
                KeyVal("Running bot loops", "${rt.runningLoops}")
                KeyVal("Foreground service", if (rt.serviceRunning) "Running" else "Not running")
                KeyVal("Last activity", rt.lastActivity)
                FlowRowCompact {
                    PrimaryButton(action(BC.botAdd) { editingBot = null; activeDialog = "editBot" })
                    PrimaryButton(action(BC.botStartService, enabled = bots.any { it.active }) { vm.startAutomationService() })
                    SecondaryButton(action(BC.botStopService, enabled = rt.serviceRunning || bots.any { it.active }) { vm.stopAutomationService() })
                }
                Text("Telegram uses official Bot API long polling. Discord uses official Gateway WebSocket v10. YouTube uses YouTube Data API v3 commentThreads. Tokens are AES-256-GCM encrypted in Android Keystore and never logged.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (bots.isEmpty()) item { EmptyState("No bots configured", "Tap Add Bot to connect a Telegram, Discord or YouTube bot.") }
        items(bots, key = { it.id }) { b ->
            val isBusy = busyId == b.id
            DashboardCard(title = "${b.name} (${b.platform})", headerTrailing = { StatusBadge(b.status, statusColor(b.status)) }) {
                KeyVal("Auto reply / approval", "${if (b.autoReply) "Auto" else "Manual"} / ${if (b.requireApproval) "Approval required" else "Direct publish"}")
                KeyVal("Persona", personas.firstOrNull { it.id == b.personaId }?.name ?: "Active default persona")
                KeyVal("Target ID", b.defaultTargetId ?: "Any (from incoming message)")
                if (b.lastSyncAt != null) KeyVal("Last sync", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(b.lastSyncAt)))
                b.lastError?.let { ErrorState(it) }
                ToggleSwitch("Bot active", b.active, { vm.toggleBot(b) }, enabled = !isBusy, subtitle = "When active, incoming messages queue AI tasks.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto-reply", modifier = Modifier.weight(1f))
                    Switch(checked = b.autoReply, onCheckedChange = { checked -> vm.updateBotFlags(b, checked, b.requireApproval, b.notificationsEnabled, b.defaultTargetId ?: "", b.personaId) }, modifier = Modifier.testTag("switch_auto_${b.id.take(8)}"))
                    Spacer(Modifier.width(8.dp))
                    Text("Approval", modifier = Modifier.weight(1f))
                    Switch(checked = b.requireApproval, onCheckedChange = { checked -> vm.updateBotFlags(b, b.autoReply, checked, b.notificationsEnabled, b.defaultTargetId ?: "", b.personaId) }, modifier = Modifier.testTag("switch_approval_${b.id.take(8)}"))
                }
                FlowRowCompact {
                    SecondaryButton(action(BC.botTest.forItem(b.id), loading = isBusy) { vm.testBot(b.id) })
                    SecondaryButton(action(BC.botEdit.forItem(b.id)) { editingBot = b; activeDialog = "editBot" })
                    if (b.platform == "YOUTUBE") {
                        SecondaryButton(action(BC.botSyncYoutube.forItem(b.id), loading = isBusy) { vm.syncYouTube(b.id) })
                    }
                    if (b.platform == "DISCORD") {
                        SecondaryButton(action(BC.botDiscordChannels.forItem(b.id), loading = isBusy) { dcChannelsBot = b; activeDialog = "dcChannels"; vm.loadDiscordChannels(b.id) })
                    }
                    DangerButton(action(BC.botDelete.forItem(b.id)) { vm.deleteBot(b) })
                }
            }
        }
    }

    if (activeDialog == "editBot") {
        val eb = editingBot
        var platform by remember { mutableStateOf(eb?.platform ?: "TELEGRAM") }
        var name by remember { mutableStateOf(eb?.name ?: "") }
        var secret by remember { mutableStateOf("") }
        var clientId by remember { mutableStateOf(eb?.clientId ?: "") }
        var targetId by remember { mutableStateOf(eb?.defaultTargetId ?: "") }
        var guildId by remember { mutableStateOf(eb?.guildId ?: "") }
        var personaId by remember { mutableStateOf(eb?.personaId ?: "") }
        var autoReply by remember { mutableStateOf(eb?.autoReply ?: true) }
        var requireApproval by remember { mutableStateOf(eb?.requireApproval ?: true) }
        var allowedChats by remember { mutableStateOf(eb?.allowedChats ?: "") }
        var blockedUsers by remember { mutableStateOf(eb?.blockedUsers ?: "") }
        var notifs by remember { mutableStateOf(eb?.notificationsEnabled ?: true) }
        var oauthCodeInput by remember { mutableStateOf("") }
        var apiBaseUrl by remember { mutableStateOf(eb?.apiBaseUrl ?: "") }
        var pollInterval by remember { mutableStateOf((eb?.pollIntervalMinutes ?: 3).toString()) }
        var tokenCheck by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
        var tokenBusy by remember { mutableStateOf(false) }

        AlertDialog(onDismissRequest = { activeDialog = null }, title = { Text(if (eb == null) "Configure Bot" else "Edit ${eb.name}") }, text = {
            LazyColumn(Modifier.heightIn(max = 540.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (eb == null) {
                    item { ChoiceChips(listOf("TELEGRAM" to "Telegram", "DISCORD" to "Discord", "YOUTUBE" to "YouTube", "TWITTER" to "X / Twitter"), platform, { platform = it }) }
                }
                if (platform == "TELEGRAM" || platform == "DISCORD") {
                    item {
                        Text(
                            if (platform == "TELEGRAM") "1. Open @BotFather in Telegram → /newbot → copy the token → paste it below."
                            else "1. Discord Developer Portal → Bot → Reset Token → copy → paste below.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    item {
                        InputField(
                            secret, { secret = it; tokenCheck = null },
                            if (eb != null) "New token (leave blank to keep current)" else if (platform == "TELEGRAM") "Telegram Bot API token (123456:ABC-DEF…)" else "Discord Bot token"
                        )
                    }
                    if (platform == "TELEGRAM") {
                        item {
                            FlowRowCompact {
                                SecondaryButton(action(BC.botTest.copy(id = "btn_bot_validate_token"), enabled = secret.isNotBlank() && !tokenBusy) {
                                    tokenBusy = true
                                    vm.probeTelegram(secret, apiBaseUrl) { ok, msg ->
                                        tokenBusy = false
                                        tokenCheck = ok to msg
                                        if (ok && name.isBlank()) name = msg.substringAfter("@").substringBefore(" (").ifBlank { "Telegram Bot" }
                                    }
                                }, textOverride = if (tokenBusy) "Checking…" else "2. Check token")
                            }
                            tokenCheck?.let { (ok, msg) ->
                                Text(msg, style = MaterialTheme.typography.labelSmall, color = if (ok) com.aether.controlcenter.ui.theme.AetherSuccess else MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    item {
                        InputField(targetId, { targetId = it }, if (platform == "TELEGRAM") "Default chat ID (optional — send a message to @userinfobot to get yours)" else "Default channel ID (optional)")
                    }
                    if (platform == "DISCORD") item { InputField(guildId, { guildId = it }, "Discord guild ID (optional)") }
                }
                if (platform == "TELEGRAM" || platform == "DISCORD") item { InputField(name, { name = it }, "Display name") }
                if (platform == "YOUTUBE") {
                    item { Text("YouTube OAuth 2.0 (PKCE, YouTube Data API v3)", style = MaterialTheme.typography.titleSmall) }
                    item { InputField(clientId, { clientId = it }, "Google OAuth Client ID (Android/Desktop type)") }
                    item {
                        SecondaryButton(action(BC.botOauthStart, enabled = clientId.isNotBlank()) {
                            val url = vm.startYouTubeOAuth(clientId, name.ifBlank { "YouTube Bot" })
                            if (url != null) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        })
                    }
                    item { InputField(oauthCodeInput, { oauthCodeInput = it }, "Paste returned code or aether://oauth?... redirect URL") }
                    item {
                        SecondaryButton(action(BC.botOauthCodeExchange, enabled = oauthCodeInput.isNotBlank()) {
                            vm.completeYouTubeOAuth(oauthCodeInput)
                            oauthCodeInput = ""
                            activeDialog = null
                        })
                    }
                    item { Text("Or paste an existing OAuth access token below for immediate testing (expires ~1 hour without refresh token):", style = MaterialTheme.typography.bodySmall) }
                    item { InputField(secret, { secret = it }, "YouTube OAuth access token") }
                    item { InputField(targetId, { targetId = it }, "Channel ID (UC… optional, default = first channel)") }
                }
                item {
                    DropdownMenu("Persona assignment", personas.firstOrNull { it.id == personaId }?.name ?: "Active default persona",
                        listOf("" to "Active default persona") + personas.map { it.id to it.name }, { personaId = it })
                }
                item { InputField(allowedChats, { allowedChats = it }, "Allowed chat/channel IDs (one per line, blank = all)", singleLine = false, minLines = 1, maxLines = 3) }
                item { InputField(blockedUsers, { blockedUsers = it }, "Blocked user IDs/usernames (one per line)", singleLine = false, minLines = 1, maxLines = 3) }
                item { ToggleSwitch("Auto-reply to incoming messages", autoReply, { autoReply = it }) }
                item { ToggleSwitch("Require manual approval before publishing", requireApproval, { requireApproval = it }) }
                item { ToggleSwitch("Notify me on incoming messages", notifs, { notifs = it }) }
                item { InputField(apiBaseUrl, { apiBaseUrl = it }, if (platform == "TELEGRAM") "Custom Bot API base URL (optional proxy)" else "Custom API base URL override (optional)") }
                item { InputField(pollInterval, { pollInterval = it.filter { c -> c.isDigit() } }, "Poll interval minutes (YouTube / X mentions)") }
            }
        }, confirmButton = {
            PrimaryButton(action(BC.botSave, enabled = name.isNotBlank() || (platform == "YOUTUBE" && secret.isNotBlank() || eb != null)) {
                val plat = if (eb != null) eb.platform else platform
                vm.saveBot(
                    BotDraft(
                        id = eb?.id, platform = plat, name = name.ifBlank { "$plat Bot" },
                        secret = secret, clientId = clientId.ifBlank { eb?.clientId }, defaultTargetId = targetId.ifBlank { null },
                        guildId = guildId.ifBlank { null }, personaId = personaId.ifBlank { null },
                        autoReply = autoReply, requireApproval = requireApproval, allowedChats = allowedChats,
                        blockedUsers = blockedUsers, notificationsEnabled = notifs,
                        apiBaseUrl = apiBaseUrl.trim(), pollIntervalMinutes = (pollInterval.toIntOrNull() ?: 3).coerceIn(1, 1440)
                    )
                ) { activeDialog = null }
            })
        }, dismissButton = { SecondaryButton(action(BC.dialogCancel) { activeDialog = null }) })
    }

    if (activeDialog == "dcChannels" && dcChannelsBot != null) {
        val dcb = dcChannelsBot!!
        AlertDialog(onDismissRequest = { activeDialog = null }, title = { Text("Discord Channels") }, text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    SecondaryButton(action(BC.botDiscordChannels) { vm.loadDiscordChannels(dcb.id) }, textOverride = "Reload Channels")
                    Text("Select a channel to set as the default target channel for replies:", style = MaterialTheme.typography.bodySmall)
                }
                items(dcChannels, key = { it.id }) { ch ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("#${ch.name}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        SecondaryButton(action(BC.botDiscordChannels.forItem(ch.id)) {
                            val updated = dcb.copy(defaultTargetId = ch.id, guildId = ch.guildId)
                            vm.saveBot(BotDraft(id = updated.id, platform = updated.platform, name = updated.name, defaultTargetId = ch.id, guildId = ch.guildId, personaId = updated.personaId, autoReply = updated.autoReply, requireApproval = updated.requireApproval, allowedChats = updated.allowedChats, blockedUsers = updated.blockedUsers, notificationsEnabled = updated.notificationsEnabled))
                            dcChannelsBot = updated
                            activeDialog = null
                        }, textOverride = "Use")
                    }
                }
            }
        }, confirmButton = { SecondaryButton(action(BC.dialogCancel) { activeDialog = null }, textOverride = "Close") })
    }
}
