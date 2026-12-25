package com.aether.controlcenter.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aether.controlcenter.ui.ActionBus
import com.aether.controlcenter.ui.ActionSpec
import com.aether.controlcenter.ui.ButtonContract
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.theme.LocalLiquidGlass
import com.aether.controlcenter.ui.theme.liquidGlass
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.aether.controlcenter.ui.theme.rememberJellyButton
import androidx.compose.material3.Button as M3Button
import androidx.compose.material3.OutlinedButton as M3OutlinedButton
import androidx.compose.material3.IconButton as M3IconButton

@Composable
fun PrimaryButton(action: ActionSpec, modifier: Modifier = Modifier, textOverride: String? = null) {
    val (jellyMod, jSource) = rememberJellyButton(enabled = action.enabled && !action.loading)
    M3Button(
        onClick = { action.invoke() },
        enabled = action.enabled && !action.loading,
        interactionSource = jSource,
        modifier = modifier.then(jellyMod).liquidGlass(14.dp, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary, interactive = true).testTag(action.contract.id),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = if (LocalLiquidGlass.current.enabled) 0.82f else 1f)),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
    ) {
        if (action.loading) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(8.dp))
        } else {
            Icon(action.contract.icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(textOverride ?: action.contract.label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun SecondaryButton(action: ActionSpec, modifier: Modifier = Modifier, textOverride: String? = null) {
    val (jellyMod, jSource) = rememberJellyButton(enabled = action.enabled && !action.loading)
    M3OutlinedButton(
        onClick = { action.invoke() },
        enabled = action.enabled && !action.loading,
        interactionSource = jSource,
        modifier = modifier.then(jellyMod).liquidGlass(14.dp, MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.secondary, interactive = true).testTag(action.contract.id),
        shape = RoundedCornerShape(14.dp),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (LocalLiquidGlass.current.enabled) 0.36f else 1f)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
    ) {
        if (action.loading) {
            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
        } else {
            Icon(action.contract.icon, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(textOverride ?: action.contract.label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun DangerButton(action: ActionSpec, modifier: Modifier = Modifier, textOverride: String? = null) {
    val (jellyMod, jSource) = rememberJellyButton(enabled = action.enabled && !action.loading)
    M3Button(
        onClick = { action.invoke() },
        enabled = action.enabled && !action.loading,
        interactionSource = jSource,
        modifier = modifier.then(jellyMod).liquidGlass(14.dp, MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error, interactive = true).testTag(action.contract.id),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error.copy(alpha = if (LocalLiquidGlass.current.enabled) 0.85f else 1f), contentColor = MaterialTheme.colorScheme.onError),
        shape = RoundedCornerShape(12.dp)
    ) {
        Icon(action.contract.icon, contentDescription = null, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(textOverride ?: action.contract.label)
    }
}

@Composable
fun IconButton(action: ActionSpec, modifier: Modifier = Modifier, contentDescription: String? = null) {
    val (jellyMod, jSource) = rememberJellyButton(enabled = action.enabled && !action.loading)
    M3IconButton(
        onClick = { action.invoke() },
        enabled = action.enabled && !action.loading,
        interactionSource = jSource,
        modifier = modifier.then(jellyMod).testTag(action.contract.id)
    ) {
        if (action.loading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(action.contract.icon, contentDescription = contentDescription ?: action.contract.label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TextActionButton(action: ActionSpec, modifier: Modifier = Modifier, textOverride: String? = null) {
    val (jellyMod, jSource) = rememberJellyButton(enabled = action.enabled && !action.loading)
    TextButton(onClick = { action.invoke() }, enabled = action.enabled && !action.loading, interactionSource = jSource, modifier = modifier.then(jellyMod).testTag(action.contract.id)) {
        Icon(action.contract.icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(textOverride ?: action.contract.label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun StatusBadge(text: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Surface(color = color.copy(alpha = 0.16f), contentColor = color, shape = RoundedCornerShape(6.dp), modifier = modifier) {
        Text(text, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun statusColor(status: String): androidx.compose.ui.graphics.Color {
    val ext = LocalExtendedColors.current
    return when (status.uppercase()) {
        "CONNECTED", "MODEL_READY", "LOADED", "COMPLETED", "OK", "UPDATED", "SENT", "PASS", "ACTIVE" -> ext.success
        "LOADING", "CONNECTING", "PROCESSING", "STARTING", "STARTED", "GENERATING", "PARTIAL_NOT_FOUND" -> MaterialTheme.colorScheme.secondary
        "WAITING_APPROVAL", "PAUSED", "DEGRADED", "WARNING", "ERROR" -> if (status.uppercase() == "ERROR") MaterialTheme.colorScheme.error else ext.warning
        "FAILED", "TARGET_NOT_FOUND" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
fun DashboardCard(title: String? = null, modifier: Modifier = Modifier, headerTrailing: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val glass = LocalLiquidGlass.current
    Card(
        colors = CardDefaults.cardColors(containerColor = if (glass.enabled) MaterialTheme.colorScheme.surface.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier.liquidGlass(18.dp, MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primary, interactive = false).fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                    if (headerTrailing != null) Row(content = headerTrailing)
                }
            }
            content()
        }
    }
}

@Composable
fun SettingsCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    DashboardCard(title = title, modifier = modifier, content = content)

@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, placeholder: String = "Search…", modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().testTag("search_field"),
        placeholder = { Text(placeholder) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        shape = RoundedCornerShape(12.dp)
    )
}

@Composable
fun InputField(
    value: String, onValueChange: (String) -> Unit, label: String,
    modifier: Modifier = Modifier, singleLine: Boolean = true,
    minLines: Int = 1, maxLines: Int = 6,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine, minLines = minLines, maxLines = maxLines,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        shape = RoundedCornerShape(10.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DropdownMenu(label: String, selected: String, options: List<Pair<String, String>>, onSelected: (String) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }, modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = selected, onValueChange = {}, readOnly = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (key, labelText) ->
                DropdownMenuItem(
                    text = { Text(labelText) },
                    onClick = { onSelected(key); expanded = false },
                    modifier = Modifier.testTag("dropdown_option_${key.take(24)}")
                )
            }
        }
    }
}

@Composable
fun ToggleSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true, subtitle: String? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
fun LoadingIndicator(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
fun ProgressIndicator(progress: Float? = null, modifier: Modifier = Modifier) {
    if (progress == null) LinearProgressIndicator(modifier = modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = modifier.fillMaxWidth())
}

@Composable
fun ConfirmationDialog(title: String, message: String, confirmAction: ActionSpec, dismissAction: ActionSpec, danger: Boolean = false, onAfterConfirm: () -> Unit = {}) {
    AlertDialog(
        onDismissRequest = { dismissAction.invoke() },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            if (danger) DangerButton(confirmAction) else PrimaryButton(confirmAction)
        },
        dismissButton = {
            SecondaryButton(dismissAction)
        }
    )
}

@Composable
fun BottomNavigation(selectedRoute: String, onNavigate: (String) -> Unit, onOpenDrawer: () -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (LocalLiquidGlass.current.enabled) 0.72f else 1f), modifier = Modifier.liquidGlass(0.dp, MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primary, strong = true)) {
        val items = listOf(
            Triple(com.aether.controlcenter.ui.BC.navAether, "vpn_front", "VPN"),
            Triple(com.aether.controlcenter.ui.BC.navDashboard, "dashboard", "Home"),
            Triple(com.aether.controlcenter.ui.BC.navAi, "ai_studio", "Studio"),
            Triple(com.aether.controlcenter.ui.BC.navBots, "bots", "Bots")
        )
        items.forEach { (contract, route, label) ->
            NavigationBarItem(
                selected = selectedRoute == route,
                onClick = { onNavigate(route) },
                icon = { Icon(contract.icon, contentDescription = label) },
                label = { Text(label, maxLines = 1) },
                modifier = Modifier.testTag(contract.id)
            )
        }
        NavigationBarItem(
            selected = false,
            onClick = onOpenDrawer,
            icon = { Icon(com.aether.controlcenter.ui.BC.navMore.icon, contentDescription = "More") },
            label = { Text("More") },
            modifier = Modifier.testTag(com.aether.controlcenter.ui.BC.navMore.id)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopAppBar(title: String, onMenuClick: () -> Unit, onNotificationsClick: () -> Unit, unreadCount: Int = 0, onBackClick: (() -> Unit)? = null) {
    androidx.compose.material3.TopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
        navigationIcon = {
            M3IconButton(onClick = if (onBackClick != null) onBackClick else onMenuClick, modifier = Modifier.testTag("btn_top_navigation")) {
                Icon(
                    if (onBackClick != null) Icons.Default.ArrowBack else Icons.Default.Menu,
                    contentDescription = if (onBackClick != null) "Back" else "Menu"
                )
            }
        },
        actions = {
            M3IconButton(onClick = onNotificationsClick, modifier = Modifier.testTag("btn_top_notifications")) {
                BadgedBox(badge = { if (unreadCount > 0) Badge { Text(if (unreadCount > 99) "99+" else unreadCount.toString()) } }) {
                    Icon(Icons.Default.Notifications, contentDescription = "Notifications")
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background.copy(alpha = if (LocalLiquidGlass.current.enabled) 0.72f else 1f))
    )
}

@Composable
fun EmptyState(title: String, message: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ErrorState(message: String, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f), shape = RoundedCornerShape(10.dp), modifier = modifier.fillMaxWidth()) {
        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
    }
}

@Composable
fun ChoiceChips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    LazyRow(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options, key = { it.first }) { (key, label) ->
            FilterChip(
                selected = selected == key,
                onClick = { onSelect(key) },
                label = { Text(label) },
                modifier = Modifier.testTag("chip_${key.take(30)}")
            )
        }
    }
}
