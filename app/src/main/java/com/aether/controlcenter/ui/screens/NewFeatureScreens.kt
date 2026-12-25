package com.aether.controlcenter.ui.screens

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------- API Providers & Web Search ----------------

@Composable
fun ApiProvidersScreen(vm: ApiProvidersViewModel, onNavigate: (String) -> Unit) {
    val profiles by vm.profiles.collectAsState()
    val settings by vm.llmSettings.collectAsState()
    val busyId by vm.busyId.collectAsState()
    var editProfile by remember { mutableStateOf<ApiProfileEntity?>(null) }
    var showAdd by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard("LLM Backend & Web Search") {
                Text("Choose where prompts run: local GGUF model on device, your Free/Custom API, or AUTO (uses loaded GGUF, else active API, and auto-loads a GGUF when available).", style = MaterialTheme.typography.bodySmall)
                ChoiceChips(
                    options = listOf("AUTO" to "Auto (Smart)", "GGUF" to "Local GGUF", "API" to "Free / Custom API"),
                    selected = settings.backendMode, onSelect = { vm.setBackend(it) }
                )
                ToggleSwitch("Enable web search grounding for prompts & bot replies", settings.webSearchEnabled, { vm.setWebSearch(it) }, subtitle = "Uses DuckDuckGo / Bing / Wikipedia with charset-safe decoding (Persian, Arabic, etc.) and injects cited sources")
                Text("Tip: Any prompt or bot message starting with /search <query> automatically searches the web regardless of the toggle.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("API Profiles (${profiles.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                PrimaryButton(action(BC.apiAddProfile) { editProfile = null; showAdd = true }, textOverride = "Add API")
            }
        }
        if (profiles.isEmpty()) {
            item {
                EmptyState("No API providers yet", "Add a free OpenRouter / Groq / Gemini API key, or point to an Ollama server. Keys are encrypted in Android Keystore.")
            }
        }
        items(profiles, key = { it.id }) { p ->
            DashboardCard(
                title = p.name,
                headerTrailing = { StatusBadge(if (p.isActive) "ACTIVE" else p.provider, if (p.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
            ) {
                Text("${p.baseUrl}\nModel: ${p.model} • maxTokens=${p.maxTokens} • temp=${p.temperature}", style = MaterialTheme.typography.bodySmall)
                Text("API key: ${if (p.apiKeyCipher.isBlank()) "none (local Ollama or public)" else "•••••••• (encrypted)"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRowCompact {
                    if (!p.isActive) SecondaryButton(action(BC.apiActivateProfile.forItem(p.id)) { vm.setActive(p.id) }, textOverride = "Set Active")
                    SecondaryButton(action(BC.apiTestProfile.forItem(p.id), loading = busyId == p.id) { vm.test(p) })
                    SecondaryButton(action(BC.botEdit.forItem(p.id)) { editProfile = p; showAdd = true }, textOverride = "Edit")
                    DangerButton(action(BC.apiDeleteProfile.forItem(p.id)) { vm.delete(p) }, textOverride = "Delete")
                }
            }
        }
    }

    if (showAdd) {
        val ep = editProfile
        var presetIdx by remember { mutableStateOf(-1) }
        var name by remember { mutableStateOf(ep?.name ?: "") }
        var provider by remember { mutableStateOf(ep?.provider ?: "OPENAI") }
        var baseUrl by remember { mutableStateOf(ep?.baseUrl ?: "") }
        var model by remember { mutableStateOf(ep?.model ?: "") }
        var apiKey by remember { mutableStateOf("") }
        var maxTokens by remember { mutableStateOf((ep?.maxTokens ?: 1024).toString()) }
        var temp by remember { mutableStateOf((ep?.temperature ?: 0.7f).toString()) }
        var makeActive by remember { mutableStateOf(ep?.isActive ?: (profiles.isEmpty())) }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(if (ep == null) "Add Free / Custom API" else "Edit ${ep.name}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        DropdownMenu(
                            label = "Quick Preset",
                            selected = if (presetIdx >= 0) ApiProvidersViewModel.PRESETS[presetIdx].first else "Choose a preset (fills URL & model)…",
                            options = ApiProvidersViewModel.PRESETS.mapIndexed { i, p -> i.toString() to p.first },
                            onSelected = { key ->
                            val i = key.toIntOrNull() ?: return@DropdownMenu
                            presetIdx = i
                            val (pname, url, prov) = ApiProvidersViewModel.PRESETS[i]
                            baseUrl = url; provider = prov
                            if (name.isBlank()) name = pname.substringBefore(" (")
                            model = when (i) {
                                0 -> "openrouter/auto"
                                1 -> "llama-3.3-70b-versatile"
                                2 -> "gemini-2.0-flash"
                                3 -> "llama3.1"
                                else -> "gpt-4o-mini"
                            }
                        })
                    }
                    item { ChoiceChips(listOf("OPENAI" to "OpenAI Compatible", "OLLAMA" to "Ollama Native"), provider, { provider = it }) }
                    item { InputField(name, { name = it }, "Profile name") }
                    item { InputField(baseUrl, { baseUrl = it }, "Base URL (e.g. https://openrouter.ai/api/v1)") }
                    item { InputField(model, { model = it }, "Model ID (e.g. openrouter/auto or model:free)") }
                    item { InputField(apiKey, { apiKey = it }, if (ep != null) "API Key (leave blank to keep saved key)" else "API Key (optional for Ollama)", visualTransformation = PasswordVisualTransformation()) }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) { InputField(maxTokens, { maxTokens = it.filter { c -> c.isDigit() } }, "Max tokens") }
                            Box(Modifier.weight(1f)) { InputField(temp, { temp = it }, "Temperature") }
                        }
                    }
                    item { ToggleSwitch("Make this the active API profile", makeActive, { makeActive = it }) }
                }
            },
            confirmButton = {
                PrimaryButton(
                    action(BC.apiSaveProfile, enabled = name.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()) {
                        vm.saveProfile(ep, name, provider, baseUrl, model, apiKey, maxTokens.toIntOrNull() ?: 1024, temp.toFloatOrNull() ?: 0.7f, makeActive) { showAdd = false }
                    }
                )
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { showAdd = false }) }
        )
    }
}

