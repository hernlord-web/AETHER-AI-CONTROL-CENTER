package com.aether.controlcenter.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.knowledge.MemoryScope
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.KnowledgeViewModel
import com.aether.controlcenter.ui.vm.QueueViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "imported-document"
}

@Composable
fun KnowledgeBaseScreen(vm: KnowledgeViewModel) {
    val docs by vm.docs.collectAsState()
    val scope by vm.scope.collectAsState()
    val retrieved by vm.retrieved.collectAsState()
    val lastSummary by vm.lastSummary.collectAsState()
    val busy by vm.busy.collectAsState()
    val ragAnswer by vm.ragAnswer.collectAsState()
    val ragRunning by vm.ragRunning.collectAsState()
    val context = LocalContext.current
    val ext = LocalExtendedColors.current

    var noteOpen by remember { mutableStateOf(false) }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }
    var urlOpen by remember { mutableStateOf(false) }
    var urlModeQueue by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var confirmPurge by remember { mutableStateOf(false) }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            runCatching { context.contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            vm.importFile(it, resolveDisplayName(context, it))
        }
    }

    if (noteOpen) {
        AlertDialog(
            onDismissRequest = { noteOpen = false },
            title = { Text("Add Knowledge Note (${scope.name})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputField(noteTitle, { noteTitle = it }, "Note title")
                    InputField(noteBody, { noteBody = it }, "Knowledge text", singleLine = false, minLines = 4, maxLines = 8)
                }
            },
            confirmButton = { PrimaryButton(action(BC.kbAddNote, enabled = noteTitle.isNotBlank() && noteBody.isNotBlank(), loading = busy) { vm.addNote(noteTitle, noteBody); noteOpen = false; noteTitle = ""; noteBody = "" }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { noteOpen = false }) }
        )
    }

    if (urlOpen) {
        AlertDialog(
            onDismissRequest = { urlOpen = false },
            title = { Text(if (urlModeQueue) "Queue URL Summary Task" else "Extract & Index URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Link Intelligence fetches the page with polite headers and robots.txt compliance, strips scripts/navigation, extracts text/links, and refuses CAPTCHA or login-walled pages.", style = MaterialTheme.typography.bodySmall)
                    InputField(urlText, { urlText = it }, "https:// article URL")
                }
            },
            confirmButton = {
                PrimaryButton(action(if (urlModeQueue) BC.kbQueueSummary else BC.kbAddUrl, enabled = urlText.startsWith("http")) {
                    if (urlModeQueue) vm.summarizeUrlInQueue(urlText) else vm.addUrl(urlText)
                    urlOpen = false; urlText = ""
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { urlOpen = false }) }
        )
    }

    if (confirmPurge) {
        ConfirmationDialog(
            title = "Purge Expired Memory?",
            message = "Expired documents and chunks in TTL-bound scopes (SHORT_TERM, CONVERSATION, TASK_CONTEXT) will be permanently deleted.",
            confirmAction = action(BC.kbPurgeExpired.forItem("confirm")) { vm.purgeExpired(); confirmPurge = false },
            dismissAction = action(BC.dialogCancel) { confirmPurge = false },
            onAfterConfirm = { confirmPurge = false }
        )
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Memory Scope (${MemoryScope.entries.size} isolated scopes)") {
                ChoiceChips(options = MemoryScope.entries.map { it.name to it.name.replace('_', ' ') }, selected = scope.name, onSelect = { k -> vm.setScope(MemoryScope.valueOf(k)) })
                val ttlDesc = when (scope) {
                    MemoryScope.SHORT_TERM -> "TTL: 24 hours"
                    MemoryScope.CONVERSATION -> "TTL: 7 days"
                    MemoryScope.TASK_CONTEXT -> "TTL: 2 hours"
                    MemoryScope.ADMIN -> "Admin-only pool. Never injected into public bot or default RAG context."
                    else -> "No automatic expiry (persistent)"
                }
                Text(ttlDesc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRowCompact {
                    PrimaryButton(action(BC.kbImportFile, enabled = !busy) { fileLauncher.launch(arrayOf("application/pdf", "text/plain", "text/markdown", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream")) })
                    SecondaryButton(action(BC.kbAddNote, enabled = !busy) { noteOpen = true })
                    SecondaryButton(action(BC.kbAddUrl.forItem("open")) { urlModeQueue = false; urlOpen = true })
                    SecondaryButton(action(BC.kbQueueSummary.forItem("open")) { urlModeQueue = true; urlOpen = true })
                    DangerButton(action(BC.kbPurgeExpired.forItem("ask")) { confirmPurge = true })
                }
                if (busy) LoadingIndicator()
            }
        }

        item {
            DashboardCard(title = "Scoped RAG Retrieval & Local AI Answer") {
                InputField(query, { query = it }, "Query or question against ${scope.name}")
                FlowRowCompact {
                    SecondaryButton(action(BC.kbSearch, enabled = query.isNotBlank() && !busy) { vm.retrieve(query, includeAdmin = scope == MemoryScope.ADMIN) })
                    PrimaryButton(action(BC.kbAskRag, enabled = query.isNotBlank() && !ragRunning, loading = ragRunning) { vm.askRag(query) })
                }
                Text("Retrieval uses local 128-dim signed unigram+bigram feature-hash vectors with cosine similarity (offline lexical-semantic hashing; no external embedding API required).", style = MaterialTheme.typography.labelSmall)
                retrieved.forEach { r ->
                    DashboardCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(r.docTitle, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            StatusBadge("score ${"%.3f".format(r.score)}", MaterialTheme.colorScheme.secondary)
                        }
                        Text("Source: ${r.sourceLabel} • Scope: ${r.scope}", style = MaterialTheme.typography.labelSmall)
                        Text(r.text, style = MaterialTheme.typography.bodySmall, maxLines = 6)
                    }
                }
                if (ragAnswer.isNotBlank() || ragRunning) {
                    HorizontalDivider()
                    Text("Local AI RAG Answer", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Text(if (ragAnswer.isBlank()) "Generating via persistent queue…" else ragAnswer, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        lastSummary?.let { s ->
            item {
                DashboardCard(title = "Last Link Intelligence Extraction") {
                    Text(s, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            Text("Stored Knowledge Documents (${docs.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        if (docs.isEmpty()) item { EmptyState("Knowledge base is empty", "Import a PDF/DOCX/TXT/Markdown file, add a note, or extract a URL.") }
        items(docs, key = { it.id }) { d ->
            DashboardCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(d.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    StatusBadge(d.scope, MaterialTheme.colorScheme.secondary)
                }
                Text("${d.sourceType} • ${d.charCount} chars • ${d.chunkCount} chunks", style = MaterialTheme.typography.bodySmall)
                d.expiresAt?.let { Text("Expires: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(it))}", style = MaterialTheme.typography.labelSmall) }
                d.url?.let { Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                DangerButton(action(BC.kbDeleteDoc.forItem(d.id)) { vm.deleteDoc(d) })
            }
        }
    }
}

@Composable
fun QueueManagementScreen(vm: QueueViewModel) {
    val rt by vm.runtime.collectAsState()
    val tasks by vm.tasks.collectAsState()
    val allTasks by vm.allTasks.collectAsState()
    val filter by vm.filter.collectAsState()
    val ext = LocalExtendedColors.current

    var approveTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var approveText by remember { mutableStateOf("") }
    var enqueueOpen by remember { mutableStateOf(false) }
    var enqueuePrompt by remember { mutableStateOf("") }
    var enqueuePriority by remember { mutableStateOf("10") }

    if (approveTarget != null) {
        val (tid, _) = approveTarget!!
        AlertDialog(
            onDismissRequest = { approveTarget = null },
            title = { Text("Review & Edit Draft Before Publishing") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Approve & Publish sends this exact text through the originating bot connector. Nothing is sent without approval.", style = MaterialTheme.typography.bodySmall)
                    InputField(approveText, { approveText = it }, "Message / reply draft", singleLine = false, minLines = 4, maxLines = 8)
                }
            },
            confirmButton = { PrimaryButton(action(BC.dialogConfirm.forItem("approveq"), enabled = approveText.isNotBlank()) { vm.approve(tid, approveText); approveTarget = null }) }
            ,
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { approveTarget = null }) }
        )
    }

    if (enqueueOpen) {
        AlertDialog(
            onDismissRequest = { enqueueOpen = false },
            title = { Text("Enqueue AI Task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputField(enqueuePrompt, { enqueuePrompt = it }, "Prompt", singleLine = false, minLines = 3, maxLines = 6)
                    InputField(enqueuePriority, { enqueuePriority = it.filter { c -> c.isDigit() } }, "Priority (lower runs first)")
                }
            },
            confirmButton = { PrimaryButton(action(BC.dialogConfirm.forItem("enq"), enabled = enqueuePrompt.isNotBlank()) { vm.enqueueTask(enqueuePrompt, enqueuePriority.toIntOrNull() ?: 10); enqueuePrompt = ""; enqueueOpen = false }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { enqueueOpen = false }) }
        )
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "Persistent Sequential Queue", headerTrailing = { StatusBadge(if (rt.paused) "PAUSED" else if (rt.running) "RUNNING" else "IDLE", statusColor(if (rt.paused) "PAUSED" else "RUNNING")) }) {
                val countsMap = allTasks.groupingBy { it.status }.eachCount()
                Text("Consumer concurrency: 1 (strict FIFO within priority) • Processed this session: ${rt.processedSessionCount}", style = MaterialTheme.typography.bodySmall)
                Text("PENDING ${countsMap["PENDING"] ?: 0} • PROCESSING ${countsMap["PROCESSING"] ?: 0} • APPROVAL ${countsMap["WAITING_APPROVAL"] ?: 0} • FAILED ${countsMap["FAILED"] ?: 0}", style = MaterialTheme.typography.labelSmall)
                rt.currentType?.let { Text("Currently processing: $it (${rt.processingTaskId?.take(8)})", style = MaterialTheme.typography.bodySmall) }
                FlowRowCompact {
                    PrimaryButton(action(BC.queueResume, enabled = rt.paused) { vm.resume() })
                    SecondaryButton(action(BC.queuePause, enabled = !rt.paused) { vm.pause() })
                    SecondaryButton(action(BC.queueEnqueuedPrompt) { enqueueOpen = true })
                }
            }
        }

        item {
            ChoiceChips(
                options = listOf("ALL", "PENDING", "PROCESSING", "WAITING_APPROVAL", "PAUSED", "COMPLETED", "FAILED", "CANCELLED").map { it to it.replace('_', ' ') },
                selected = filter,
                onSelect = { vm.setFilter(it) }
            )
        }

        if (tasks.isEmpty()) item { EmptyState("No queue tasks for filter", "Bot incoming messages, Studio prompts and URL summaries appear here.") }
        items(tasks, key = { it.id }) { t ->
            DashboardCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${t.type} • P${t.priority}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    StatusBadge(t.status, statusColor(t.status))
                }
                Text(t.prompt, style = MaterialTheme.typography.bodySmall, maxLines = 5)
                if (!t.result.isNullOrBlank()) {
                    HorizontalDivider()
                    Text("Result / Draft:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(t.result, style = MaterialTheme.typography.bodySmall, maxLines = 6)
                }
                t.error?.let { ErrorState(it) }
                Text("Retries: ${t.retryCount}/${t.maxRetries} • Approval required: ${t.requireApproval} • Created ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(t.createdAt))}", style = MaterialTheme.typography.labelSmall)
                FlowRowCompact {
                    if (t.status == "WAITING_APPROVAL") {
                        PrimaryButton(action(BC.queueApprove.forItem(t.id)) { approveTarget = t.id to (t.result ?: ""); approveText = t.result ?: "" })
                        DangerButton(action(BC.queueReject.forItem(t.id)) { vm.reject(t.id) })
                    }
                    if (t.status in listOf("FAILED", "CANCELLED")) {
                        SecondaryButton(action(BC.queueRetry.forItem(t.id)) { vm.retry(t.id) })
                    }
                    if (t.status in listOf("PENDING", "PAUSED")) {
                        SecondaryButton(action(BC.queueCancel.forItem(t.id)) { vm.cancel(t.id) })
                    }
                }
            }
        }
    }
}
