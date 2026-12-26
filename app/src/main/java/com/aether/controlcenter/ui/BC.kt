package com.aether.controlcenter.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*

private const val NAV = "NavigationController"

object BC {
    val KNOWN_SERVICES = setOf(
        NAV, "AIModelEngine", "ModelManagerService", "BotManager", "PersonaService", "QueueEngine",
        "WebMonitorService", "NetworkManagerService", "SubscriptionService", "KnowledgeEngine",
        "LinkIntelligence", "NotificationCenter", "ZeroTrust", "WorkManager", "MultiEngineManager", "LlmCompletionService", "TerminalEngine",
        "ProxyEngine", "IpIntelEngine", "SubscriptionHunterEngine", "ActiveDiscoveryEngine", "CacheEngine",
        "TimezoneSpoofer", "ChatViewModel"
    )

    private fun c(
        id: String, screen: String, route: String, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
        service: String, perm: String = "Session role", purpose: String = label,
        params: String = "ViewModel state inputs", expected: String = purpose
    ) = ButtonContract(id, screen, route, label, icon, purpose, service, params, expected, permission = perm)

    // Shell / navigation
    val navDrawer = c("btn_nav_drawer", "Shell", "*", "Open Navigation Drawer", Icons.Default.Menu, NAV)
    val navAether = c("btn_nav_vpn_front", "BottomNavigation", "vpn_front", "VPN", Icons.Default.Shield, NAV)
    val navDashboard = c("btn_nav_dashboard", "BottomNavigation", "dashboard", "Dashboard", Icons.Default.Dashboard, NAV)
    val navAi = c("btn_nav_ai_studio", "BottomNavigation", "ai_studio", "AI Studio", Icons.Default.Psychology, NAV)
    val navBots = c("btn_nav_bots", "BottomNavigation", "bots", "Bots", Icons.Default.SmartToy, NAV)
    val navMonitor = c("btn_nav_monitor", "BottomNavigation", "monitor", "Web Monitor", Icons.Default.Public, NAV)
    val navMore = c("btn_nav_more", "BottomNavigation", "*", "More Modules", Icons.Default.Apps, NAV)

    fun drawerRoute(route: String, label: String) = c("btn_drawer_$route", "Drawer", route, label, Icons.Default.ChevronRight, NAV)

    // Dashboard
    val dashLoadModel = c("btn_dash_load_model", "Dashboard", "dashboard", "Load Model", Icons.Default.PlayArrow, "ModelManagerService")
    val dashUnloadModel = c("btn_dash_unload_model", "Dashboard", "dashboard", "Unload Model", Icons.Default.Stop, "ModelManagerService")
    val dashStartAuto = c("btn_dash_start_automation", "Dashboard", "dashboard", "Start Automation", Icons.Default.Bolt, "BotManager")
    val dashPauseAuto = c("btn_dash_pause_automation", "Dashboard", "dashboard", "Pause Automation", Icons.Default.Pause, "BotManager")
    val dashAddBot = c("btn_dash_add_bot", "Dashboard", "dashboard", "Add Bot", Icons.Default.Add, "BotManager")
    val dashAddWebsite = c("btn_dash_add_website", "Dashboard", "dashboard", "Add Website", Icons.Default.AddLink, "WebMonitorService")
    val dashAddSub = c("btn_dash_add_subscription", "Dashboard", "dashboard", "Add Subscription", Icons.Default.Subscriptions, "SubscriptionService")
    val dashOpenQueue = c("btn_dash_open_queue", "Dashboard", "dashboard", "Open Queue", Icons.Default.Queue, "QueueEngine")
    val dashOpenModels = c("btn_dash_open_models", "Dashboard", "dashboard", "Model Library", Icons.Default.FolderSpecial, NAV)
    val dashRefresh = c("btn_dash_refresh", "Dashboard", "dashboard", "Refresh Status", Icons.Default.Refresh, "AIModelEngine")

    // Model Library & AI Studio
    val modelImport = c("btn_model_import_gguf", "Model Library", "models", "Import GGUF", Icons.Default.FileUpload, "ModelManagerService")
    val modelImportPath = c("btn_model_import_path", "Model Library", "models", "Import by Path", Icons.Default.FolderOpen, "ModelManagerService")
    val modelLoad = c("btn_model_load", "Model Library", "models", "Load Model", Icons.Default.PlayArrow, "ModelManagerService")
    val modelUnload = c("btn_model_unload", "Model Library", "models", "Unload", Icons.Default.Stop, "ModelManagerService")
    val modelDelete = c("btn_model_delete", "Model Library", "models", "Delete Model", Icons.Default.Delete, "ModelManagerService")
    val modelSaveConfig = c("btn_model_save_config", "Model Library", "models", "Save Context/Threads", Icons.Default.Save, "ModelManagerService")
    val modelUseInStudio = c("btn_model_use_studio", "Model Library", "models", "Open AI Studio", Icons.Default.Psychology, NAV)

