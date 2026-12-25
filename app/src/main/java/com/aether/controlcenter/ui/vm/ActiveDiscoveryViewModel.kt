package com.aether.controlcenter.ui.vm

import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.ai.ActiveDiscoveryEngine
import com.aether.controlcenter.ai.ActiveDiscoveryState
import com.aether.controlcenter.ai.DiscoveryMode
import com.aether.controlcenter.ai.DiscoveryPermissions
import com.aether.controlcenter.ai.FoundFreeApi
import com.aether.controlcenter.network.SubHunterState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ActiveDiscoveryViewModel(graph: AppGraph) : BaseVm(graph) {
    val permissions: StateFlow<DiscoveryPermissions> = graph.activeDiscovery.permissions
    val state: StateFlow<ActiveDiscoveryState> = graph.activeDiscovery.state
    val subHunterState: StateFlow<SubHunterState> = graph.subHunter.state
    val hasGgufModels = kotlinx.coroutines.flow.flow { emit(graph.modelManager.hasImportedModels()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val profiles = graph.activeDiscovery.activeApiProfilesFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun refreshHasModels() {
        viewModelScope.launch { /* re-evaluated when composable re-enters via refreshModelFlag */ }
    }

    suspend fun hasModelsNow(): Boolean = graph.modelManager.hasImportedModels()

    fun grantPermissions(web: Boolean, test: Boolean, auto: Boolean) {
        viewModelScope.launch {
            runCatching { graph.activeDiscovery.grantPermissions(web, test, auto) }
                .onSuccess { show("Active Search permissions granted") }
                .onFailure { show(it.message ?: "Permission error") }
        }
    }

    fun revokePermissions() {
        viewModelScope.launch {
            graph.activeDiscovery.revokePermissions()
            show("Active Search permissions revoked")
        }
    }

    fun startFreeApiSearch(hint: String, useGguf: Boolean, apiKey: String) {
        graph.activeDiscovery.start(DiscoveryMode.FREE_AI_API, hint, useGguf, apiKey)
            .onFailure { show(it.message ?: "Cannot start search") }
    }

    fun startSubSearch(hint: String, useGguf: Boolean) {
        graph.activeDiscovery.start(DiscoveryMode.V2RAY_SUB, hint, useGguf)
            .onFailure { show(it.message ?: "Cannot start search") }
    }

    fun cancelSearch() {
        graph.activeDiscovery.cancel()
        show("Search cancelled")
    }

    fun saveApi(api: FoundFreeApi, makeActive: Boolean, apiKey: String) {
        viewModelScope.launch {
            runCatching {
                val saved = graph.activeDiscovery.saveFoundApi(api, makeActive, apiKey.ifBlank { null })
                if (makeActive) graph.llmCompletion.updateSettings(backendMode = "API")
                saved
            }.onSuccess { show("Saved API profile ${it.name}" + if (makeActive) " and set active (API backend)" else "") }
                .onFailure { show("Save failed: ${it.message}") }
        }
    }

    fun activateOneTapFreePollinations() {
        viewModelScope.launch {
            runCatching {
                val existing = graph.db.apiProfileDao().listAll().firstOrNull { it.baseUrl.trimEnd('/') == "https://text.pollinations.ai/openai" }
                val api = FoundFreeApi(
                    baseUrl = "https://text.pollinations.ai/openai", model = "openai",
                    working = true, needsKey = false, latencyMs = 0L, note = "Verified keyless"
                )
                val saved = if (existing != null) {
                    graph.llmCompletion.saveApiProfile(existing.copy(isActive = true, model = "openai", name = "Free Pollinations (No Key)"), null)
                } else graph.activeDiscovery.saveFoundApi(api, makeActive = true)
                graph.llmCompletion.updateSettings(backendMode = "API")
                saved
            }.onSuccess { show("Free keyless AI active: ${it.baseUrl} — open AI Studio and prompt now!") }
                .onFailure { show("Could not activate free AI: ${it.message}") }
        }
    }

    fun importFeed(url: String, name: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            show("Importing subscription and refreshing nodes…")
            val r = graph.subHunter.importSubscription(name, url)
            r.onSuccess { count -> show("Subscription imported: $count servers added"); onDone() }
                .onFailure { show("Subscription import failed: ${it.message?.take(120)}") }
        }
    }

    fun importNodes() {
        viewModelScope.launch {
            val nodes = subHunterState.value.nodes
            val r = graph.subHunter.importReachableNodes(nodes)
            r.onSuccess { count -> show("Imported $count reachable node links into Network Manager") }
                .onFailure { show("Node import failed: ${it.message}") }
        }
    }
}