// ---------------- References & Proactive ----------------

@Composable
fun ReferencesProactiveScreen(vm: ReferencesProactiveViewModel) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val sources by vm.sources.collectAsState()
    val rules by vm.rules.collectAsState()
    val bots by vm.bots.collectAsState()
    val personas by vm.personas.collectAsState()
    val busyId by vm.busyId.collectAsState()
    val resultDialog by vm.resultDialog.collectAsState()
    val ext = LocalExtendedColors.current

    var showAddSource by remember { mutableStateOf(false) }
    var showAddRule by remember { mutableStateOf(false) }
    var editRule by remember { mutableStateOf<ProactiveRuleEntity?>(null) }

    resultDialog?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.dismissResult() },
            title = { Text("Result") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { SelectionContainer { Text(msg, style = MaterialTheme.typography.bodySmall) } } },
            confirmButton = { TextButton(onClick = { vm.dismissResult() }) { Text("Close") } }
        )
    }

    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Reference Sources (${sources.size})") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Proactive Rules (${rules.size})") })
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selectedTab == 0) {
                item {
                    DashboardCard("How Reference Knowledge Works") {
                        Text("Reference accounts (@handles on X, or RSS/Atom feeds like Telegram channels' public RSS, blogs, news sites) are synced into your Knowledge Base for AI retrieval. Optional auto-post rewrites each item with your LLM and posts to your target Telegram/Discord channel or X account — Telegram posting is blocked automatically unless your bot is verified as channel admin.", style = MaterialTheme.typography.bodySmall)
                        PrimaryButton(action(BC.refAddSource) { showAddSource = true })
                    }
                }
                if (sources.isEmpty()) item { EmptyState("No reference sources yet", "Add @handles (requires a configured TWITTER bot) or RSS/Atom feed URLs.") }
                items(sources, key = { it.id }) { s ->
                    DashboardCard(
                        title = "${s.label} (${if (s.handle.isNotBlank()) "@${s.handle}" else "RSS"})",
                        headerTrailing = { StatusBadge(s.lastStatus, if (s.lastStatus == "OK" || s.lastStatus == "IDLE") ext.success else if (s.lastStatus == "ERROR" || s.lastStatus == "NOT_ADMIN") MaterialTheme.colorScheme.error else ext.warning) }
                    ) {
                        if (s.feedUrl.isNotBlank()) Text("Feed: ${s.feedUrl}", style = MaterialTheme.typography.labelSmall)
                        KeyValueLine("Interval / max items", "${s.intervalMinutes} min • up to ${s.maxItemsPerRun}/run • collected ${s.postsCollected}")
                        KeyValueLine("Auto-post", if (s.autoPostEnabled) "ON → bot ${bots.firstOrNull { it.id == s.targetBotId }?.name ?: s.targetBotId ?: "?"} → ${s.targetChannelId.ifBlank { "(X feed)" }}" else "OFF (knowledge only)")
                        KeyValueLine("LLM rewrite", if (s.llmRewrite) "Enabled" else "Direct repost")
                        if (s.lastSyncAt != null) KeyValueLine("Last sync", SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(s.lastSyncAt)))
                        s.lastError?.let { err ->
                            Surface(color = if (s.lastStatus == "NOT_ADMIN") MaterialTheme.colorScheme.error.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                                Text(err, color = if (s.lastStatus == "NOT_ADMIN") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                            }
                        }
                        ToggleSwitch("Source enabled (synced every 15 min background check when due)", s.enabled, { vm.toggleSource(s) })
                        FlowRowCompact {
                            PrimaryButton(action(BC.refSyncNow.forItem(s.id), enabled = busyId == null, loading = busyId == s.id) { vm.syncSource(s.id) }, textOverride = "Sync Now")
                            if (s.autoPostEnabled && s.targetBotId != null && s.targetChannelId.isNotBlank()) {
                                SecondaryButton(action(BC.botTest.forItem("adm_${s.id}")) { vm.adminCheck(s.targetBotId, s.targetChannelId) }, textOverride = "Verify Admin")
                            }
                            DangerButton(action(BC.refDeleteSource.forItem(s.id)) { vm.deleteSource(s) }, textOverride = "Delete")
                        }
                    }
                }
            } else {
                item {
                    DashboardCard("Proactive AI Posting") {
                        Text("Creates original posts on a schedule from your chosen topic + reference accounts. With 'Require approval' ON, drafts land in Queue Management → Waiting Approval instead of auto-publishing. Telegram channel posts verify bot admin rights before sending.", style = MaterialTheme.typography.bodySmall)
                        PrimaryButton(action(BC.proSaveRule) { editRule = null; showAddRule = true })
                    }
                }
                if (rules.isEmpty()) item { EmptyState("No proactive rules yet", "Create a rule to generate and post on a schedule using your LLM and reference sources.") }
                items(rules, key = { it.id }) { r ->
                    DashboardCard(
                        title = r.name,
                        headerTrailing = { StatusBadge(r.lastStatus, if (r.lastStatus == "POSTED") ext.success else if (r.lastStatus == "ERROR") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
                    ) {
                        KeyValueLine("Action / Bot", "${r.actionType} • ${bots.firstOrNull { it.id == r.botId }?.name ?: r.botId}")
                        KeyValueLine("Target", r.targetId.ifBlank { "(bot default)" })
                        Text("Topic: ${r.topic}", style = MaterialTheme.typography.bodySmall)
                        if (r.referenceHandles.isNotBlank()) Text("References: ${r.referenceHandles}", style = MaterialTheme.typography.labelSmall)
                        KeyValueLine("Schedule", "Every ${r.intervalMinutes} min • runs: ${r.runsCount} • ${if (r.requireApproval) "Approval required" else "Direct publish"}")
                        r.lastError?.let { ErrorState(it) }
                        r.lastResult?.let { Text("Last: ${it.take(220)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        ToggleSwitch("Rule enabled", r.enabled, { vm.toggleRule(r) })
                        FlowRowCompact {
                            PrimaryButton(action(BC.proRunNow.forItem(r.id), enabled = busyId == null, loading = busyId == r.id) { vm.runRuleNow(r.id) }, textOverride = "Run Now")
                            SecondaryButton(action(BC.botEdit.forItem("pro_${r.id}")) { editRule = r; showAddRule = true }, textOverride = "Edit")
                            DangerButton(action(BC.proDeleteRule.forItem(r.id)) { vm.deleteRule(r) }, textOverride = "Delete")
                        }
                    }
                }
            }
        }
    }

    if (showAddSource) {
        var handleOrFeed by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        var feedUrl by remember { mutableStateOf("") }
        var interval by remember { mutableStateOf("60") }
        var maxItems by remember { mutableStateOf("3") }
        var autoPost by remember { mutableStateOf(false) }
        var targetBotId by remember { mutableStateOf(bots.firstOrNull { it.platform in setOf("TELEGRAM", "DISCORD", "TWITTER") }?.id ?: "") }
        var targetChannel by remember { mutableStateOf(bots.firstOrNull { it.id == targetBotId }?.defaultTargetId ?: "") }
        var llmRewrite by remember { mutableStateOf(true) }
        var personaId by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddSource = false },
            title = { Text("Add Reference Source") },
            text = {
                LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { InputField(handleOrFeed, { handleOrFeed = it }, "@Xhandle (e.g. @SpaceX) or RSS URL") }
                    item { InputField(label, { label = it }, "Label (optional)") }
                    item { InputField(feedUrl, { feedUrl = it }, "Explicit RSS/Atom URL (optional override)") }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) { InputField(interval, { interval = it.filter { c -> c.isDigit() } }, "Interval (min)") }
                            Box(Modifier.weight(1f)) { InputField(maxItems, { maxItems = it.filter { c -> c.isDigit() } }, "Max items/run") }
                        }
                    }
                    item { ToggleSwitch("Auto-post new items to my channel / X", autoPost, { autoPost = it }) }
                    item {
                        val botOpts = bots.filter { it.platform in setOf("TELEGRAM", "DISCORD", "TWITTER") }.map { it.id to "${it.name} (${it.platform})" }
                        DropdownMenu("Target publishing bot", botOpts.firstOrNull { it.first == targetBotId }?.second ?: "Choose bot…", botOpts, onSelected = { id ->
                            targetBotId = id
                            bots.firstOrNull { b -> b.id == id }?.defaultTargetId?.let { if (targetChannel.isBlank()) targetChannel = it }
                        })
                    }
                    item { InputField(targetChannel, { targetChannel = it }, "Target Telegram channel (@name or -100… ID) / Discord channel ID") }
                    item { ToggleSwitch("Rewrite with LLM before posting", llmRewrite, { llmRewrite = it }) }
                    item {
                        DropdownMenu("Persona for rewrite", personas.firstOrNull { it.id == personaId }?.name ?: "Default persona", listOf("" to "Default persona") + personas.map { it.id to it.name }, onSelected = { personaId = it })
                    }
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.refAddSource.copy(id = "btn_ref_dialog_save"), enabled = (handleOrFeed.isNotBlank() || feedUrl.isNotBlank()) && busyId == null, loading = busyId == "add_source") {
                    vm.addSource(handleOrFeed, label, feedUrl, interval.toIntOrNull() ?: 60, maxItems.toIntOrNull() ?: 3, autoPost, targetBotId.ifBlank { null }, targetChannel, llmRewrite, personaId.ifBlank { null }) { showAddSource = false }
                }, textOverride = "Save Source")
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { showAddSource = false }) }
        )
    }

    if (showAddRule) {
        val er = editRule
        var name by remember { mutableStateOf(er?.name ?: "") }
        var actionType by remember { mutableStateOf(er?.actionType ?: "TELEGRAM_POST") }
        var botId by remember { mutableStateOf(er?.botId ?: "") }
        var targetId by remember { mutableStateOf(er?.targetId ?: "") }
        var topic by remember { mutableStateOf(er?.topic ?: "") }
        var refHandles by remember { mutableStateOf(er?.referenceHandles ?: "") }
        var interval by remember { mutableStateOf((er?.intervalMinutes ?: 60).toString()) }
        var reqApproval by remember { mutableStateOf(er?.requireApproval ?: true) }
        var personaId by remember { mutableStateOf(er?.personaId ?: "") }
        val wantedPlatform = when (actionType) { "X_POST" -> "TWITTER"; "TELEGRAM_POST" -> "TELEGRAM"; else -> "DISCORD" }
        val matchingBots = bots.filter { it.platform == wantedPlatform }

        AlertDialog(
            onDismissRequest = { showAddRule = false },
            title = { Text(if (er == null) "New Proactive Rule" else "Edit Rule") },
            text = {
                LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { InputField(name, { name = it }, "Rule name") }
                    item { ChoiceChips(listOf("TELEGRAM_POST" to "Telegram", "DISCORD_POST" to "Discord", "X_POST" to "X Post"), actionType, { newType -> actionType = newType; val wb = when (newType) { "X_POST" -> "TWITTER"; "TELEGRAM_POST" -> "TELEGRAM"; else -> "DISCORD" }; botId = bots.firstOrNull { it.platform == wb }?.id ?: "" }) }
                    item {
                        DropdownMenu("Bot ($wantedPlatform)", matchingBots.firstOrNull { it.id == botId }?.name ?: "Choose bot…", matchingBots.map { it.id to it.name }, onSelected = { botId = it })
                    }
                    item { InputField(targetId, { targetId = it }, "Target chat/channel ID (or @channel for Telegram)") }
                    item { InputField(topic, { topic = it }, "Topic to post about", singleLine = false, minLines = 2) }
                    item { InputField(refHandles, { refHandles = it }, "Reference @handles (comma separated, optional)") }
                    item { InputField(interval, { interval = it.filter { c -> c.isDigit() } }, "Interval minutes (min 5)") }
                    item { ToggleSwitch("Require manual approval in Queue before posting", reqApproval, { reqApproval = it }) }
                    item { DropdownMenu("Persona", personas.firstOrNull { it.id == personaId }?.name ?: "Default persona", listOf("" to "Default persona") + personas.map { it.id to it.name }, onSelected = { personaId = it }) }
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.proSaveRule.copy(id = "btn_pro_dialog_save"), enabled = name.isNotBlank() && topic.isNotBlank() && botId.isNotBlank()) {
                    vm.saveRule(er, name, actionType, botId, targetId, topic, refHandles, interval.toIntOrNull() ?: 60, reqApproval, personaId.ifBlank { null }) { showAddRule = false }
                }, textOverride = "Save Rule")
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { showAddRule = false }) }
        )
    }
}