    val studioRun = c("btn_studio_generate", "AI Studio", "ai_studio", "Run via Queue", Icons.Default.AutoAwesome, "QueueEngine", purpose = "Enqueue prompt into persistent sequential queue and stream tokens live")
    val studioCancel = c("btn_studio_cancel", "AI Studio", "ai_studio", "Cancel", Icons.Default.Cancel, "QueueEngine")
    val studioClear = c("btn_studio_clear", "AI Studio", "ai_studio", "Clear Output", Icons.Default.ClearAll, "AIModelEngine")
    val studioOpenModels = c("btn_studio_open_models", "AI Studio", "ai_studio", "Choose Model", Icons.Default.Folder, NAV)

    // Personas
    val personaNew = c("btn_persona_new", "Personas", "personas", "New Persona", Icons.Default.Add, "PersonaService")
    val personaSave = c("btn_persona_save", "Personas", "personas", "Save Persona", Icons.Default.Save, "PersonaService")
    val personaEdit = c("btn_persona_edit", "Personas", "personas", "Edit", Icons.Default.Edit, "PersonaService")
    val personaDuplicate = c("btn_persona_duplicate", "Personas", "personas", "Duplicate", Icons.Default.ContentCopy, "PersonaService")
    val personaActivate = c("btn_persona_activate", "Personas", "personas", "Activate", Icons.Default.CheckCircle, "PersonaService")
    val personaDelete = c("btn_persona_delete", "Personas", "personas", "Delete", Icons.Default.Delete, "PersonaService")
    val personaPreview = c("btn_persona_preview", "Personas", "personas", "Preview", Icons.Default.Visibility, "PersonaService")
    val personaAssign = c("btn_persona_assign", "Personas", "personas", "Assign to Bot", Icons.Default.Link, "PersonaService")
    val dialogConfirm = c("btn_dialog_confirm", "Dialog", "*", "Confirm", Icons.Default.Check, "QueueEngine")
    val dialogCancel = c("btn_dialog_cancel", "Dialog", "*", "Cancel", Icons.Default.Close, "QueueEngine")

    // Bots & Connections
    val botAdd = c("btn_bot_add", "Bot Manager", "bots", "Add Bot", Icons.Default.Add, "BotManager", "MANAGE_BOTS")
    val botSave = c("btn_bot_save", "Bot Manager / Dialog", "bots", "Save Bot", Icons.Default.Save, "BotManager", "MANAGE_BOTS")
    val botTest = c("btn_bot_test", "Bot Manager", "bots", "Test Connection", Icons.Default.NetworkCheck, "BotManager", "MANAGE_BOTS")
    val botToggleActive = c("btn_bot_toggle_active", "Bot Manager", "bots", "Start/Pause Bot", Icons.Default.PowerSettingsNew, "BotManager", "MANAGE_BOTS")
    val botDelete = c("btn_bot_delete", "Bot Manager", "bots", "Delete Bot", Icons.Default.Delete, "BotManager", "MANAGE_BOTS")
    val botEdit = c("btn_bot_edit", "Bot Manager", "bots", "Edit Bot", Icons.Default.Edit, "BotManager", "MANAGE_BOTS")
    val botSyncYoutube = c("btn_bot_sync_youtube", "Bot Manager", "bots", "Fetch Comments", Icons.Default.Sync, "BotManager", "MANAGE_BOTS")
    val botOauthStart = c("btn_bot_oauth_start", "Bot Manager", "bots", "Authorize YouTube (Browser)", Icons.Default.OpenInBrowser, "BotManager", "MANAGE_BOTS")
    val botOauthCodeExchange = c("btn_bot_oauth_exchange", "Bot Manager", "bots", "Exchange OAuth Code", Icons.Default.Key, "BotManager", "MANAGE_BOTS")
    val botDiscordChannels = c("btn_bot_discord_channels", "Bot Manager", "bots", "Load Discord Channels", Icons.Default.List, "BotManager", "MANAGE_BOTS")
    val botStartService = c("btn_bot_start_service", "Bot Manager", "bots", "Start Background Service", Icons.Default.PlayCircle, "BotManager", "MANAGE_BOTS")
    val botStopService = c("btn_bot_stop_service", "Bot Manager", "bots", "Stop Background Service", Icons.Default.StopCircle, "BotManager", "MANAGE_BOTS")

    val connOpenManual = c("btn_conn_manual_reply", "Connections", "connections", "Send Manual Reply", Icons.Default.Send, "BotManager", "APPROVE_PUBLISH")
    val connRefreshChats = c("btn_conn_refresh_chats", "Connections", "connections", "Refresh Conversations", Icons.Default.Refresh, "BotManager")
    val connGenerateDraft = c("btn_conn_generate_draft", "Connections", "connections", "Generate AI Reply (Queue)", Icons.Default.AutoAwesome, "QueueEngine")
    val connOpenConvo = c("btn_conn_open_convo", "Connections", "connections", "Open Conversation", Icons.Default.Forum, "BotManager")

