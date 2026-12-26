package com.aether.controlcenter.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.data.db.PersonaEntity
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.vm.PersonaViewModel
import com.aether.controlcenter.ui.vm.StudioViewModel
import java.util.UUID

@Composable
fun AiStudioScreen(vm: StudioViewModel, chatVm: com.aether.controlcenter.ui.vm.ChatViewModel? = null, onOpenModels: () -> Unit, onOpenApiProviders: () -> Unit = {}) {
    var studioTab by remember { mutableStateOf(0) }
    if (chatVm != null) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = studioTab == 0, onClick = { studioTab = 0 }, label = { Text("Single Prompt") }, modifier = Modifier.testTag("studio_tab_prompt"))
                FilterChip(selected = studioTab == 1, onClick = { studioTab = 1 }, label = { Text("Chat") }, modifier = Modifier.testTag("studio_tab_chat"))
            }
            if (studioTab == 1) AiChatScreen(chatVm, vm, onOpenModels = onOpenModels)
            else AiStudioPromptTab(vm, onOpenModels, onOpenApiProviders)
        }
    } else {
        AiStudioPromptTab(vm, onOpenModels, onOpenApiProviders)
    }
}

@Composable
private fun AiStudioPromptTab(vm: StudioViewModel, onOpenModels: () -> Unit, onOpenApiProviders: () -> Unit = {}) {
    val models by vm.models.collectAsState()
    val engine by vm.engine.collectAsState()
    val personas by vm.personas.collectAsState()
    val output by vm.output.collectAsState()
    val statusText by vm.statusText.collectAsState()
    val running by vm.running.collectAsState()
    val queueRt by vm.queueRuntime.collectAsState()
    val llmSettings by vm.llmSettings.collectAsState()
    val apiProfiles by vm.apiProfiles.collectAsState()

    var prompt by remember { mutableStateOf("") }
    var systemPrompt by remember { mutableStateOf("") }
    var selectedPersonaId by remember { mutableStateOf<String?>(null) }
    val localContext = androidx.compose.ui.platform.LocalContext.current
    var batteryExempt by remember { mutableStateOf(com.aether.controlcenter.work.BatteryOptimizationHelper.isExempt(localContext)) }
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        batteryExempt = com.aether.controlcenter.work.BatteryOptimizationHelper.isExempt(localContext)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { JevDecisionCard() }
        if (!batteryExempt) {
            item {
                DashboardCard(title = "Background LLM & Battery", headerTrailing = { StatusBadge("ASK", MaterialTheme.colorScheme.tertiary) }) {
                    Text("Allow battery usage so Studio and chat LLM answers keep running when the screen turns off.", style = MaterialTheme.typography.bodySmall)
                    FlowRowCompact {
                        PrimaryButton(action(BC.studioRun.copy(id = "btn_studio_allow_battery", label = "Allow battery usage", icon = Icons.Default.BatteryFull)) {
                            runCatching { batteryLauncher.launch(com.aether.controlcenter.work.BatteryOptimizationHelper.directRequestIntent(localContext)) }
                        }, textOverride = "Allow battery usage")
                        SecondaryButton(action(BC.studioOpenModels.copy(id = "btn_studio_battery_list", label = "Battery list", icon = Icons.Default.BatteryAlert)) {
                            runCatching { batteryLauncher.launch(com.aether.controlcenter.work.BatteryOptimizationHelper.batterySettingsIntent(localContext)) }
                        }, textOverride = "Battery list")
                    }
                }
            }
        }
        item {
            DashboardCard(title = "LLM Backend & Web Search") {
                ChoiceChips(
                    options = listOf("AUTO" to "AUTO", "GGUF" to "Local GGUF", "API" to "Free/Custom API"),
                    selected = llmSettings.backendMode, onSelect = { vm.setBackendMode(it) }
                )
                ToggleSwitch("Web search grounding (LLM searches the web first)", llmSettings.webSearchEnabled, { vm.setWebSearch(it) }, subtitle = "Prefix any prompt with /search to force a search")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("API profiles saved: ${apiProfiles.size}", style = MaterialTheme.typography.bodySmall)
                    SecondaryButton(action(BC.studioOpenModels.copy(id = "btn_studio_open_api")) { onOpenApiProviders() }, textOverride = "API Providers")
                }
            }
        }
        item {
            DashboardCard(title = "Local GGUF Engine", headerTrailing = { StatusBadge(engine.status.name, statusColor(engine.status.name)) }) {
                if (!engine.isModelLoaded) {
                    ErrorState("No model is loaded. Import and load a GGUF model before running inference (tasks fail honestly if no model is loaded).")
                    SecondaryButton(action(BC.studioOpenModels) { onOpenModels() })
                } else {
                    KeyVal("Loaded model", engine.modelName)
                    KeyVal("Inference state", engine.status.name)
                    KeyVal("Session RAM (VmRSS)", "${engine.ramBytes / 1048576} MB")
                    KeyVal("Queue state", if (queueRt.paused) "Paused" else if (queueRt.processingTaskId != null) "Processing task" else "Idle")
                }
            }
        }
        item {
            DashboardCard(title = "Prompt & Persona") {
                DropdownMenu(
                    label = "Persona preset (optional)",
                    selected = personas.firstOrNull { it.id == selectedPersonaId }?.name ?: "None (custom prompt below)",
                    options = listOf("NONE" to "None (custom prompt)") + personas.map { it.id to it.name },
                    onSelected = { key ->
                        selectedPersonaId = if (key == "NONE") null else key
                        val p = personas.firstOrNull { it.id == key }
                        if (p != null) systemPrompt = p.systemPrompt
                    }
                )
                InputField(systemPrompt, { systemPrompt = it }, "System prompt (persona, behavior rules)", singleLine = false, minLines = 2, maxLines = 5)
                InputField(prompt, { prompt = it }, "User prompt / message", singleLine = false, minLines = 4, maxLines = 12)
                FlowRowCompact {
                    PrimaryButton(action(BC.studioRun, enabled = !running, loading = running) { vm.runPrompt(prompt, systemPrompt, selectedPersonaId) })
                    SecondaryButton(action(BC.studioCancel, enabled = running) { vm.cancel() })
                    SecondaryButton(action(BC.studioClear) { vm.clear() })
                }
                Text(statusText + " • All studio runs execute sequentially through the persistent Room queue.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(vm.deviceMemoryLabel(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            DashboardCard(title = "Streaming Output") {
                if (output.isBlank()) EmptyState("Output will stream here", "Generated tokens stream live from the isolated llama.cpp thread while the task record persists in Room.")
                else SelectionContainer {
                    Text(output, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                }
            }
        }
    }
}

