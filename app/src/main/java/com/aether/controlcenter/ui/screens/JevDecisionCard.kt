package com.aether.controlcenter.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.AetherApplication
import com.aether.controlcenter.ai.DecisionResult
import com.aether.controlcenter.ai.DecisionSettings
import com.aether.controlcenter.ai.DecisionTask
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import kotlinx.coroutines.launch

@Composable
fun JevDecisionCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as? AetherApplication
    val graph = app?.graph
    val ext = LocalExtendedColors.current

    var task by remember { mutableStateOf(DecisionTask.COMMENT_OR_REQUEST) }
    var text by remember { mutableStateOf("Can you please fix the VPN button and add Qwen GGUF support? Thanks!") }
    var result by remember { mutableStateOf<DecisionResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var autoTriage by remember { mutableStateOf(DecisionSettings.autoTriageEnabled(context)) }
    var headJson by remember { mutableStateOf("") }
    var headOpen by remember { mutableStateOf(false) }

    DashboardCard(title = "JEV Decision Model • Comment & Request Processing") {
        Text(
            "Constrained logit-scoring decision head (JEV style) runs on your local GGUF model to classify, route and prioritize messages before the LLM replies. Works with Qwen, SmolLM2, Unsloth and optional decision_head.json biases.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ChoiceChips(
            options = DecisionTask.entries.map { it.key to it.title },
            selected = task.key,
            onSelect = { k -> task = DecisionTask.entries.first { it.key == k } }
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Comment or incoming request") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRowCompact {
            PrimaryButton(action(BC.modelStartEngine.copy(id = "btn_jev_decide"), enabled = !busy && graph != null, loading = busy) {
                graph ?: return@action
                busy = true
                scope.launch {
                    runCatching {
                        val spec = headJson.takeIf { it.isNotBlank() }?.let { DecisionHeadSpecParser.parse(it) }
                        graph.decisionEngine.decide(text, task, head = spec)
                    }.onSuccess { result = it }.onFailure { result = DecisionResult("ERROR", 0f, emptyMap(), 0L, it.message ?: "failed", "none") }
                    busy = false
                }
            }, textOverride = "Run Decision")
            SecondaryButton(action(BC.modelStartEngine.copy(id = "btn_jev_load_model"), enabled = !busy && graph != null) {
                graph ?: return@action
                busy = true
                scope.launch {
                    graph.modelManager.downloadDefaultModel { }.onSuccess {
                        graph.modelManager.load(it.id)
                    }
                    busy = false
                }
            }, textOverride = "Download Tiny LLM & Load")
        }
        ToggleSwitch(
            label = "Auto-triage incoming bot comments & requests (JEV)",
            checked = autoTriage,
            onCheckedChange = { autoTriage = it; DecisionSettings.setAutoTriageEnabled(context, it) },
            subtitle = "Spam is skipped automatically; requests and questions get priority and tailored prompts."
        )
        TextButton(onClick = { headOpen = !headOpen }) { Text(if (headOpen) "Hide decision_head.json" else "Custom decision_head.json (optional)") }
        if (headOpen) {
            OutlinedTextField(
                value = headJson,
                onValueChange = { headJson = it },
                label = { Text("{\"labels\":[...],\"bias\":{\"SPAM\":-0.5}}") },
                minLines = 2, maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
        }
        result?.let { r ->
            Text("Decision: ${r.label}  •  Confidence ${(r.confidence * 100).toInt()}%", fontWeight = FontWeight.Bold, color = ext.success)
            Text("Engine: ${r.method} • Model: ${r.modelName} • ${r.latencyMs} ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            r.scores.entries.sortedByDescending { it.value }.forEach { (label, p) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(92.dp))
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(36.dp))
                }
            }
        }
    }
}

private object DecisionHeadSpecParser {
    fun parse(s: String) = com.aether.controlcenter.ai.DecisionHeadSpec.parse(s)
}