    // Queue
    val queuePause = c("btn_queue_pause", "Queue Management", "queue", "Pause Queue", Icons.Default.PauseCircle, "QueueEngine")
    val queueResume = c("btn_queue_resume", "Queue Management", "queue", "Resume Queue", Icons.Default.PlayCircle, "QueueEngine")
    val queueRetry = c("btn_queue_retry", "Queue Management", "queue", "Retry Task", Icons.Default.Replay, "QueueEngine")
    val queueCancel = c("btn_queue_cancel", "Queue Management", "queue", "Cancel Task", Icons.Default.Cancel, "QueueEngine")
    val queueApprove = c("btn_queue_approve", "Queue Management", "queue", "Approve & Publish", Icons.Default.Approval, "QueueEngine", "APPROVE_PUBLISH")
    val queueReject = c("btn_queue_reject", "Queue Management", "queue", "Reject Draft", Icons.Default.Block, "QueueEngine", "APPROVE_PUBLISH")
    val queueFilter = c("btn_queue_filter", "Queue Management", "queue", "Filter Status", Icons.Default.FilterList, "QueueEngine")
    val queueEnqueuedPrompt = c("btn_queue_enqueue_test", "Queue Management", "queue", "Enqueue AI Task", Icons.Default.AddTask, "QueueEngine")

    // Web Monitor (exact contextual labels required)
    val monAddSite = c("btn_mon_add_site", "Web Monitor", "monitor", "Add Website", Icons.Default.AddLink, "WebMonitorService")
    val monSaveSite = c("btn_mon_save_site", "Web Monitor", "monitor", "Save Website", Icons.Default.Save, "WebMonitorService")
    val monDeleteSite = c("btn_mon_delete_site", "Web Monitor", "monitor", "Remove Website", Icons.Default.Delete, "WebMonitorService")
    val monToggleSite = c("btn_mon_toggle_site", "Web Monitor", "monitor", "Pause/Resume Website", Icons.Default.Pause, "WebMonitorService")
    val monCheckNow = c("btn_mon_check_now", "Web Monitor", "monitor", "Check Now", Icons.Default.Sync, "WebMonitorService")
    val monCheckBrowserDom = c("btn_mon_check_browser_dom", "Web Monitor", "monitor", "Check via Browser DOM", Icons.Default.WebAsset, "WebMonitorService", purpose = "Run target selectors against live JavaScript-rendered DOM from current WebView page")
    val monSelectArea = c("btn_mon_select_area", "Integrated Browser", "monitor", "Select Area", Icons.Default.HighlightAlt, "WebMonitorService")
    val monChooseThis = c("btn_mon_choose_this", "Integrated Browser", "monitor", "CHOOSE THIS", Icons.Default.RadioButtonChecked, "WebMonitorService")
    val monExpand = c("btn_mon_expand_selection", "Integrated Browser", "monitor", "EXPAND SELECTION", Icons.Default.UnfoldMore, "WebMonitorService")
    val monShrink = c("btn_mon_shrink_selection", "Integrated Browser", "monitor", "SHRINK SELECTION", Icons.Default.UnfoldLess, "WebMonitorService")
    val monSimilar = c("btn_mon_include_similar", "Integrated Browser", "monitor", "INCLUDE SIMILAR ELEMENTS", Icons.Default.SelectAll, "WebMonitorService")
    val monConfirmSelection = c("btn_mon_confirm_selection", "Integrated Browser", "monitor", "Confirm", Icons.Default.Check, "WebMonitorService")
    val monCancelSelection = c("btn_mon_cancel_selection", "Integrated Browser", "monitor", "Cancel", Icons.Default.Close, "WebMonitorService")
    val monUndo = c("btn_mon_undo", "Integrated Browser", "monitor", "Undo", Icons.Default.Undo, "WebMonitorService")
    val monRedo = c("btn_mon_redo", "Integrated Browser", "monitor", "Redo", Icons.Default.Redo, "WebMonitorService")
    val monClear = c("btn_mon_clear_selection", "Integrated Browser", "monitor", "Clear", Icons.Default.Clear, "WebMonitorService")
    val monAddTarget = c("btn_mon_add_monitoring_target", "Integrated Browser", "monitor", "Add monitoring target", Icons.Default.AddAlert, "WebMonitorService")
    val monSaveTarget = c("btn_mon_save_targets", "Web Monitor", "monitor", "Save Target(s)", Icons.Default.Save, "WebMonitorService")
    val monManualTarget = c("btn_mon_manual_target", "Web Monitor", "monitor", "Add CSS Target", Icons.Default.Css, "WebMonitorService")
    val monDeleteTarget = c("btn_mon_delete_target", "Web Monitor", "monitor", "Delete Target", Icons.Default.DeleteOutline, "WebMonitorService")
    val monHistory = c("btn_mon_view_history", "Web Monitor", "monitor", "View Snapshots & Diff", Icons.Default.History, "WebMonitorService")
    val monBrowserBack = c("btn_mon_browser_back", "Integrated Browser", "monitor", "Back", Icons.Default.ArrowBack, "WebMonitorService")
    val monBrowserForward = c("btn_mon_browser_forward", "Integrated Browser", "monitor", "Forward", Icons.Default.ArrowForward, "WebMonitorService")
    val monBrowserReload = c("btn_mon_browser_reload", "Integrated Browser", "monitor", "Reload", Icons.Default.Refresh, "WebMonitorService")
    val monBrowserGo = c("btn_mon_browser_go", "Integrated Browser", "monitor", "Load URL", Icons.Default.ArrowOutward, "WebMonitorService")
    val monBrowserDesktop = c("btn_mon_browser_desktop", "Integrated Browser", "monitor", "Desktop Mode", Icons.Default.Computer, "WebMonitorService")
    val monMultiSelect = c("btn_mon_multi_select", "Integrated Browser", "monitor", "Multi-select", Icons.Default.LibraryAddCheck, "WebMonitorService")
    val monExcludeMode = c("btn_mon_exclude_elements", "Integrated Browser", "monitor", "Exclude Elements", Icons.Default.RemoveCircle, "WebMonitorService")
    val monSelectSimilarConfirm = c("btn_mon_confirm_similar_preview", "Similar Elements Preview", "monitor", "Confirm Similar Elements", Icons.Default.DoneAll, "WebMonitorService")
    val monExcludeTarget = c("btn_mon_exclude_target", "Web Monitor", "monitor", "Toggle Exclusion", Icons.Default.VisibilityOff, "WebMonitorService")