// ---------------- Terminal & Workspace ----------------

@Composable
fun TerminalScreen(vm: TerminalWorkspaceViewModel) {
    val transcript by vm.transcript.collectAsState()
    val running by vm.running.collectAsState()
    val cwd by vm.cwd.collectAsState()
    var input by remember { mutableStateOf("") }
    var aiPrompt by remember { mutableStateOf("") }
    var showAiDialog by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    LaunchedEffect(transcript.length) { scrollState.animateScrollTo(scrollState.maxValue) }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().weight(1f)) {
            SelectionContainer {
                Text(
                    transcript,
                    modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(10.dp),
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Text("cwd: $cwd", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("pwd", "ls -la", "ls /system/bin | head -30", "uname -a", "df -h", "date", "cat /proc/meminfo | head -5").forEach { chip ->
                AssistChip(onClick = { if (!running) vm.runCommand(chip) }, label = { Text(chip, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall) })
            }
        }
        OutlinedTextField(
            value = input, onValueChange = { input = it },
            label = { Text("Shell command (e.g. echo hello > note.txt)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(onClick = {
                    val c = input; input = ""
                    vm.runCommand(c)
                }, enabled = input.isNotBlank() && !running) { Text("Run") }
            }
        )
        FlowRowCompact {
            PrimaryButton(action(BC.termRun, enabled = !running && input.isNotBlank(), loading = running) { val c = input; input = ""; vm.runCommand(c) })
            SecondaryButton(action(BC.termCancel, enabled = running) { vm.cancelCommand() })
            SecondaryButton(action(BC.termClear) { vm.clearTerminal() }, textOverride = "Clear")
            SecondaryButton(action(BC.termAiWrite) { showAiDialog = true })
        }
        Spacer(Modifier.height(2.dp))
    }

    if (showAiDialog) {
        AlertDialog(
            onDismissRequest = { if (!running) showAiDialog = false },
            title = { Text("AI Shell Command Writer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Describe what you want to do. AI proposes a command into the input box so you review it before running.", style = MaterialTheme.typography.bodySmall)
                    InputField(aiPrompt, { aiPrompt = it }, "e.g. list all text files in workspace", singleLine = false)
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.termAiWrite.copy(id = "btn_term_ai_confirm"), enabled = aiPrompt.isNotBlank() && !running, loading = running) {
                    vm.askAiForCommand(aiPrompt) { suggested -> input = suggested }
                    showAiDialog = false
                }, textOverride = "Generate Command")
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel, enabled = !running) { showAiDialog = false }) }
        )
    }
}

