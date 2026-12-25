package com.aether.controlcenter.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector

data class NavDestination(val route: String, val label: String, val icon: ImageVector, val secondary: Boolean = false)

object NavDest {
    val VpnFront = NavDestination("vpn_front", "VPN & Aether", Icons.Default.Shield)
    val EnginesHub = NavDestination("engines_hub", "Engines Hub (All Functions)", Icons.Default.Apps)
    val Dashboard = NavDestination("dashboard", "Dashboard", Icons.Default.Dashboard)
    val AiStudio = NavDestination("ai_studio", "AI Studio", Icons.Default.Psychology)
    val Bots = NavDestination("bots", "Bot Manager", Icons.Default.SmartToy)
    val Monitor = NavDestination("monitor", "LLM WebMonitor", Icons.Default.Public)
    val Connections = NavDestination("connections", "Connections", Icons.Default.Cable)
    val Knowledge = NavDestination("knowledge", "Knowledge Base", Icons.Default.MenuBook)
    val Network = NavDestination("network", "Network Manager", Icons.Default.WifiTethering)
    val Settings = NavDestination("settings", "Settings", Icons.Default.Settings)

    val ActiveSearch = NavDestination("active_search", "Active AI Discovery (GGUF)", Icons.Default.TravelExplore, true)
    val Subscriptions = NavDestination("subscriptions", "Subscription Management", Icons.Default.Subscriptions, true)
    val ApiProviders = NavDestination("api_providers", "API Providers & Web Search", Icons.Default.Cloud, true)
    val AetherEngine = NavDestination("aether_engine", "Multi-Engine Lab", Icons.Default.Bolt, true)
    val Models = NavDestination("models", "Model Library (llama.cpp)", Icons.Default.FolderSpecial, true)
    val References = NavDestination("references", "References & Proactive", Icons.Default.RssFeed, true)
    val Terminal = NavDestination("terminal", "Terminal", Icons.Default.Terminal, true)
    val Workspace = NavDestination("workspace", "Workspace", Icons.Default.Folder, true)
    val Personas = NavDestination("personas", "Persona Management", Icons.Default.Badge, true)
    val Queue = NavDestination("queue", "Queue Management", Icons.Default.Queue, true)
    val Developer = NavDestination("developer", "Developer Mode", Icons.Default.Code, true)
    val Admin = NavDestination("admin", "Admin Management", Icons.Default.AdminPanelSettings, true)
    val Notifications = NavDestination("notifications", "Notification History", Icons.Default.Notifications, true)

    val main = listOf(VpnFront, EnginesHub, Dashboard, AiStudio, Bots, Monitor, Connections, Knowledge, Network, Settings)
    val secondary = listOf(ActiveSearch, Subscriptions, ApiProviders, AetherEngine, Models, References, Terminal, Workspace, Personas, Queue, Developer, Admin, Notifications)
    val all = main + secondary
}

object ButtonCatalog {
    private val dynamic = java.util.Collections.synchronizedSet(LinkedHashSet<ButtonContract>())
    fun registerDynamic(c: ButtonContract) { dynamic.add(c) }
    fun catalogSnapshot(): List<ButtonContract> = all + synchronized(dynamic) { dynamic.toList() }
    private val drawerContracts: List<ButtonContract> = NavDest.all.map { d ->
        ButtonContract(
            id = "btn_drawer_${d.route}",
            screen = "Navigation Drawer",
            route = d.route,
            label = d.label,
            icon = d.icon,
            purpose = "Navigate to ${d.label}",
            backendService = "NavigationController",
            inputParams = "route=${d.route}, launchSingleTop=true",
            expectedOutput = "Correct destination opens; no duplicate top instance created"
        )
    }

    private val bcContracts: List<ButtonContract> by lazy {
        BC::class.java.declaredFields
            .filter { it.type == ButtonContract::class.java }
            .map { f -> f.isAccessible = true; f.get(BC) as ButtonContract }
    }

    val all: List<ButtonContract> by lazy { (bcContracts + drawerContracts).distinctBy { it.id } }

    private val drawerByRoute = drawerContracts.associateBy { it.route }
    fun drawerFor(route: String): ButtonContract = drawerByRoute[route] ?: error("No drawer contract for $route")

    val themeSystem = ButtonContract("btn_theme_system", "Settings", "settings", "System Theme", Icons.Default.BrightnessAuto, "Follow OS light/dark theme", "ZeroTrust", "themeMode=SYSTEM", "Theme updated")
    val themeSave = ButtonContract("btn_theme_save", "Settings", "settings", "Apply Theme", Icons.Default.Save, "Persist theme preference", "ZeroTrust", "themeMode", "DataStore updated")

    val modelStudioOpenContract = ButtonContract("btn_model_engine_open_studio", "Dashboard", "ai_studio", "Open AI Studio", Icons.Default.Psychology, "Open AI Studio", "NavigationController", "route=ai_studio", "AI Studio opens")
    val monitorConditionSave = ButtonContract("btn_mon_save_condition", "Web Monitor", "monitor", "Save Condition Rules", Icons.Default.Rule, "Persist smart conditions on target", "WebMonitorService", "conditionJson", "Rule group applied on next check")
}
