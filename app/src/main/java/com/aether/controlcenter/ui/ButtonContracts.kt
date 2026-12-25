package com.aether.controlcenter.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Mandatory button contract (spec Part 20). Every UI button is rendered from an ActionSpec
 * wrapping a ButtonContract and dispatches through ActionBus so Developer Mode can audit live bindings.
 */
data class ButtonContract(
    val id: String,
    val screen: String,
    val route: String,
    val label: String,
    val icon: ImageVector,
    val purpose: String,
    val backendService: String,
    val inputParams: String,
    val expectedOutput: String,
    val loadingState: String = "Progress indicator shown, button disabled while operation is in flight",
    val successState: String = "Live Flow state refreshed from service/database; confirmation snackbar shown",
    val errorState: String = "Real service exception message shown in snackbar/banner; prior state preserved",
    val disabledWhen: String = "While loading, when required inputs are invalid, or when RBAC role lacks permission",
    val permission: String = "Role-checked via ZeroTrust"
)

data class ActionSpec(
    val contract: ButtonContract,
    val enabled: Boolean,
    val loading: Boolean,
    val invoke: () -> Unit
)

object ActionBus {
    private val lock = Any()
    private val liveHandlers = LinkedHashMap<String, () -> Unit>()
    val clickCounts = mutableStateMapOf<String, Int>()
    val clickLog = mutableStateListOf<String>()

    fun bind(id: String, handler: () -> Unit) {
        synchronized(lock) { liveHandlers[id] = handler }
    }

    fun unbind(id: String, expected: (() -> Unit)? = null) {
        synchronized(lock) { liveHandlers.remove(id) }
    }

    fun isBound(id: String): Boolean = synchronized(lock) { liveHandlers.containsKey(id) }
    fun boundIds(): Set<String> = synchronized(lock) { liveHandlers.keys.toSet() }

    fun dispatch(spec: ActionSpec): Boolean {
        if (!spec.enabled || spec.loading) return false
        val handler = synchronized(lock) { liveHandlers[spec.contract.id] } ?: return false
        clickCounts[spec.contract.id] = (clickCounts[spec.contract.id] ?: 0) + 1
        synchronized(clickLog) {
            clickLog.add(0, "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} ${spec.contract.id}")
            while (clickLog.size > 60) clickLog.removeAt(clickLog.lastIndex)
        }
        handler()
        return true
    }

    fun verifyManifest(contracts: List<ButtonContract>, knownServices: Set<String>): List<String> {
        val problems = mutableListOf<String>()
        val ids = contracts.map { it.id }
        ids.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach { problems.add("Duplicate button ID: $it") }
        contracts.forEach { c ->
            if (c.label.isBlank() || c.purpose.isBlank() || c.backendService.isBlank()) problems.add("${c.id}: missing metadata")
            if (c.backendService !in knownServices) problems.add("${c.id}: unknown backend service '${c.backendService}'")
        }
        return problems
    }
}

@Composable
fun action(contract: ButtonContract, enabled: Boolean = true, loading: Boolean = false, onClick: () -> Unit): ActionSpec {
    val latest by rememberUpdatedState(onClick)
    val callback: () -> Unit = remember(contract.id) { { latest() } }
    DisposableEffect(contract.id, callback) {
        ActionBus.bind(contract.id, callback)
        onDispose { ActionBus.unbind(contract.id, callback) }
    }
    return ActionSpec(contract, enabled, loading) { ActionBus.dispatch(ActionSpec(contract, enabled, loading, callback)) }
}

fun ButtonContract.forItem(itemKey: String): ButtonContract {
    val clean = itemKey.replace(Regex("[^A-Za-z0-9_]"), "").take(12)
    val copy = this.copy(id = "${this.id}_$clean", purpose = "${this.purpose} (item $itemKey)")
    ButtonCatalog.registerDynamic(copy)
    return copy
}