    // Network & Subscriptions
    val netConnectProvider = c("btn_net_connect_provider", "Network Manager", "network", "Connect Provider", Icons.Default.VpnKey, "NetworkManagerService", "MANAGE_NETWORK")
    val netDisconnectProvider = c("btn_net_disconnect_provider", "Network Manager", "network", "Disconnect Provider", Icons.Default.VpnLock, "NetworkManagerService", "MANAGE_NETWORK")
    val netTestProvider = c("btn_net_test_provider", "Network Manager", "network", "Test Provider", Icons.Default.NetworkCheck, "NetworkManagerService")
    val netSaveSettings = c("btn_net_save_settings", "Network Manager", "network", "Save Network Settings", Icons.Default.Save, "NetworkManagerService", "MANAGE_NETWORK")
    val netSaveTelegramProxy = c("btn_net_save_tg_proxy", "Network Manager", "network", "Save Telegram Proxy", Icons.Default.Send, "NetworkManagerService", "MANAGE_NETWORK")
    val netOpenTgLink = c("btn_net_open_tg_link", "Network Manager", "network", "Apply Link in Telegram App", Icons.Default.OpenInNew, "NetworkManagerService")
    val netConnectServer = c("btn_net_connect_server", "Network Manager", "network", "Connect Server", Icons.Default.Link, "NetworkManagerService", "MANAGE_NETWORK")
    val netDisconnectServer = c("btn_net_disconnect_server", "Network Manager", "network", "Disconnect Server", Icons.Default.LinkOff, "NetworkManagerService", "MANAGE_NETWORK")
    val netLatency = c("btn_net_test_latency", "Network Manager", "network", "Test Latency", Icons.Default.Speed, "NetworkManagerService")
    val netFavorite = c("btn_net_favorite", "Network Manager", "network", "Favorite", Icons.Default.StarBorder, "SubscriptionService")
    val netDeleteServer = c("btn_net_delete_server", "Network Manager", "network", "Delete Server", Icons.Default.Delete, "SubscriptionService", "MANAGE_NETWORK")
    val netEditServer = c("btn_net_edit_server", "Network Manager", "network", "Edit Server", Icons.Default.Edit, "SubscriptionService", "MANAGE_NETWORK")
    val netSaveServerEdit = c("btn_net_save_server_edit", "Network Manager", "network", "Save Server", Icons.Default.Save, "SubscriptionService", "MANAGE_NETWORK")
    val netExportServer = c("btn_net_export_server", "Network Manager", "network", "Export Xray JSON", Icons.Default.Share, "SubscriptionService")
    val netShowQr = c("btn_net_show_qr", "Network Manager", "network", "Show Share QR", Icons.Default.QrCode, "SubscriptionService")
    val netImportConfigs = c("btn_net_import_configs", "Network Manager", "network", "Import Config Links", Icons.Default.FileDownload, "SubscriptionService", "MANAGE_NETWORK")
    val netScanQr = c("btn_net_scan_qr", "Network Manager", "network", "Scan QR Code", Icons.Default.QrCodeScanner, "SubscriptionService", "MANAGE_NETWORK")
    val netOpenSubs = c("btn_net_open_subs", "Network Manager", "network", "Subscriptions", Icons.Default.Subscriptions, NAV)

