package com.aether.controlcenter.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.data.db.ConversationEntity
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.vm.BotViewModel

@Composable
fun ConnectionsScreen(vm: BotViewModel) {
    val bots by vm.bots.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val messages by vm.selectedMessages.collectAsState()
    val selectedId by vm.selectedConversationId.collectAsState()
    val busyId by vm.busyBotId.collectAsState()

    var manualBotForConv by remember { mutableStateOf<ConversationEntity?>(null) }
    var manualText by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Platform Connections") {
                listOf("TELEGRAM", "DISCORD", "YOUTUBE").forEach { plat ->
                    val pb = bots.filter { it.platform == plat }
                    DashboardCard(modifier = Modifier.padding(vertical = 2.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(plat, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            StatusBadge(if (pb.any { it.status == "CONNECTED" }) "CONNECTED" else if (pb.isEmpty()) "NOT CONFIGURED" else "OFFLINE", statusColor(if (pb.any { it.status == "CONNECTED" }) "CONNECTED" else "IDLE"))
                        }
                        Text("${pb.size} account(s) • ${pb.count { it.active }} active", style = MaterialTheme.typography.bodySmall)
                        FlowRowCompact {
                            pb.take(2).forEach { b ->
                                SecondaryButton(action(BC.botTest.forItem("conn" + b.id.take(6)), loading = busyId == b.id) { vm.testBot(b.id) }, textOverride = "Test ${b.name}")
                                if (b.platform == "YOUTUBE") {
                                    SecondaryButton(action(BC.botSyncYoutube.forItem(b.id)) { vm.syncYouTube(b.id) }, textOverride = "Sync")
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            DashboardCard(title = "Conversations & Message Review", headerTrailing = { Text("${conversations.size}", style = MaterialTheme.typography.labelSmall) }) {
                Text("Showing up to 200 most recent conversations persisted in Room. Tap a conversation to review messages, send a manual reply, or enqueue an AI-generated reply.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (conversations.isEmpty()) item { EmptyState("No conversations yet", "Activate a bot and send it a message, or sync YouTube comments from Bot Manager.") }
        items(conversations, key = { it.id }) { c ->
            DashboardCard(modifier = Modifier.clickable { manualBotForConv = c; vm.selectConversation(c.id) }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(c.title.ifBlank { c.externalChatId }, style = MaterialTheme.typography.titleSmall)
                    StatusBadge(c.platform, MaterialTheme.colorScheme.secondary)
                }
                Text("Chat ID: ${c.externalChatId}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    manualBotForConv?.let { c ->
        val bot = bots.firstOrNull { it.id == c.botId }
        AlertDialog(onDismissRequest = { manualBotForConv = null; vm.selectConversation(null) }, title = { Text("Conversation • ${c.platform}") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Target ID: ${c.externalChatId}", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(messages.takeLast(30), key = { it.id }) { m ->
                        DashboardCard {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(m.role, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                StatusBadge(m.status, statusColor(m.status))
                            }
                            Text(m.text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                InputField(manualText, { manualText = it }, "Manual reply text", singleLine = false, minLines = 2, maxLines = 4)
                FlowRowCompact {
                    PrimaryButton(action(BC.connOpenManual, enabled = manualText.isNotBlank() && bot != null) {
                        bot?.let { vm.sendManual(it.id, c.externalChatId, manualText) { manualText = "" } }
                    })
                    SecondaryButton(action(BC.connGenerateDraft) { vm.enqueueDraftForConversation(c) })
                }
            }
        }, confirmButton = { SecondaryButton(action(BC.dialogCancel) { manualBotForConv = null; vm.selectConversation(null) }, textOverride = "Close") })
    }
}
