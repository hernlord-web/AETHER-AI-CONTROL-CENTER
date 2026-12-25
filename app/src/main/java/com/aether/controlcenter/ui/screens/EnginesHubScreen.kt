package com.aether.controlcenter.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.vm.EnginesHubViewModel
import com.aether.controlcenter.ui.vm.HubEngineEntry

@Composable
fun EnginesHubScreen(vm: EnginesHubViewModel, onNavigate: (String) -> Unit) {
    val query by vm.query.collectAsState()
    val category by vm.category.collectAsState()
    val output by vm.actionOutput.collectAsState()
    val busyKey by vm.busyKey.collectAsState()
    val entries = vm.filtered()

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { vm.setQuery(it) },
            label = { Text("Search engines by name or function…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("engines_hub_search")
        )
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            vm.categories.forEach { c ->
                FilterChip(selected = category == c, onClick = { vm.setCategory(c) }, label = { Text(c) }, modifier = Modifier.testTag("hub_cat_$c"))
            }
        }
        Text("${entries.size} dedicated engines • every function runs its own engine class", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp))

        if (output != null) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Column(Modifier.padding(10.dp)) {
                    Text(output.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    Row {
                        if (vm.crashEngine.lastReport() != null) TextButton(onClick = { vm.clearLastCrash() }) { Text("Clear Crash Log") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { vm.dismissOutput() }) { Text("Dismiss") }
                    }
                }
            }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(entries, key = { it.key }) { e ->
                DashboardCard(title = e.name, headerTrailing = { StatusBadge(e.statusProvider().take(22), MaterialTheme.colorScheme.secondary) }) {
                    Text(e.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (e.actionLabel != null) {
                            Button(
                                onClick = { vm.runAction(e) },
                                enabled = busyKey == null,
                                modifier = Modifier.testTag("hub_run_${e.key}")
                            ) { Text(if (busyKey == e.key) "Running…" else e.actionLabel, style = MaterialTheme.typography.labelMedium) }
                        }
                        OutlinedButton(
                            onClick = { onNavigate(e.route) },
                            modifier = Modifier.testTag("hub_open_${e.key}")
                        ) { Text("Open", style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
    }
}