    val subAdd = c("btn_sub_add", "Subscription Management", "subscriptions", "Add Subscription", Icons.Default.Add, "SubscriptionService", "MANAGE_NETWORK")
    val subSaveNew = c("btn_sub_save_new", "Subscription Management", "subscriptions", "Save & Fetch Subscription", Icons.Default.Save, "SubscriptionService", "MANAGE_NETWORK")
    val subRefresh = c("btn_sub_refresh", "Subscription Management", "subscriptions", "Refresh Subscription", Icons.Default.Refresh, "SubscriptionService", "MANAGE_NETWORK")
    val subEdit = c("btn_sub_edit", "Subscription Management", "subscriptions", "Edit Subscription", Icons.Default.Edit, "SubscriptionService", "MANAGE_NETWORK")
    val subSaveEdit = c("btn_sub_save_edit", "Subscription Management", "subscriptions", "Save Changes", Icons.Default.Save, "SubscriptionService", "MANAGE_NETWORK")
    val subDelete = c("btn_sub_delete", "Subscription Management", "subscriptions", "Delete Subscription", Icons.Default.Delete, "SubscriptionService", "MANAGE_NETWORK")
    val subToggle = c("btn_sub_toggle_enabled", "Subscription Management", "subscriptions", "Enable/Disable", Icons.Default.ToggleOn, "SubscriptionService", "MANAGE_NETWORK")
    val subImportText = c("btn_sub_import_paste", "Subscription Management", "subscriptions", "Import Pasted Links", Icons.Default.ContentPaste, "SubscriptionService", "MANAGE_NETWORK")

    // Knowledge & Link Intelligence
    val kbImportFile = c("btn_kb_import_file", "Knowledge Base", "knowledge", "Import PDF/TXT/DOCX/MD", Icons.Default.UploadFile, "KnowledgeEngine", "MANAGE_KNOWLEDGE")
    val kbAddNote = c("btn_kb_add_note", "Knowledge Base", "knowledge", "Save Note", Icons.Default.NoteAdd, "KnowledgeEngine", "MANAGE_KNOWLEDGE")
    val kbAddUrl = c("btn_kb_fetch_url", "Knowledge Base", "knowledge", "Extract & Index URL", Icons.Default.Link, "LinkIntelligence")
    val kbQueueSummary = c("btn_kb_queue_summary", "Knowledge Base", "knowledge", "Summarize URL via Queue", Icons.Default.QueuePlayNext, "QueueEngine")
    val kbSearch = c("btn_kb_search_memory", "Knowledge Base", "knowledge", "Search / RAG Retrieve", Icons.Default.ManageSearch, "KnowledgeEngine")
    val kbDeleteDoc = c("btn_kb_delete_doc", "Knowledge Base", "knowledge", "Delete Knowledge Doc", Icons.Default.Delete, "KnowledgeEngine", "MANAGE_KNOWLEDGE")
    val kbPurgeExpired = c("btn_kb_purge_expired", "Knowledge Base", "knowledge", "Purge Expired Memory", Icons.Default.AutoDelete, "KnowledgeEngine")
    val kbChangeScope = c("btn_kb_change_scope", "Knowledge Base", "knowledge", "Select Memory Scope", Icons.Default.Layers, "KnowledgeEngine")

    // Settings, Notifications, Admin, Developer
    val settingsThemeDark = c("btn_settings_theme_dark", "Settings", "settings", "Dark Theme", Icons.Default.DarkMode, "ZeroTrust")
    val settingsThemeLight = c("btn_settings_theme_light", "Settings", "settings", "Light Theme", Icons.Default.LightMode, "ZeroTrust")
    val settingsSaveNotif = c("btn_settings_save_notifications", "Settings", "settings", "Save Notification Settings", Icons.Default.NotificationsActive, "NotificationCenter")
    val settingsRequestNotifPerm = c("btn_settings_notif_permission", "Settings", "settings", "Grant Notification Permission", Icons.Default.Notifications, "NotificationCenter")
    val settingsSetPin = c("btn_settings_set_pin", "Settings", "settings", "Set Admin PIN", Icons.Default.Pin, "ZeroTrust", "MANAGE_SECURITY")
    val settingsUnlockAdmin = c("btn_settings_unlock_admin", "Settings", "settings", "Unlock Admin Session", Icons.Default.LockOpen, "ZeroTrust")
    val settingsLock = c("btn_settings_lock", "Settings", "settings", "Lock Session", Icons.Default.Lock, "ZeroTrust")
    val settingsClearAudit = c("btn_settings_export_logs", "Settings", "settings", "Share Audit Log Export", Icons.Default.Share, "ZeroTrust")
    val settingsScheduleWorkers = c("btn_settings_schedule_workers", "Settings", "settings", "Schedule Background Tasks", Icons.Default.Schedule, "WorkManager")

    val notifMarkAllRead = c("btn_notif_mark_all_read", "Notification History", "notifications", "Mark All Read", Icons.Default.MarkEmailRead, "NotificationCenter")
    val notifMarkOne = c("btn_notif_mark_read", "Notification History", "notifications", "Mark Read", Icons.Default.Done, "NotificationCenter")

    val adminTabSavePrompt = c("btn_admin_save_system_prompt", "Admin Panel", "admin", "Save System Prompt", Icons.Default.Save, "ZeroTrust", "READ_ADMIN_KNOWLEDGE")
    val adminExportDbInfo = c("btn_admin_refresh_storage", "Admin Panel", "admin", "Refresh Storage Metrics", Icons.Default.Storage, "ZeroTrust")
    val adminPruneQueue = c("btn_admin_prune_queue", "Admin Panel", "admin", "Clear Finished History (>30d)", Icons.Default.CleaningServices, "QueueEngine", "MANAGE_SECURITY")
    val adminTogglePersonaAdmin = c("btn_admin_toggle_persona_admin", "Admin Panel", "admin", "Toggle Persona Admin Knowledge", Icons.Default.AdminPanelSettings, "PersonaService", "READ_ADMIN_KNOWLEDGE")

