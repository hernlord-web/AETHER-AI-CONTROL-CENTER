package com.aether.controlcenter

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.ButtonCatalog
import com.aether.controlcenter.ui.NavDest
import com.aether.controlcenter.ui.ToastBus
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.BottomNavigation
import com.aether.controlcenter.ui.components.TopAppBar
import com.aether.controlcenter.ui.screens.*
import com.aether.controlcenter.ui.theme.AetherTheme
import com.aether.controlcenter.ui.vm.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            val vm: SettingsAdminViewModel = graphViewModel { g, app -> SettingsAdminViewModel(g, app) }
            val themeMode by vm.themeMode.collectAsState()
            val themeAccent by vm.themeAccent.collectAsState()
            val themeFontScale by vm.themeFontScale.collectAsState()
            val liquidGlass by vm.liquidGlassEnabled.collectAsState()
            val glassStyle by vm.glassStyle.collectAsState()
            val themePalette by vm.themePalette.collectAsState()
            AetherTheme(themeMode = themeMode, accentColorHex = themeAccent, fontScale = themeFontScale, liquidGlass = liquidGlass, glassStyle = glassStyle, paletteKey = themePalette) {
                AetherRoot(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme == "aether" && data.host == "oauth") {
            DeepLinkBus.oauthRedirect.value = data.toString()
        }
    }
}

