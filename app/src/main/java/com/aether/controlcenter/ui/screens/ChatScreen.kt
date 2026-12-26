package com.aether.controlcenter.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.vm.ChatMessageItem
import com.aether.controlcenter.ui.vm.ChatViewModel
import com.aether.controlcenter.ui.vm.StudioViewModel

/**
 * AI Studio → Chat tab: multi-turn conversation with the LLM (local GGUF or API backend).
 * The first turn is a normal single prompt; every following turn sends the prior conversation
 * as context and streams the answer as a chat bubble.
 */
@Composable
fun AiChatScreen(vm: ChatViewModel, studioVm: StudioViewModel, onOpenModels: () -> Unit) {
    val messages by vm.messages.collectAsState()
    val streaming by vm.streaming.collectAsState()
    val streamingText by vm.streamingText.collectAsState()
    val status by vm.status.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val sessionId by vm.sessionId.collectAsState()
    val personas by studioVm.personas.collectAsState()
    val engine by studioVm.engine.collectAsState()
    val llmSettings by studioVm.llmSettings.collectAsState()

    var input by remember { mutableStateOf("") }
    var systemPrompt by remember { mutableStateOf("") }
    var selectedPersonaId by remember { mutableStateOf<String?>(null) }
    var showSessionList by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val storageFiles = remember { mutableStateOf(com.aether.controlcenter.ai.PrivateStorageReader.load(context)) }
    val storageError = remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var lastError: String? = null
            for (uri in uris) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                com.aether.controlcenter.ai.PrivateStorageReader.readUri(context, uri)
                    .onSuccess { att ->
                        storageFiles.value = com.aether.controlcenter.ai.PrivateStorageReader.add(context, att)
                    }
                    .onFailure { lastError = it.message?.take(160) ?: "Could not read file" }
            }
            storageError.value = lastError ?: "File ready — ask the LLM about it"
        }
    }

    // Auto-scroll to the latest message / streaming token.
    LaunchedEffect(messages.size, streamingText) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex + 1)
    }

    val inputTag = "ai_chat_input"
    val sendTag = "ai_chat_send"

    Column(Modifier.fillMaxSize()) {
        // ---- Header: session switcher + model status ----
        Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("LLM CHAT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    StatusBadge(
                        when {
                            streaming -> "STREAMING"
                            engine.isModelLoaded -> engine.modelName.take(22)
                            else -> llmSettings.backendMode
                        },
                        if (streaming) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                    )
                    IconButton(
                        action = action(BC.studioClear.copy(id = "btn_ai_chat_sessions", label = "Sessions", icon = Icons.Default.Menu)) { showSessionList = !showSessionList },
                        modifier = Modifier.testTag("ai_chat_sessions_toggle"),
                        contentDescription = "Sessions"
                    )
                    IconButton(
                        action = action(BC.studioClear.copy(id = "btn_ai_chat_new", label = "New chat", icon = Icons.Default.Add)) { vm.newSession() },
                        modifier = Modifier.testTag("ai_chat_new"),
                        contentDescription = "New chat"
                    )
                }
                if (showSessionList && sessions.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        sessions.forEach { s ->
                            FilterChip(
                                selected = s.id == sessionId,
                                onClick = { vm.selectSession(s.id); showSessionList = false },
                                label = { Text(s.title.take(24), style = MaterialTheme.typography.labelSmall) },
                                trailingIcon = {
                                    IconButton(onClick = { vm.deleteSession(s.id) }, modifier = Modifier.size(18.dp)) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(14.dp))
                                    }
                                }
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DropdownMenu(
                        label = "Persona (optional)",
                        selected = personas.firstOrNull { it.id == selectedPersonaId }?.name ?: "None",
                        options = listOf("NONE" to "None") + personas.map { it.id to it.name },
                        onSelected = { key ->
                            selectedPersonaId = if (key == "NONE") null else key
                            vm.setPersona(selectedPersonaId)
                            personas.firstOrNull { it.id == key }?.let { systemPrompt = it.systemPrompt }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (!engine.isModelLoaded) {
                    Text("No GGUF model loaded — chat will use the active API profile (or load a model first).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onOpenModels) { Text("Open Model Library") }
                }
                // ---- LLM knowledge: attach files from the device's storage ----
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SecondaryButton(
                        action(BC.studioOpenModels.copy(id = "btn_chat_pick_file", label = "Add file", icon = Icons.Default.AttachFile)) {
                            runCatching { filePicker.launch(com.aether.controlcenter.ai.PrivateStorageReader.PICKER_MIME_TYPES) }
                        },
                        textOverride = "Add file",
                        modifier = Modifier.testTag("chat_pick_file")
                    )
                    Text(
                        if (storageFiles.value.isEmpty()) "No files attached"
                        else "LLM answers from ${storageFiles.value.size} attached file${if (storageFiles.value.size > 1) "s" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (storageFiles.value.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (storageFiles.value.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        storageFiles.value.forEach { f ->
                            FilterChip(
                                selected = true,
                                onClick = {
                                    storageFiles.value = com.aether.controlcenter.ai.PrivateStorageReader.remove(context, f.uri)
                                },
                                label = { Text(f.name.take(22), style = MaterialTheme.typography.labelSmall) },
                                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Remove file", modifier = Modifier.size(14.dp)) }
                            )
                        }
                    }
                }
                storageError.value?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = if (it.startsWith("File ready")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
                Text(
                    "Chat questions use the LLM priority lane: answered before bot replies. Background work + LLM stay alive when the screen is off.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ---- Message list ----
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (messages.isEmpty() && !streaming) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                        Text("Start a conversation", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Ask anything — the LLM remembers this chat's history on every turn.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages, key = { it.id }) { msg -> ChatBubble(msg) }
                    if (streaming) {
                        item(key = "streaming") {
                            ChatBubble(ChatMessageItem(role = "assistant", content = streamingText.ifBlank { "…" }))
                        }
                    }
                }
            }
        }

        // ---- Composer ----
        Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = { Text(if (storageFiles.value.isEmpty()) "Message the LLM…" else "Ask about the attached file(s)…", style = MaterialTheme.typography.bodySmall) },
                        modifier = Modifier.weight(1f).testTag(inputTag),
                        maxLines = 5,
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                    if (streaming) {
                        DangerButton(action(BC.studioCancel.copy(id = "btn_ai_chat_stop")) { vm.stop() }, textOverride = "Stop")
                    } else {
                        PrimaryButton(
                            action(BC.studioRun.copy(id = sendTag), enabled = input.isNotBlank()) {
                                val text = input
                                input = ""
                                vm.send(text, systemPrompt)
                            },
                            textOverride = "Send"
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.clearCurrent() }, enabled = !streaming) { Text("Clear chat", style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(msg: ChatMessageItem) {
    val isUser = msg.role == "user"
    val bubbleColor = when {
        msg.error -> MaterialTheme.colorScheme.errorContainer
        isUser -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(
                topStart = 14.dp, topEnd = 14.dp,
                bottomStart = if (isUser) 14.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 14.dp
            ),
            modifier = Modifier.widthIn(max = 320.dp).testTag(if (isUser) "ai_chat_user_bubble" else "ai_chat_assistant_bubble")
        ) {
            SelectionContainer {
                Text(
                    msg.content,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = if (msg.error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                        fontFamily = if (isUser) FontFamily.Default else FontFamily.Default
                    )
                )
            }
        }
    }
}