    val devRunSelfTest = c("btn_dev_run_self_test", "Developer Mode", "developer", "Run Backend Self-Test", Icons.Default.Science, "QueueEngine")
    val devReverifyButtons = c("btn_dev_reverify_buttons", "Developer Mode", "developer", "Re-verify Button Bindings", Icons.Default.Verified, "NavigationController")
    val netGrantVpnPermission = c("btn_net_grant_vpn_permission", "Network Manager", "network", "Grant System VPN Permission", Icons.Default.VpnLock, "NetworkManagerService", "MANAGE_NETWORK")
    val settingsTestNotif = c("btn_settings_test_notification", "Settings", "settings", "Send Test Notification", Icons.Default.NotificationsActive, "NotificationCenter")
    val kbAskRag = c("btn_kb_ask_rag_ai", "Knowledge Base", "knowledge", "Answer with Local AI (RAG)", Icons.Default.Psychology, "QueueEngine")
    val devSeedDemoSite = c("btn_dev_test_local_page", "Developer Mode", "developer", "Load Local Test Page in Monitor", Icons.Default.BugReport, NAV)
    val netLoadMore = c("btn_net_load_more_servers", "Network Manager", "network", "Load More Servers", Icons.Default.ExpandMore, "SubscriptionService")
    val netSaveMasque = c("btn_net_save_masque", "Network Manager", "network", "Save MASQUE Endpoint", Icons.Default.Save, "NetworkManagerService", "MANAGE_NETWORK")
    val netSaveZeroTrust = c("btn_net_save_mtls", "Network Manager", "network", "Save Zero Trust mTLS", Icons.Default.Save, "NetworkManagerService", "MANAGE_NETWORK")
    val netExportServersJson = c("btn_net_export_all_servers", "Network Manager", "network", "Export All Servers JSON", Icons.Default.Share, "SubscriptionService")
    val kbAdminSaveNote = c("btn_admin_save_knowledge_note", "Admin Panel", "admin", "Save to Admin Knowledge", Icons.Default.AdminPanelSettings, "KnowledgeEngine", "READ_ADMIN_KNOWLEDGE")

    val engConnectProxy = c("btn_eng_connect_proxy", "Aether Engine", "aether_engine", "Start Proxy Only", Icons.Default.Router, "MultiEngineManager")
    val engConnectVpn = c("btn_eng_connect_vpn", "Aether Engine", "aether_engine", "Connect System VPN", Icons.Default.VpnKey, "MultiEngineManager")
    val engStop = c("btn_eng_stop", "Aether Engine", "aether_engine", "Stop Engine", Icons.Default.Stop, "MultiEngineManager")
    val engRouteAppTraffic = c("btn_eng_route_apps", "Aether Engine", "aether_engine", "Route App Traffic via Engine", Icons.Default.AltRoute, "NetworkManagerService")
    val engRefreshLogs = c("btn_eng_refresh_logs", "Aether Engine", "aether_engine", "Refresh Logs", Icons.Default.Refresh, "MultiEngineManager")

    val refAddSource = c("btn_ref_add_source", "References & Proactive", "references", "Add Reference Source", Icons.Default.Add, "BotManager")
    val refSyncNow = c("btn_ref_sync_now", "References & Proactive", "references", "Sync Source Now", Icons.Default.Sync, "BotManager")
    val refDeleteSource = c("btn_ref_del_source", "References & Proactive", "references", "Delete Reference Source", Icons.Default.Delete, "BotManager")
    val proSaveRule = c("btn_pro_save_rule", "References & Proactive", "references", "Save Proactive Rule", Icons.Default.Save, "BotManager")
    val proRunNow = c("btn_pro_run_now", "References & Proactive", "references", "Run Proactive Rule Now", Icons.Default.PlayArrow, "BotManager")
    val proDeleteRule = c("btn_pro_del_rule", "References & Proactive", "references", "Delete Proactive Rule", Icons.Default.Delete, "BotManager")

    val apiAddProfile = c("btn_api_add_profile", "API Providers", "api_providers", "Add API Provider", Icons.Default.Add, "LlmCompletionService")
    val apiSaveProfile = c("btn_api_save_profile", "API Providers", "api_providers", "Save API Profile", Icons.Default.Save, "LlmCompletionService")
    val apiTestProfile = c("btn_api_test_profile", "API Providers", "api_providers", "Test API Profile", Icons.Default.NetworkCheck, "LlmCompletionService")
    val apiDeleteProfile = c("btn_api_del_profile", "API Providers", "api_providers", "Delete API Profile", Icons.Default.Delete, "LlmCompletionService")
    val apiActivateProfile = c("btn_api_active_profile", "API Providers", "api_providers", "Set Active API", Icons.Default.CheckCircle, "LlmCompletionService")