@Composable
fun PersonasScreen(vm: PersonaViewModel) {
    val personas by vm.personas.collectAsState()
    val bots by vm.bots.collectAsState()
    val models by vm.models.collectAsState()
    val preview by vm.preview.collectAsState()
    val previewing by vm.previewing.collectAsState()

    var editing by remember { mutableStateOf<PersonaEntity?>(null) }
    var previewTarget by remember { mutableStateOf<PersonaEntity?>(null) }
    var assignTarget by remember { mutableStateOf<PersonaEntity?>(null) }
    var selectedBotId by remember { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "AI Personas", headerTrailing = { StatusBadge("${personas.size} saved", MaterialTheme.colorScheme.primary) }) {
                Text("Personas carry isolated system prompts, tone, language, rules and knowledge permissions. Admin knowledge is OFF by default and never used for public bot replies.", style = MaterialTheme.typography.bodySmall)
                PrimaryButton(action(BC.personaNew) {
                    editing = PersonaEntity(id = UUID.randomUUID().toString(), name = "", systemPrompt = "", tone = "Clear and professional", language = "English")
                })
            }
        }
        items(personas, key = { it.id }) { p ->
            DashboardCard(title = p.name, headerTrailing = { StatusBadge(if (p.isActive) "ACTIVE" else "INACTIVE", statusColor(if (p.isActive) "ACTIVE" else "IDLE")) }) {
                Text(p.description.ifBlank { p.systemPrompt }, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                KeyVal("Tone / language", "${p.tone} • ${p.language}")
                KeyVal("Knowledge access", if (p.allowAdminKnowledge) "Includes admin knowledge (admin only)" else if (p.allowKnowledge) "Standard non-admin knowledge" else "Knowledge disabled")
                FlowRowCompact {
                    PrimaryButton(action(BC.personaActivate.forItem(p.id), enabled = !p.isActive) { vm.activate(p.id) })
                    SecondaryButton(action(BC.personaEdit.forItem(p.id)) { editing = p })
                    SecondaryButton(action(BC.personaDuplicate.forItem(p.id)) { vm.duplicate(p) })
                    SecondaryButton(action(BC.personaPreview.forItem(p.id)) { previewTarget = p })
                    SecondaryButton(action(BC.personaAssign.forItem(p.id)) { assignTarget = p; selectedBotId = bots.firstOrNull()?.id })
                    DangerButton(action(BC.personaDelete.forItem(p.id)) { vm.delete(p) })
                }
            }
        }
    }

    editing?.let { orig ->
        var name by remember { mutableStateOf(orig.name) }
        var desc by remember { mutableStateOf(orig.description) }
        var sys by remember { mutableStateOf(orig.systemPrompt) }
        var traits by remember { mutableStateOf(orig.traits) }
        var tone by remember { mutableStateOf(orig.tone) }
        var lang by remember { mutableStateOf(orig.language) }
        var style by remember { mutableStateOf(orig.responseStyle) }
        var rules by remember { mutableStateOf(orig.behaviorRules) }
        var allowKb by remember { mutableStateOf(orig.allowKnowledge) }
        var allowAdmin by remember { mutableStateOf(orig.allowAdminKnowledge) }
        var modelId by remember { mutableStateOf(orig.modelId ?: "") }

        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (orig.name.isEmpty()) "Create Persona" else "Edit ${orig.name}") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 520.dp)) {
                    item { InputField(name, { name = it }, "Name") }
                    item { InputField(desc, { desc = it }, "Description") }
                    item { InputField(sys, { sys = it }, "System prompt", singleLine = false, minLines = 3, maxLines = 6) }
                    item { InputField(traits, { traits = it }, "Personality traits") }
                    item { InputField(tone, { tone = it }, "Tone") }
                    item { InputField(lang, { lang = it }, "Language") }
                    item { InputField(style, { style = it }, "Response style") }
                    item { InputField(rules, { rules = it }, "Behavior rules", singleLine = false, minLines = 2, maxLines = 4) }
                    item { InputField(modelId, { modelId = it }, "Associated model ID (optional)") }
                    item { ToggleSwitch("Allow knowledge retrieval", allowKb, { allowKb = it }) }
                    item { ToggleSwitch("Allow admin knowledge (admin-only contexts)", allowAdmin, { allowAdmin = it }, subtitle = "Public bot conversations still never receive admin chunks") }
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.personaSave, enabled = name.isNotBlank() && sys.isNotBlank()) {
                    vm.save(orig.copy(name = name, description = desc, systemPrompt = sys, traits = traits, tone = tone, language = lang, responseStyle = style, behaviorRules = rules, allowKnowledge = allowKb, allowAdminKnowledge = allowAdmin, modelId = modelId.ifBlank { null }))
                    editing = null
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { editing = null }) }
        )
    }

    previewTarget?.let { p ->
        var sample by remember { mutableStateOf("Hello! Tell me briefly who you are and how you can help.") }
        AlertDialog(onDismissRequest = { previewTarget = null }, title = { Text("Preview: ${p.name}") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InputField(sample, { sample = it }, "Sample user message")
                SecondaryButton(action(BC.personaPreview.forItem("dialog" + p.id.take(4)), loading = previewing) { vm.preview(p, sample) })
                SelectionContainer { Text(if (preview.isBlank()) "Press Preview to run local inference" else preview, style = MaterialTheme.typography.bodySmall) }
            }
        }, confirmButton = { SecondaryButton(action(BC.dialogCancel) { previewTarget = null }, textOverride = "Close") })
    }

    assignTarget?.let { p ->
        AlertDialog(onDismissRequest = { assignTarget = null }, title = { Text("Assign ${p.name} to Bot") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bots.isEmpty()) Text("Add a bot first in Bot Manager.")
                else DropdownMenu("Bot", bots.firstOrNull { it.id == selectedBotId }?.name ?: bots.first().name, bots.map { it.id to "${it.name} (${it.platform})" }, { selectedBotId = it })
            }
        }, confirmButton = { PrimaryButton(action(BC.personaAssign, enabled = selectedBotId != null) { selectedBotId?.let { vm.assign(p.id, it) }; assignTarget = null }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { assignTarget = null }) })
    }
}