@Composable
fun WorkspaceScreen(vm: TerminalWorkspaceViewModel) {
    val files by vm.files.collectAsState()
    val currentDir by vm.currentDir.collectAsState()
    val context = LocalContext.current
    var showNewFolder by remember { mutableStateOf(false) }
    var showNewFile by remember { mutableStateOf(false) }
    var folderName by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var openFile by remember { mutableStateOf<Pair<String, String>?>(null) } // relPath to content
    var editorText by remember { mutableStateOf("") }

    LaunchedEffect(currentDir) { vm.refreshFiles() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            DashboardCard("Workspace Filesystem") {
                Text("/workspace/${if (currentDir.isNotBlank()) "/$currentDir" else ""}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(vm.summaryText.value, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRowCompact {
                    SecondaryButton(action(BC.wsUp, enabled = currentDir.isNotBlank()) { vm.goUp() }, textOverride = "Up")
                    SecondaryButton(action(BC.wsNewFolder) { folderName = ""; showNewFolder = true })
                    PrimaryButton(action(BC.wsNewFile) { fileName = ""; showNewFile = true })
                    SecondaryButton(action(BC.wsUp.copy(id = "btn_ws_refresh_files", label = "Refresh", icon = androidx.compose.material.icons.Icons.Filled.Refresh)) { vm.refreshFiles() }, textOverride = "Refresh")
                }
            }
        }
        if (files.isEmpty()) item { EmptyState("Folder is empty", "Create a text/markdown/code file here, or generate files via Terminal (files also appear in Knowledge imports).") }
        items(files, key = { it.relPath }) { item ->
            DashboardCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (item.isDir) "📁 " else "📄 ") + item.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("${item.sizeBytes} bytes • ${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(item.modifiedAt))}", style = MaterialTheme.typography.labelSmall)
                    }
                    if (!item.isDir) {
                        SecondaryButton(action(BC.wsSaveFile.forItem("open_${item.relPath}")) {
                            val txt = vm.readFile(item.relPath)
                            if (txt != null) { openFile = item.relPath to txt; editorText = txt }
                        }, textOverride = "Open")
                        Spacer(Modifier.width(6.dp))
                    }
                    DangerButton(action(BC.wsDeleteFile.forItem(item.relPath)) { vm.deleteItem(item) }, textOverride = "Del")
                }
                if (item.isDir) {
                    SecondaryButton(action(BC.wsUp.forItem("enter_${item.relPath}")) { vm.openFolder(item.relPath) }, textOverride = "Open Folder")
                }
            }
        }
    }

    if (showNewFolder) {
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            title = { Text("New Folder") },
            text = { InputField(folderName, { folderName = it }, "Folder name") },
            confirmButton = { PrimaryButton(action(BC.wsNewFolder.copy(id = "btn_ws_mkdir_ok"), enabled = folderName.isNotBlank()) { vm.createFolder(folderName); showNewFolder = false }) },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { showNewFolder = false }) }
        )
    }
    if (showNewFile) {
        AlertDialog(
            onDismissRequest = { showNewFile = false },
            title = { Text("New File") },
            text = { InputField(fileName, { fileName = it }, "File name (e.g. notes.md, script.sh)") },
            confirmButton = {
                PrimaryButton(action(BC.wsNewFile.copy(id = "btn_ws_touch_ok"), enabled = fileName.isNotBlank()) {
                    vm.createFile(fileName)?.let { rel ->
                        openFile = rel to ""; editorText = ""
                    }
                    showNewFile = false
                }, textOverride = "Create & Edit")
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { showNewFile = false }) }
        )
    }
    openFile?.let { (rel, _) ->
        AlertDialog(
            onDismissRequest = { openFile = null },
            title = { Text(rel, style = MaterialTheme.typography.titleSmall) },
            text = {
                OutlinedTextField(
                    value = editorText, onValueChange = { editorText = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 420.dp),
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace)
                )
            },
            confirmButton = {
                PrimaryButton(action(BC.wsSaveFile.copy(id = "btn_ws_editor_save")) { vm.saveFile(rel, editorText); openFile = null })
            },
            dismissButton = {
                FlowRowCompact {
                    SecondaryButton(action(BC.wsShareFile.copy(id = "btn_ws_editor_share")) {
                        runCatching {
                            val f = vm.workspace.safeFile(rel)
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "*/*"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "Share $rel"))
                        }
                    }, textOverride = "Share")
                    SecondaryButton(action(BC.dialogCancel) { openFile = null })
                }
            }
        )
    }
}

@Composable
private fun KeyValueLine(k: String, v: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$k:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(0.38f))
        Text(v, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.62f))
    }
}