    val termRun = c("btn_term_run", "Terminal", "terminal", "Run Command", Icons.Default.PlayArrow, "TerminalEngine")
    val termCancel = c("btn_term_cancel", "Terminal", "terminal", "Stop Command", Icons.Default.Stop, "TerminalEngine")
    val termClear = c("btn_term_clear", "Terminal", "terminal", "Clear Terminal", Icons.Default.ClearAll, "TerminalEngine")
    val termAiWrite = c("btn_term_ai_write", "Terminal", "terminal", "AI Write Command", Icons.Default.AutoAwesome, "LlmCompletionService")
    val wsNewFolder = c("btn_ws_new_folder", "Workspace", "workspace", "New Folder", Icons.Default.CreateNewFolder, "TerminalEngine")
    val wsNewFile = c("btn_ws_new_file", "Workspace", "workspace", "New File", Icons.Default.NoteAdd, "TerminalEngine")
    val wsSaveFile = c("btn_ws_save_file", "Workspace", "workspace", "Save File", Icons.Default.Save, "TerminalEngine")
    val wsDeleteFile = c("btn_ws_delete_file", "Workspace", "workspace", "Delete File", Icons.Default.Delete, "TerminalEngine")
    val wsShareFile = c("btn_ws_share_file", "Workspace", "workspace", "Share File", Icons.Default.Share, "TerminalEngine")
    val wsUp = c("btn_ws_up", "Workspace", "workspace", "Up Folder", Icons.Default.ArrowUpward, "TerminalEngine")

