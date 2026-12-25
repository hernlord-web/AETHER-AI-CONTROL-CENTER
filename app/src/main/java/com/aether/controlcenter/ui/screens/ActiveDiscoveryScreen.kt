package com.aether.controlcenter.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ai.DiscoveryMode
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.ActiveDiscoveryViewModel

@Composable
fun ActiveDiscoveryScreen(vm: ActiveDiscoveryViewModel, onNavigate: (String) -> Unit = {}) {
    val perms by vm.permissions.collectAsState()
    val st by vm.state.collectAsState()
    val subH by vm.subHunterState.collectAsState()
    val ext = LocalExtendedColors.current
    var webChk by remember(perms.granted, perms.allowWebSearch) { mutableStateOf(perms.allowWebSearch) }
    var testChk by remember(perms.granted, perms.allowNetworkTests) { mutableStateOf(perms.allowNetworkTests) }
    var autoChk by remember(perms.granted, perms.autoImportResults) { mutableStateOf(perms.autoImportResults) }

    var mode by remember { mutableStateOf(DiscoveryMode.FREE_AI_API) }
    var hint by remember { mutableStateOf("") }
    var useGguf by remember { mutableStateOf(true) }
    var keyInput by remember { mutableStateOf("") }
    var apiKeys by remember { mutableStateOf(mapOf<String, String>()) }
    var showLogs by remember { mutableStateOf(false) }
    var hasGguf by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) { hasGguf = vm.hasModelsNow() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DashboardCard(title = "User Permissions (Required)") {
                Text("Active Discovery uses an LLM brain (local GGUF or your configured API) to search the web and actively test endpoints. It never runs outside the permissions you explicitly grant.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ToggleSwitch("1. Web Search & Page Fetch", webChk, { webChk = it }, subtitle = "Allow LLM-generated queries and fetching candidate pages")
                ToggleSwitch("2. Endpoint & Node Verification", testChk, { testChk = it }, subtitle = "Allow HTTP chat test requests (16 tokens max) and TCP port reachability checks")
                ToggleSwitch("3. Auto-Import Verified Results (optional)", autoChk, { autoChk = it }, subtitle = "When OFF you review each result and tap Save / Import yourself")
                FlowRowCompact {
                    PrimaryButton(action(BC.huntGrantPerms) { vm.grantPermissions(webChk, testChk, autoChk) }, textOverride = if (perms.granted) "Update Permissions" else "Grant & Enable")
                    if (perms.granted) DangerButton(action(BC.huntRevokePerms) { vm.revokePermissions() }, textOverride = "Revoke All")
                }
                Text(if (perms.granted) "Status: GRANTED (web=${perms.allowWebSearch}, tests=${perms.allowNetworkTests}, autoImport=${perms.autoImportResults})" else "Status: LOCKED — grant permissions above to unlock Active Search", style = MaterialTheme.typography.labelMedium, color = if (perms.granted) ext.success else ext.warning)
            }
        }

        item {
            DashboardCard(title = "Instant Keyless Free AI (No Search Needed)") {
                Text("One-tap verified free OpenAI-compatible endpoint from Pollinations AI — no API key required. Connect VPN first if your network blocks it.", style = MaterialTheme.typography.bodySmall)
                PrimaryButton(action(BC.huntSaveApi.copy(id = "btn_hunt_one_tap_pollinations")) { vm.activateOneTapFreePollinations() }, textOverride = "Activate Keyless Free AI Now")
            }
        }

        item {
            DashboardCard(title = "LLM-Guided Active Search Engine") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mode == DiscoveryMode.FREE_AI_API, onClick = { mode = DiscoveryMode.FREE_AI_API }, label = { Text("Free AI APIs") }, modifier = Modifier.testTag("hunt_mode_api"))
                    FilterChip(selected = mode == DiscoveryMode.V2RAY_SUB, onClick = { mode = DiscoveryMode.V2RAY_SUB }, label = { Text("V2Ray Subscriptions") }, modifier = Modifier.testTag("hunt_mode_sub"))
                }
                OutlinedTextField(
                    value = hint, onValueChange = { hint = it },
                    label = { Text(if (mode == DiscoveryMode.FREE_AI_API) "What kind of free AI API? (optional)" else "Subscription focus / region (optional)") },
                    modifier = Modifier.fillMaxWidth().testTag("hunt_hint_input"), singleLine = true
                )
                ToggleSwitch("Prefer Local GGUF Brain (llama.cpp)", useGguf, { useGguf = it }, subtitle = if (hasGguf) "LLM planner runs on your local GGUF model, falls back to API brain if needed" else "No GGUF model imported yet — tap to open Model Library", enabled = true)
                if (!hasGguf) {
                    SecondaryButton(action(BC.dashOpenModels) { onNavigate("models") }, textOverride = "Import a GGUF Model")
                }
                if (mode == DiscoveryMode.FREE_AI_API) {
                    OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, label = { Text("Optional API key to test with key-requiring free tiers") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    PrimaryButton(action(BC.huntStartFreeApi, enabled = perms.granted && !st.running) { vm.startFreeApiSearch(hint, useGguf, keyInput) }, textOverride = "LLM Search Free AI APIs")
                } else {
                    PrimaryButton(action(BC.huntStartSub, enabled = perms.granted && !st.running) { vm.startSubSearch(hint, useGguf) }, textOverride = "LLM Search V2Ray Subscriptions")
                }
                if (st.running) DangerButton(action(BC.huntCancel) { vm.cancelSearch() }, textOverride = "Stop Search")
            }
        }

        item {
            DashboardCard(title = "Live Engine Status") {
                Text("Phase: ${st.phase}", fontWeight = FontWeight.SemiBold)
                if (st.brainUsed.isNotBlank()) Text("Brain: ${st.brainUsed}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                if (st.summary.isNotBlank()) SelectionContainer { Text(st.summary, style = MaterialTheme.typography.bodyMedium, color = ext.success) }
                TextButton(onClick = { showLogs = !showLogs }, modifier = Modifier.testTag("btn_hunt_logs_toggle")) { Text(if (showLogs) "Hide Engine Log" else "Show Engine Log (${st.logs.size})") }
                if (showLogs) SelectionContainer {
                    Text(st.logs.takeLast(60).joinToString("\n"), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (mode == DiscoveryMode.FREE_AI_API || st.apis.isNotEmpty()) {
            item { Text("Discovered Free AI Endpoints (${st.apis.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 4.dp)) }
            items(st.apis, key = { it.baseUrl + it.model }) { api ->
                DashboardCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(api.baseUrl, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                            Text("model: ${api.model} • ${api.latencyMs}ms", style = MaterialTheme.typography.labelSmall)
                        }
                        StatusBadge(
                            when { api.working && !api.needsKey -> "FREE NO-KEY" ; api.working -> "WORKING" ; api.needsKey -> "KEY REQ" ; else -> "FAILED" },
                            when { api.working && !api.needsKey -> ext.success ; api.working -> MaterialTheme.colorScheme.secondary ; api.needsKey -> ext.warning ; else -> MaterialTheme.colorScheme.onSurfaceVariant }
                        )
                    }
                    if (api.note.isNotBlank()) Text(api.note, style = MaterialTheme.typography.bodySmall, color = if (api.working) ext.success else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (api.needsKey) {
                        OutlinedTextField(
                            value = apiKeys[api.baseUrl].orEmpty(),
                            onValueChange = { k -> apiKeys = apiKeys + (api.baseUrl to k) },
                            label = { Text("Paste API key (stored encrypted)") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(action(BC.huntSaveApi.forItem(api.baseUrl.hashCode().toString()), enabled = !api.needsKey || !apiKeys[api.baseUrl].isNullOrBlank()) { vm.saveApi(api, true, apiKeys[api.baseUrl].orEmpty()) }, textOverride = "Save & Activate")
                        SecondaryButton(action(BC.huntSaveApi.copy(id = "btn_hunt_go_apis_${api.baseUrl.hashCode()}")) { onNavigate("api_providers") }, textOverride = "API Providers")
                    }
                }
            }
        }

        if (mode == DiscoveryMode.V2RAY_SUB || st.feeds.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Verified V2Ray Feeds (${st.feeds.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    SecondaryButton(action(BC.huntImportNodes, enabled = subH.nodes.isNotEmpty()) { vm.importNodes() }, textOverride = "Import Top Nodes")
                }
            }
            items(st.feeds, key = { it.url }) { f ->
                DashboardCard {
                    Text(f.url, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    Text("${f.nodeCount} nodes • ${f.reachableCount} TCP-reachable • median ${f.medianTcpMs}ms", style = MaterialTheme.typography.labelMedium, color = ext.success)
                    Text("Protocols: ${f.protocols.joinToString(", ")} • Source: ${f.source}", style = MaterialTheme.typography.labelSmall)
                    FlowRowCompact {
                        PrimaryButton(action(BC.huntImportFeed.forItem(f.url.hashCode().toString())) { vm.importFeed(f.url, "Found ${f.nodeCount} nodes") }, textOverride = "Import Feed")
                        SecondaryButton(action(BC.huntImportFeed.copy(id = "btn_hunt_open_subs_${f.url.hashCode()}")) { onNavigate("subscriptions") }, textOverride = "Subscriptions")
                    }
                }
            }
        }
    }
}