@Composable
private fun AetherRoot(settingsVm: SettingsAdminViewModel) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: NavDest.VpnFront.route
    val unread by settingsVm.unreadCount.collectAsState()
    val themeMode by settingsVm.themeMode.collectAsState()
    val oauthRedirect by DeepLinkBus.oauthRedirect.collectAsState()

    val bottomRoutes = setOf("vpn_front", "dashboard", "ai_studio", "bots")
    val title = NavDest.all.firstOrNull { it.route == currentRoute }?.label ?: "AETHER AI"

    fun navigateTab(route: String) {
        if (route in bottomRoutes) {
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        } else {
            navController.navigate(route) { launchSingleTop = true }
        }
    }

    LaunchedEffect(Unit) {
        ToastBus.messages.collect { msg -> snackbarHostState.showSnackbar(message = msg, withDismissAction = true) }
    }

    LaunchedEffect(oauthRedirect) {
        if (oauthRedirect != null && currentRoute != "bots") {
            navController.navigate("bots") { launchSingleTop = true }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Ask once to exempt the app from battery optimization so the queue + LLM answers keep
    // running with the screen off (Doze would otherwise freeze the process after a few minutes).
    val activity: ComponentActivity? = androidx.compose.ui.platform.LocalContext.current as? ComponentActivity
    val batteryAsk = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    LaunchedEffect(Unit) {
        val ctx = activity ?: return@LaunchedEffect
        kotlinx.coroutines.delay(1500)
        if (com.aether.controlcenter.work.BatteryOptimizationHelper.shouldAskOnce(ctx)) {
            com.aether.controlcenter.work.BatteryOptimizationHelper.markAsked(ctx)
            runCatching {
                batteryAsk.launch(com.aether.controlcenter.work.BatteryOptimizationHelper.directRequestIntent(ctx))
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(300.dp), drawerContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (com.aether.controlcenter.ui.theme.LocalLiquidGlass.current.enabled) 0.88f else 1f)) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
                    Text("AETHER AI", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("CONTROL CENTER • Local-First Automation", style = MaterialTheme.typography.labelSmall)
                }
                LazyColumn(Modifier.fillMaxHeight()) {
                    items(NavDest.all, key = { it.route }) { d ->
                        val c = ButtonCatalog.drawerFor(d.route)
                        val spec = action(c, enabled = currentRoute != d.route) {
                            scope.launch { drawerState.close() }
                            navigateTab(d.route)
                        }
                        Surface(
                            selected = currentRoute == d.route,
                            onClick = { spec.invoke() },
                            shape = RoundedCornerShape(10.dp),
                            color = if (currentRoute == d.route) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp).testTag(c.id)
                        ) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(d.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Text(d.label, style = MaterialTheme.typography.bodyMedium)
                                if (d.secondary) {
                                    Spacer(Modifier.weight(1f))
                                    Text("MORE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    item {
                        TextButton(
                            onClick = { scope.launch { drawerState.close() } },
                            modifier = Modifier.fillMaxWidth().testTag("btn_drawer_close")
                        ) { Text("Close Drawer") }
                    }
                }
            }
        }
    ) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        com.aether.controlcenter.ui.theme.LiquidBackdrop(dark = themeMode.uppercase() != "LIGHT")
        Scaffold(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            topBar = {
                TopAppBar(
                    title = title,
                    onMenuClick = { scope.launch { drawerState.open() } },
                    onNotificationsClick = { navigateTab("notifications") },
                    unreadCount = unread,
                    onBackClick = if (currentRoute !in bottomRoutes) ({ navController.popBackStack() }) else null
                )
            },
            bottomBar = {
                BottomNavigation(
                    selectedRoute = currentRoute,
                    onNavigate = { navigateTab(it) },
                    onOpenDrawer = { scope.launch { drawerState.open() } }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) }
        ) { padding ->
            Surface(Modifier.fillMaxSize().padding(padding), color = androidx.compose.ui.graphics.Color.Transparent) {
                NavHost(
                    navController = navController,
                    startDestination = NavDest.VpnFront.route
                ) {
                    composable("engines_hub") {
                        val vm: EnginesHubViewModel = graphViewModel { g, _ -> EnginesHubViewModel(g) }
                        EnginesHubScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("vpn_front") {
                        val vm: VpnFrontViewModel = graphViewModel { g, _ -> VpnFrontViewModel(g) }
                        VpnFrontScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("active_search") {
                        val vm: ActiveDiscoveryViewModel = graphViewModel { g, _ -> ActiveDiscoveryViewModel(g) }
                        ActiveDiscoveryScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("dashboard") {
                        val vm: DashboardViewModel = graphViewModel { g, app -> DashboardViewModel(g, app) }
                        DashboardScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("ai_studio") {
                        val vm: StudioViewModel = graphViewModel { g, app -> StudioViewModel(g, app) }
                        val chatVm: com.aether.controlcenter.ui.vm.ChatViewModel = graphViewModel { g, _ -> com.aether.controlcenter.ui.vm.ChatViewModel(g) }
                        AiStudioScreen(vm, chatVm, onOpenModels = { navigateTab("models") }, onOpenApiProviders = { navigateTab("api_providers") })
                    }
                    composable("bots") {
                        val vm: BotViewModel = graphViewModel { g, app -> BotViewModel(g, app) }
                        BotManagerScreen(vm)
                    }
                    composable("connections") {
                        val vm: BotViewModel = graphViewModel { g, app -> BotViewModel(g, app) }
                        ConnectionsScreen(vm)
                    }
                    composable("monitor") {
                        val vm: MonitorViewModel = graphViewModel { g, _ -> MonitorViewModel(g) }
                        WebMonitorScreen(vm)
                    }
                    composable("knowledge") {
                        val vm: KnowledgeViewModel = graphViewModel { g, _ -> KnowledgeViewModel(g) }
                        KnowledgeBaseScreen(vm)
                    }
                    composable("network") {
                        val vm: NetworkViewModel = graphViewModel { g, app -> NetworkViewModel(g, app) }
                        NetworkManagerScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("settings") {
                        SettingsScreen(settingsVm, onNavigate = ::navigateTab)
                    }
                    composable("personas") {
                        val vm: PersonaViewModel = graphViewModel { g, _ -> PersonaViewModel(g) }
                        PersonasScreen(vm)
                    }
                    composable("queue") {
                        val vm: QueueViewModel = graphViewModel { g, _ -> QueueViewModel(g) }
                        QueueManagementScreen(vm)
                    }
                    composable("subscriptions") {
                        val vm: NetworkViewModel = graphViewModel { g, app -> NetworkViewModel(g, app) }
                        SubscriptionManagementScreen(vm)
                    }
                    composable("developer") {
                        DeveloperModeScreen(settingsVm, onNavigate = ::navigateTab)
                    }
                    composable("admin") {
                        AdminPanelScreen(settingsVm, onNavigate = ::navigateTab)
                    }
                    composable("notifications") {
                        NotificationHistoryScreen(settingsVm)
                    }
                    composable("aether_engine") {
                        val vm: AetherEngineViewModel = graphViewModel { g, _ -> AetherEngineViewModel(g) }
                        AetherEngineScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("references") {
                        val vm: ReferencesProactiveViewModel = graphViewModel { g, _ -> ReferencesProactiveViewModel(g) }
                        ReferencesProactiveScreen(vm)
                    }
                    composable("api_providers") {
                        val vm: ApiProvidersViewModel = graphViewModel { g, _ -> ApiProvidersViewModel(g) }
                        ApiProvidersScreen(vm, onNavigate = ::navigateTab)
                    }
                    composable("terminal") {
                        val vm: TerminalWorkspaceViewModel = graphViewModel { g, _ -> TerminalWorkspaceViewModel(g) }
                        TerminalScreen(vm)
                    }
                    composable("workspace") {
                        val vm: TerminalWorkspaceViewModel = graphViewModel { g, _ -> TerminalWorkspaceViewModel(g) }
                        WorkspaceScreen(vm)
                    }
                    composable("models") {
                        val vm: ModelLibraryViewModel = graphViewModel { g, _ -> ModelLibraryViewModel(g) }
                        ModelLibraryScreen(vm, onOpenStudio = { navigateTab("ai_studio") })
                    }
                }
            }
        }
        }
    }
}