    // ---------------- v1.0.4 VPN Front, Proxy Engine, Active Discovery & Runtimes ----------------
    val vpnFrontCheckIp = ButtonContract("btn_vpn_front_check_ip", "VPN Front", "vpn_front", "Check Exit IP & Country", androidx.compose.material.icons.Icons.Default.Public, "Query current exit IP, country and ISP via active route", "IpIntelEngine", "force=true", "IP/country shown and globe marker updated")
    val vpnFrontCenterGlobe = ButtonContract("btn_vpn_center_globe", "VPN Front", "vpn_front", "Center Country on Globe", androidx.compose.material.icons.Icons.Default.MyLocation, "Rotate globe to current exit country", "IpIntelEngine", "lat/lon", "Globe centers on country coordinates")
    val vpnFrontConnectVpn = ButtonContract("btn_vpn_front_connect_vpn", "VPN Front", "vpn_front", "Connect System VPN", androidx.compose.material.icons.Icons.Default.VpnKey, "Start engine and route whole device TUN through it", "MultiEngineManager", "engine, options", "Engine SOCKS verified then TUN established")
    val vpnFrontConnectProxy = ButtonContract("btn_vpn_front_connect_proxy", "VPN Front", "vpn_front", "Start Proxy Only", androidx.compose.material.icons.Icons.Default.Router, "Start local SOCKS5 engine without system TUN", "MultiEngineManager", "engine, options", "Local SOCKS5 verified via HTTPS")
    val vpnFrontStop = ButtonContract("btn_vpn_front_stop", "VPN Front", "vpn_front", "Stop VPN / Engine", androidx.compose.material.icons.Icons.Default.Stop, "Stop engine and system VPN", "MultiEngineManager", "engine", "Engine and TUN stopped")
    val vpnFrontProxyButton = ButtonContract("btn_vpn_front_proxy_mode", "VPN Front", "vpn_front", "Start / Stop Proxy Mode", androidx.compose.material.icons.Icons.Default.Router, "Toggle independent Proxy-Only SOCKS5 mode", "MultiEngineManager", "engine, options", "Local SOCKS5 proxy toggles independently of System VPN")
    val vpnFrontTimezoneToggle = ButtonContract("btn_vpn_front_timezone_toggle", "VPN Front", "vpn_front", "Toggle IP Timezone Spoof", androidx.compose.material.icons.Icons.Default.Schedule, "App timezone follows exit IP when VPN is on", "TimezoneSpoofer", "enabled", "Timezone spoof on/off")
    val vpnFrontBestEngine = ButtonContract("btn_vpn_front_best_engine", "VPN Front", "vpn_front", "Auto-Pick Best Engine", androidx.compose.material.icons.Icons.Default.Bolt, "Probe engines and pick lowest latency + healthiest exit", "MultiEngineManager", "engine", "Best engine selected")
    val proxyInsideSave = ButtonContract("btn_proxy_inside_save", "VPN Front", "vpn_front", "Apply Inside Proxy", androidx.compose.material.icons.Icons.Default.Cable, "Parse, save and verify SOCKS5/HTTP/Telegram proxy", "ProxyEngine", "proxy string", "Proxy tested via HTTPS and applied to app HTTP")
    val proxyInsideVerify = ButtonContract("btn_proxy_inside_verify", "VPN Front", "vpn_front", "Verify Proxy Route", androidx.compose.material.icons.Icons.Default.NetworkCheck, "Run HTTPS trace through current proxy route", "ProxyEngine", "mode", "Latency, exit IP and country returned")
    val proxyOpenTelegram = ButtonContract("btn_proxy_open_telegram", "VPN Front", "vpn_front", "Open Inside Telegram", androidx.compose.material.icons.Icons.Default.Send, "Open tg://proxy or tg://socks deep link in Telegram app", "ProxyEngine", "tg:// or t.me link", "Telegram app opens proxy confirmation dialog")
    val proxyTotalToggle = ButtonContract("btn_proxy_total_toggle", "VPN Front", "vpn_front", "App Total Proxy", androidx.compose.material.icons.Icons.Default.ShieldMoon, "Route all app OkHttp + WebView browser through proxy", "ProxyEngine", "enabled", "Local HTTP bridge + WebView ProxyOverride applied")
    val huntGrantPerms = ButtonContract("btn_hunt_grant_perms", "Active AI Discovery", "active_search", "Grant Active Search Permissions", androidx.compose.material.icons.Icons.Default.VerifiedUser, "Authorize LLM web search, network tests and optional auto-import", "ActiveDiscoveryEngine", "web, test, autoImport", "Permissions stored and Active Search unlocked")
    val huntRevokePerms = ButtonContract("btn_hunt_revoke_perms", "Active AI Discovery", "active_search", "Revoke Permissions", androidx.compose.material.icons.Icons.Default.GppBad, "Revoke Active Search permissions and stop running search", "ActiveDiscoveryEngine", "none", "Permissions cleared")
    val huntStartFreeApi = ButtonContract("btn_hunt_start_free_api", "Active AI Discovery", "active_search", "Hunt Free AI APIs (LLM)", androidx.compose.material.icons.Icons.Default.AutoAwesome, "LLM plans queries and finds/tests free OpenAI-compatible APIs", "ActiveDiscoveryEngine", "FREE_AI_API", "Verified free API endpoints listed")
    val huntStartSub = ButtonContract("btn_hunt_start_sub", "Active AI Discovery", "active_search", "Hunt V2Ray Subscriptions", androidx.compose.material.icons.Icons.Default.TravelExplore, "LLM + web search for V2Ray subscriptions and verify nodes", "SubscriptionHunterEngine", "V2RAY_SUB", "Verified subscription feeds and reachable nodes listed")
    val huntCancel = ButtonContract("btn_hunt_cancel", "Active AI Discovery", "active_search", "Stop Search", androidx.compose.material.icons.Icons.Default.Stop, "Cancel active discovery run", "ActiveDiscoveryEngine", "job.cancel()", "Search stops immediately")
    val huntSaveApi = ButtonContract("btn_hunt_save_api", "Active AI Discovery", "active_search", "Save Free API Profile", androidx.compose.material.icons.Icons.Default.Save, "Save a verified free API endpoint into API Providers", "LlmCompletionService", "FoundFreeApi", "Profile persisted and optionally activated")
    val huntImportFeed = ButtonContract("btn_hunt_import_feed", "Active AI Discovery", "active_search", "Import Subscription", androidx.compose.material.icons.Icons.Default.Subscriptions, "Import a verified subscription URL into Subscription Management", "SubscriptionService", "name, url", "Subscription added and refreshed into nodes")
    val huntImportNodes = ButtonContract("btn_hunt_import_nodes", "Active AI Discovery", "active_search", "Import Reachable Links", androidx.compose.material.icons.Icons.Default.Download, "Import verified share links into server list", "SubscriptionService", "links text", "Nodes imported into network DB")
    val cacheClear = ButtonContract("btn_cache_clear", "Settings", "settings", "Clear Engine Cache", androidx.compose.material.icons.Icons.Default.CleaningServices, "Clear cached web search, subscriptions, API probes and IP intel", "CacheEngine", "clearAll()", "Cache cleared and memory freed")
    val modelStartEngine = ButtonContract("btn_model_start_engine", "Model Library", "models", "Start llama.cpp Engine", androidx.compose.material.icons.Icons.Default.Memory, "Initialize native llama.cpp runtime immediately", "ModelManagerService", "initEngine()", "Native llama.cpp backend ready and system info shown")
    val modelStopEngine = ButtonContract("btn_model_stop_engine", "Model Library", "models", "Stop llama.cpp Engine", androidx.compose.material.icons.Icons.Default.PowerSettingsNew, "Unload model and free llama.cpp context memory", "ModelManagerService", "unload()", "Model unloaded and RAM released")
    val modelOpenStorage = ButtonContract("btn_model_open_storage", "Model Library", "models", "Open Storage Folder", androidx.compose.material.icons.Icons.Default.FolderOpen, "Open Android system Files app to Download/models folders", "ModelManagerService", "ACTION_OPEN_DOCUMENT_TREE", "System Files picker opens at storage folder")
    val modelAllFilesPerm = ButtonContract("btn_model_all_files_perm", "Model Library", "models", "All Files Access (Path Import)", androidx.compose.material.icons.Icons.Default.FolderSpecial, "Open Android All Files Access settings for direct /sdcard path import", "ModelManagerService", "ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", "User can grant storage access for path-based import")
}
