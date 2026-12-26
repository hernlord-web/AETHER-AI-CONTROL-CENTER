package com.aether.controlcenter.ui.screens

import android.annotation.SuppressLint
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.monitor.ConditionGroup
import com.aether.controlcenter.monitor.MonitorSettingsStore
import com.aether.controlcenter.monitor.MonitorStrings
import com.aether.controlcenter.monitor.TargetDescriptor
import com.aether.controlcenter.monitor.parseSelectorPayload
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.MonitorViewModel
import com.aether.controlcenter.util.appJson
import com.aether.controlcenter.work.Scheduler
import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object MonitorLaunchBus { val pendingUrl = kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }

private val PickerGreen = Color(0xFF2E8B57)
private val PickerGreenBright = Color(0xFF34A853)

private class MonitorJsBridge(val onJson: (String) -> Unit) {
    @JavascriptInterface
    fun onCandidate(json: String) { onJson(json) }
}

private fun unwrapJs(raw: String?): String {
    if (raw.isNullOrBlank() || raw == "null") return ""
    return runCatching { appJson.decodeFromString<String>(raw) }.getOrDefault(raw)
}

private fun normalizeBrowserUrl(raw: String): String {
    val t = raw.trim()
    if (t.isBlank()) return "https://www.bing.com"
    if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("about:") || t.startsWith("data:")) return t
    return if (!t.contains(' ') && t.contains('.')) "https://$t"
    else "https://www.bing.com/search?q=${URLEncoder.encode(t, "UTF-8")}"
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebMonitorScreen(vm: MonitorViewModel) {
    val context = LocalContext.current
    val ext = LocalExtendedColors.current
    val sites by vm.sites.collectAsState()
    val changes by vm.recentChanges.collectAsState()
    val selectedSiteId by vm.selectedSiteId.collectAsState()
    val selectedTargets by vm.selectedTargets.collectAsState()
    val busy by vm.busy.collectAsState()
    val lastSummary by vm.lastSummary.collectAsState()
    val prefs by vm.monitorPrefs.collectAsState()
    val aiBusy by vm.aiBusy.collectAsState()
    val aiReply by vm.aiBrowserReply.collectAsState()

    val s = { key: String -> MonitorStrings.of(prefs.languageTag, key) }

    var tab by remember { mutableStateOf(0) }
    var urlText by remember { mutableStateOf("https://www.bing.com") }
    var currentUrl by remember { mutableStateOf(urlText) }
    var progress by remember { mutableStateOf(100) }
    var desktopMode by remember { mutableStateOf(false) }
    var selectMode by remember { mutableStateOf(false) }
    var selectedItems by remember { mutableStateOf<List<Pair<TargetDescriptor, Boolean>>>(emptyList()) }
    var showHelp by remember { mutableStateOf(false) }
    var boxMode by remember { mutableStateOf(false) }
    var aiBarOpen by remember { mutableStateOf(false) }
    var aiInput by remember { mutableStateOf("") }
    // Capture-area state: the selected rectangle (page coords) that will be captured.
    var areaLabel by remember { mutableStateOf("") }
    var areaStep by remember { mutableStateOf(24) }
    var areaScale by remember { mutableStateOf(1) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val bridgeJs = remember { context.assets.open("selector_bridge.js").bufferedReader().use { it.readText() } }
    val tzSpoofer = remember { runCatching { (context.applicationContext as? com.aether.controlcenter.AetherApplication)?.graph?.timezoneSpoofer }.getOrNull() }
    fun injectTimezone(v: WebView) {
        val sp = tzSpoofer ?: return
        runCatching { if (sp.enabled) v.evaluateJavascript(sp.webViewTimezoneJs(), null) }
    }

    fun applySelectionJson(json: String) {
        val parsed = parseSelectorPayload(json)
        if (parsed.isNotEmpty() || json.contains("\"selected\":[]")) selectedItems = parsed
    }
    val currentApply = rememberUpdatedState(::applySelectionJson)

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.mediaPlaybackRequiresUserGesture = true
            // Standard Chrome UA instead of Android WebView '; wv)' UA — search engines (Bing/DuckDuckGo/Brave)
            // block or serve bot challenges to the default WebView UA.
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            @Suppress("DEPRECATION")
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
    }
    val currentSelectMode = rememberUpdatedState(selectMode)

    LaunchedEffect(Unit) {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                if (u != null) { currentUrl = u; urlText = u }
                progress = 15
            }
            override fun onPageFinished(view: WebView?, u: String?) {
                if (u != null) { currentUrl = u; urlText = u }
                progress = 100
                if (currentSelectMode.value) {
                    view?.evaluateJavascript(bridgeJs) {}
                    view?.evaluateJavascript("window.__aether && window.__aether.enable(true);", null)
                }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                if (u != null) { currentUrl = u; urlText = u }
                progress = 15
            }
            override fun onPageFinished(view: WebView?, u: String?) {
                if (u != null) { currentUrl = u; urlText = u }
                progress = 100
                // Spoof the JS timezone to the VPN exit-IP timezone (per-page injection).
                view?.let { v -> injectTimezone(v) }
                if (currentSelectMode.value) {
                    view?.evaluateJavascript(bridgeJs) {}
                    view?.evaluateJavascript("window.__aether && window.__aether.enable(true);", null)
                }
            }
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                // Prevent whole-app crash if WebView renderer is OOM-killed while a large GGUF model is loaded.
                return try {
                    (view?.parent as? ViewGroup)?.removeView(view)
                    view?.destroy()
                    true
                } catch (_: Exception) { true }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
        }
        webView.addJavascriptInterface(MonitorJsBridge { json ->
            mainHandler.post {
                if (currentSelectMode.value) currentApply.value(json)
            }
        }, "AetherBridge")
        webView.loadUrl(urlText)
    }

    LaunchedEffect(Unit) {
        MonitorLaunchBus.pendingUrl.collect { u ->
            if (!u.isNullOrBlank()) {
                MonitorLaunchBus.pendingUrl.value = null
                tab = 0
                selectMode = false
                urlText = u
                currentUrl = u
                webView.loadUrl(u)
            }
        }
    }

    LaunchedEffect(selectMode) {
        if (selectMode) {
            webView.evaluateJavascript(bridgeJs) {
                webView.evaluateJavascript("window.__aether.enable(true); window.__aether.enableBox($boxMode);", null)
            }
        } else {
            webView.evaluateJavascript("window.__aether && window.__aether.enable(false);", null)
        }
    }

    fun evalJs(js: String, cb: (String) -> Unit = {}) {
        webView.evaluateJavascript(js) { raw -> cb(unwrapJs(raw)) }
    }

    fun enterSelectMode() {
        selectedItems = emptyList()
        areaLabel = ""
        boxMode = false
        tab = 0
        selectMode = true
    }

    fun exitSelectMode() {
        selectMode = false
        boxMode = false
        areaLabel = ""
        evalJs("if (window.__aether) { window.__aether.enableBox(false); window.__aether.resetAll(); window.__aether.enable(false); }")
    }

    /** Reads the area label/step from a bridge JSON response {label, step, area}. */
    fun applyAreaJson(json: String) {
        val o = runCatching { appJson.parseToJsonElement(json).jsonObject }.getOrNull() ?: return
        o["label"]?.jsonPrimitive?.contentOrNull?.let { areaLabel = it }
        o["step"]?.jsonPrimitive?.intOrNull?.let { areaStep = it }
        (o["area"] as? JsonObject)?.let { areaLabel = "${it["w"]?.jsonPrimitive?.intOrNull ?: 0}×${it["h"]?.jsonPrimitive?.intOrNull ?: 0}" }
        applySelectionJson(json)
    }

    /** Confirm: if an area is drawn, capture ONLY its content and save it as a single text target. */
    fun confirmPickerTop() {
        if (selectedItems.isNotEmpty()) {
            evalJs("document.documentElement.outerHTML") { domHtml ->
                vm.savePickedTargetsAutoSite(currentUrl, currentUrl, selectedItems, liveDomHtml = domHtml.ifBlank { null }) { boxMode = false; exitSelectMode() }
            }
        } else {
            evalJs("(window.__aether ? window.__aether.getState() : '{\"selected\":[]}')") { stJson ->
                val fromJs = parseSelectorPayload(stJson)
                selectedItems = fromJs
                evalJs("document.documentElement.outerHTML") { domHtml ->
                    vm.savePickedTargetsAutoSite(currentUrl, currentUrl, fromJs, liveDomHtml = domHtml.ifBlank { null }) { boxMode = false; exitSelectMode() }
                }
            }
        }
    }

    fun confirmAreaCapture() {
        if (areaLabel.isNotBlank()) {
            evalJs("(window.__aether ? window.__aether.captureAreaContent() : '{}')") { capJson ->
                val cap = runCatching { appJson.parseToJsonElement(capJson).jsonObject }.getOrNull()
                val text = cap?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val area = cap?.get("area") as? JsonObject
                val desc = TargetDescriptor(
                    cssSelector = "#__aether_area_capture",
                    textFingerprint = text.take(200),
                    previewText = text.take(240),
                    tagName = "area",
                    domPath = "capture-area ${areaLabel}"
                )
                val items = if (text.isNotBlank()) listOf(desc to false) else selectedItems
                evalJs("document.documentElement.outerHTML") { domHtml ->
                    vm.savePickedTargetsAutoSite(currentUrl, currentUrl, items, liveDomHtml = domHtml.ifBlank { null }) {
                        boxMode = false
                        exitSelectMode()
                    }
                    if (items.isEmpty()) vm.showLocalHint("Nothing selectable inside the area — enlarge it with +")
                }
            }
        } else {
            confirmPickerTop()
        }
    }

    val ringtoneLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri: Uri? = res.data?.let {
            if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            else @Suppress("DEPRECATION") it.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        if (uri != null) {
            val title = runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull() ?: "Custom Ringtone"
            vm.updateMonitorPrefs { it.copy(ringtoneUri = uri.toString(), ringtoneTitle = title) }
        }
    }

    var settingsDialog by remember { mutableStateOf<String?>(null) } // lang, net, wifi, mobile
    var manualTargetSite by remember { mutableStateOf<MonitorSiteEntity?>(null) }
    var addSiteOpen by remember { mutableStateOf(false) }

    settingsDialog?.let { which ->
        AlertDialog(
            onDismissRequest = { settingsDialog = null },
            title = {
                Text(
                    when (which) {
                        "lang" -> s("choose_lang"); "net" -> s("auto_checks")
                        "wifi" -> s("freq_wifi"); else -> s("freq_mobile")
                    }
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when (which) {
                        "lang" -> MonitorSettingsStore.LANGUAGES.forEach { (tag, native, _) ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    vm.updateMonitorPrefs { p -> p.copy(languageTag = tag) }; settingsDialog = null
                                }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = prefs.languageTag == tag, onClick = null)
                                Spacer(Modifier.width(10.dp)); Text(native)
                            }
                        }
                        "net" -> listOf("WIFI_AND_MOBILE" to s("net_wifi_mobile"), "WIFI_ONLY" to s("net_wifi_only"), "MANUAL" to s("net_manual")).forEach { (key, label) ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    vm.updateMonitorPrefs { p -> p.copy(networkMode = key) }; settingsDialog = null
                                }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = prefs.networkMode == key, onClick = null)
                                Spacer(Modifier.width(10.dp)); Text(label)
                            }
                        }
                        else -> MonitorSettingsStore.INTERVAL_OPTIONS.forEach { (mins, label) ->
                            val curVal = if (which == "wifi") prefs.wifiIntervalMinutes else prefs.mobileIntervalMinutes
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    vm.updateMonitorPrefs { p -> if (which == "wifi") p.copy(wifiIntervalMinutes = mins) else p.copy(mobileIntervalMinutes = mins) }
                                    settingsDialog = null
                                }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = curVal == mins, onClick = null)
                                Spacer(Modifier.width(10.dp)); Text(label)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { settingsDialog = null }) { Text("Close") } }
        )
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text(s("select_area")) },
            text = { Text(s("pick_help")) },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("OK") } }
        )
    }

    manualTargetSite?.let { site ->
        var lbl by remember { mutableStateOf("") }
        var css by remember { mutableStateOf("") }
        var kind by remember { mutableStateOf("TEXT") }
        AlertDialog(
            onDismissRequest = { manualTargetSite = null },
            title = { Text("Add CSS Target • ${site.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputField(lbl, { lbl = it }, "Label (e.g. Product price)")
                    InputField(css, { css = it }, "CSS selector (e.g. .price, h2 > span)")
                    ChoiceChips(listOf("TEXT" to "Text", "HTML" to "HTML", "ATTR" to "Link (href)", "IMAGE" to "Image"), kind, { kind = it })
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.monManualTarget.copy(id = "btn_mon_manual_save_${site.id.take(8)}"), enabled = css.isNotBlank()) {
                    vm.addManualTarget(site.id, lbl, css, kind, 0, null)
                    manualTargetSite = null
                }, textOverride = "Add Target")
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { manualTargetSite = null }) }
        )
    }

    if (addSiteOpen) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var interval by remember { mutableStateOf(prefs.wifiIntervalMinutes.toString()) }
        var notify by remember { mutableStateOf(prefs.notifyOnChanges) }
        AlertDialog(
            onDismissRequest = { addSiteOpen = false },
            title = { Text("Add Website to Monitor") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputField(name, { name = it }, "Website name")
                    InputField(url, { url = it }, "https://example.com/page")
                    InputField(interval, { interval = it.filter { c -> c.isDigit() } }, "Check interval minutes")
                    ToggleSwitch("Notify on changes", notify, { notify = it })
                    Text("Tip: for JavaScript-heavy sites like YouTube, open the page in Browser → Select Area to pick rendered items, and use JS DOM Check.", style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.monSaveSite, enabled = url.isNotBlank()) {
                    vm.addSite(name, url, interval.toIntOrNull() ?: prefs.wifiIntervalMinutes, notify)
                    addSiteOpen = false
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { addSiteOpen = false }) }
        )
    }

    CompositionLocalProvider(LocalLayoutDirection provides (if (prefs.isRtl && tab == 3) LayoutDirection.Rtl else LayoutDirection.Ltr)) {
        Column(Modifier.fillMaxSize()) {
            if (!selectMode) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(s("tab_browser"), maxLines = 1, style = MaterialTheme.typography.labelMedium) })
                    Tab(selected = tab == 1, onClick = { tab = 1; if (selectedSiteId == null && sites.isNotEmpty()) vm.selectSite(sites.first().id) }, text = { Text(s("tab_monitors"), maxLines = 1, style = MaterialTheme.typography.labelMedium) })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(s("tab_activity"), maxLines = 1, style = MaterialTheme.typography.labelMedium) })
                    Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text(s("tab_settings"), maxLines = 1, style = MaterialTheme.typography.labelMedium) })
                }
            }

            if (tab == 0) {
                // ================= WebAlert-style browser + picker =================
                Column(Modifier.fillMaxSize()) {
                    if (selectMode) {
                        // ---- "Select the Area" header with ✓ confirm (real top bar — no tabs above it) ----
                        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { exitSelectMode() }, modifier = Modifier.testTag(BC.monCancelSelection.id)) {
                                    Icon(Icons.Default.Close, contentDescription = "Cancel selection")
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(s("select_area"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Text(s("what_matters"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { showHelp = true }) {
                                    Icon(Icons.Default.HelpOutline, contentDescription = "Help", tint = MaterialTheme.colorScheme.primary)
                                }
                                Surface(
                                    shape = RoundedCornerShape(50), color = PickerGreenBright,
                                    modifier = Modifier.size(44.dp).testTag(BC.monConfirmSelection.id).clickable { confirmAreaCapture() }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Check, contentDescription = "Confirm", tint = Color.White, modifier = Modifier.size(28.dp))
                                    }
                                }
                            }
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp), color = PickerGreenBright)
                    } else {
                        // ---- Clean address bar: [back] [url field] [go]  + thin progress bar ----
                        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) {
                            Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    IconButton(onClick = { if (webView.canGoBack()) webView.goBack() }, modifier = Modifier.size(40.dp).testTag("mon_btn_back")) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(22.dp))
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(22.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp)) {
                                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Spacer(Modifier.width(6.dp))
                                            OutlinedTextField(
                                                value = urlText,
                                                onValueChange = { urlText = it },
                                                singleLine = true,
                                                placeholder = { Text("Search or type URL", style = MaterialTheme.typography.bodySmall) },
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = Color.Transparent,
                                                    unfocusedBorderColor = Color.Transparent,
                                                    focusedContainerColor = Color.Transparent,
                                                    unfocusedContainerColor = Color.Transparent
                                                ),
                                                textStyle = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.weight(1f).testTag("mon_url_input")
                                            )
                                            if (urlText.isNotBlank()) {
                                                IconButton(onClick = { urlText = "" }, modifier = Modifier.size(28.dp)) {
                                                    Icon(Icons.Default.Clear, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                                                }
                                            }
                                            TextButton(
                                                onClick = { webView.loadUrl(normalizeBrowserUrl(urlText)) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.testTag(BC.monBrowserGo.id)
                                            ) { Text("Go", fontWeight = FontWeight.Bold) }
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            desktopMode = !desktopMode
                                            webView.settings.userAgentString = if (desktopMode) "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" else "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                                            webView.reload()
                                        },
                                        modifier = Modifier.size(40.dp).testTag("mon_btn_desktop")
                                    ) {
                                        Icon(if (desktopMode) Icons.Default.PhoneAndroid else Icons.Default.Computer, contentDescription = "Desktop mode", modifier = Modifier.size(20.dp), tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().height(2.dp))
                            }
                        }
                    }

                    // Shared WebView slot (same position across selectMode toggles)
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        AndroidView(
                            factory = {
                                (webView.parent as? ViewGroup)?.removeView(webView)
                                webView
                            },
                            update = { _ -> },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (selectMode) {
                        // ---- Bottom action bar (WebAlert-style): status line, pick actions, draw area, confirm ----
                        Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        when {
                                            selectedItems.size == 1 -> "1 element selected"
                                            selectedItems.size > 1 -> "${selectedItems.size} elements selected"
                                            areaLabel.isNotBlank() -> "Area $areaLabel px"
                                            else -> "Tap an element on the page, or draw an area"
                                        },
                                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = PickerGreenBright
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(onClick = { evalJs("window.__aether && window.__aether.undo()") { selectedItems = parseSelectorPayload(it) } }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Undo", style = MaterialTheme.typography.labelSmall) }
                                        TextButton(onClick = { evalJs("window.__aether && window.__aether.clear()") { selectedItems = emptyList(); areaLabel = "" } }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Clear", style = MaterialTheme.typography.labelSmall) }
                                    }
                                }
                                // Expand selection · Include similar · Choose this (only when something is picked)
                                if (selectedItems.isNotEmpty() || areaLabel.isNotBlank()) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        PickerActionChip(Icons.Default.UnfoldMore, s("expand"), BC.monExpand.id, Modifier.weight(1f)) {
                                            evalJs("(window.__aether ? window.__aether.expandSelection() : '{\"selected\":[]}')") { res -> applySelectionJson(res) }
                                        }
                                        PickerActionChip(Icons.Default.LibraryAdd, s("similar"), BC.monSimilar.id, Modifier.weight(1f)) {
                                            evalJs("(window.__aether ? window.__aether.commitSimilar() : '{\"selected\":[]}')") { res -> applySelectionJson(res) }
                                        }
                                        PickerActionChip(Icons.Default.Check, s("choose"), BC.monChooseThis.id, Modifier.weight(1f)) {
                                            evalJs("(window.__aether ? window.__aether.chooseThis() : '{\"selected\":[]}')") { res -> applySelectionJson(res) }
                                        }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                                    FilterChip(
                                        selected = boxMode,
                                        onClick = {
                                            boxMode = !boxMode
                                            evalJs("window.__aether && window.__aether.enableBox(${boxMode});")
                                        },
                                        label = { Text(if (boxMode) "Drag a box on the page" else "Draw area", style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.testTag("monBoxModeChip")
                                    )
                                    if (areaLabel.isNotBlank()) {
                                        IconButton(onClick = { evalJs("window.__aether && window.__aether.shrinkArea()") { res -> applyAreaJson(res) } }, modifier = Modifier.size(36.dp).testTag("monAreaMinus")) { Icon(Icons.Default.Remove, contentDescription = "Smaller area", modifier = Modifier.size(18.dp)) }
                                        Text("$areaLabel px", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        IconButton(onClick = { evalJs("window.__aether && window.__aether.growArea()") { res -> applyAreaJson(res) } }, modifier = Modifier.size(36.dp).testTag("monAreaPlus")) { Icon(Icons.Default.Add, contentDescription = "Larger area", modifier = Modifier.size(18.dp)) }
                                    }
                                    Spacer(Modifier.weight(1f))
                                    Button(
                                        onClick = { confirmAreaCapture() },
                                        enabled = selectedItems.isNotEmpty() || areaLabel.isNotBlank(),
                                        modifier = Modifier.height(40.dp).testTag("monBottomConfirm"),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = PickerGreenBright, contentColor = Color.White)
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Confirm", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    } else {
                        // ---- Normal browser action row (compact) + AI browser bar ----
                        Surface(tonalElevation = 2.dp) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(
                                        onClick = { enterSelectMode() },
                                        modifier = Modifier.weight(1f).height(42.dp).testTag(BC.monSelectArea.id),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = PickerGreenBright, contentColor = Color.White)
                                    ) {
                                        Icon(Icons.Default.TouchApp, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(s("select_area"), fontWeight = FontWeight.Bold)
                                    }
                                    IconButton(
                                        onClick = { aiBarOpen = !aiBarOpen },
                                        modifier = Modifier.size(42.dp).testTag("mon_btn_ai")
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = "AI browse", tint = if (aiBarOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    IconButton(
                                        onClick = {
                                            evalJs("document.documentElement.outerHTML") { html ->
                                                val site = sites.firstOrNull { it.id == selectedSiteId } ?: sites.firstOrNull { currentUrl.startsWith(it.url.trimEnd('/')) }
                                                if (html.isBlank()) vm.showLocalHint("Page HTML not ready yet") else if (site != null) vm.checkViaBrowserDom(site.id, html) else vm.saveBrowserHtmlAsSite(currentUrl, html)
                                            }
                                        },
                                        enabled = busy == null,
                                        modifier = Modifier.size(42.dp).testTag(BC.monCheckBrowserDom.id)
                                    ) {
                                        Icon(Icons.Default.FactCheck, contentDescription = "DOM check here", tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                lastSummary?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                if (aiBarOpen) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedTextField(
                                            value = aiInput, onValueChange = { aiInput = it },
                                            placeholder = { Text("AI browse: e.g. search noita on YouTube and summarize…") },
                                            singleLine = true, modifier = Modifier.weight(1f).testTag("ai_browser_input"),
                                            textStyle = MaterialTheme.typography.bodySmall
                                        )
                                        PrimaryButton(
                                            action(BC.studioRun.copy(id = "btn_ai_browser_run"), enabled = aiInput.isNotBlank() && !aiBusy, loading = aiBusy) {
                                                val promptToSend = aiInput
                                                val jscode = """(function(){try{return JSON.stringify({title:document.title,text:(document.body?document.body.innerText:'').substring(0,6500),links:Array.from(document.querySelectorAll('a,button')).slice(0,70).map(function(e,i){return (i+1)+': '+((e.innerText||e.value||'').trim().replace(/\s+/g,' ').substring(0,90))+(e.href?(' -> '+e.href):'')}).join('\n')})}catch(err){return '{}'}})()"""
                                                evalJs(jscode) { jsonStr ->
                                                    val obj = runCatching { appJson.parseToJsonElement(jsonStr).jsonObject }.getOrNull()
                                                    val title = obj?.get("title")?.jsonPrimitive?.contentOrNull ?: ""
                                                    val text = obj?.get("text")?.jsonPrimitive?.contentOrNull ?: ""
                                                    val links = obj?.get("links")?.jsonPrimitive?.contentOrNull ?: ""
                                                    vm.runAiBrowser(promptToSend, currentUrl, title, text, links) { cmd ->
                                                        mainHandler.post { executeAiAction(webView, cmd, urlText) }
                                                    }
                                                }
                                            },
                                            textOverride = "Ask"
                                        )
                                    }
                                    aiReply?.let { reply ->
                                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                                            SelectionContainer {
                                                Text(reply, modifier = Modifier.fillMaxWidth().heightIn(max = 130.dp).verticalScroll(rememberScrollState()).padding(8.dp), style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

            } else if (tab == 1) {
                // ---- Monitors tab ----
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        DashboardCard("Monitored Websites (${sites.size})") {
                            Text("HTTP checks fetch HTML directly (respecting robots.txt). JS DOM Check renders JavaScript pages in a real WebView — ideal for YouTube, React/Vue apps and dynamic prices.", style = MaterialTheme.typography.bodySmall)
                            FlowRowCompact {
                                PrimaryButton(action(BC.monAddSite) { addSiteOpen = true })
                                SecondaryButton(action(BC.monCheckNow) { Scheduler.runMonitorCheckNow(context); vm.checkAllDueNow() }, textOverride = "Check All Due Now")
                            }
                            if (selectedSiteId != null) {
                                FlowRowCompact {
                                    SecondaryButton(action(BC.monManualTarget) { sites.firstOrNull { it.id == selectedSiteId }?.let { manualTargetSite = it } }, textOverride = "Add CSS Target")
                                }
                            }
                        }
                    }
                    if (sites.isEmpty()) item { EmptyState("No websites monitored yet", "Add a website here or tap Select Area in Browser to point-and-click elements to track.") }
                    items(sites, key = { it.id }) { site ->
                        val expanded = selectedSiteId == site.id
                        val targets = if (expanded) selectedTargets else emptyList()
                        DashboardCard(
                            title = site.name,
                            headerTrailing = { StatusBadge(site.lastStatus, statusColor(site.lastStatus)) },
                            modifier = Modifier.clickable { vm.selectSite(if (expanded) null else site.id) }
                        ) {
                            Text(site.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text("Every ${site.intervalMinutes} min • notify ${if (site.notifyOnChange) "on" else "off"} • ${if (site.active) "active" else "paused"}", style = MaterialTheme.typography.labelSmall)
                            site.lastError?.let { ErrorState(it) }
                            FlowRowCompact {
                                PrimaryButton(action(BC.monCheckNow.forItem(site.id), loading = busy == "check" && expanded) { vm.checkSite(site.id) }, textOverride = "Check Now")
                                SecondaryButton(action(BC.monCheckBrowserDom.forItem("hd_${site.id}"), loading = busy == "headless") { vm.checkSiteHeadless(site, desktop = desktopMode) }, textOverride = "JS DOM Check")
                                SecondaryButton(action(BC.monBrowserGo.forItem(site.id)) { urlText = site.url; currentUrl = site.url; webView.loadUrl(site.url); tab = 0 }, textOverride = "Open in Browser")
                            }
                            FlowRowCompact {
                                SecondaryButton(action(BC.monSelectArea.forItem("pick_${site.id}")) {
                                    vm.selectSite(site.id); urlText = site.url; currentUrl = site.url; webView.loadUrl(site.url); enterSelectMode()
                                }, textOverride = "Open & Pick Area")
                                SecondaryButton(action(BC.monToggleSite.forItem(site.id)) { vm.saveSite(site.copy(active = !site.active)) }, textOverride = if (site.active) "Pause" else "Resume")
                                DangerButton(action(BC.monDeleteSite.forItem(site.id)) { vm.deleteSite(site) }, textOverride = "Remove")
                            }
                            if (expanded) {
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                Text("Targets (${targets.size}) — tap website to collapse", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                if (targets.isEmpty()) Text("No targets yet. Use Open & Pick Area or Add CSS Target.", style = MaterialTheme.typography.labelSmall)
                                targets.forEach { t ->
                                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                                        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(t.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                                StatusBadge(if (!t.lastFound && t.currentHash.isNotBlank()) "NOT FOUND" else if (t.currentHash.isBlank()) "NO BASELINE" else "OK", if (!t.lastFound && t.currentHash.isNotBlank()) MaterialTheme.colorScheme.error else ext.success)
                                            }
                                            Text(t.cssSelector, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                            if (t.currentValue.isNotBlank()) Text("Value: ${t.currentValue.take(160)}", style = MaterialTheme.typography.bodySmall)
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Exclude", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                                                Switch(checked = t.isExcluded, onCheckedChange = { vm.toggleExclude(t) }, modifier = Modifier.size(32.dp))
                                                Spacer(Modifier.width(12.dp))
                                                TextButton(onClick = { vm.deleteTarget(t) }) { Text("Delete", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(4.dp))
                                }
                            }
                        }
                    }
                }
            } else if (tab == 2) {
                // ---- Activity tab ----
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (changes.isEmpty()) item { EmptyState("No change events yet", "Changes to monitored targets and 'Target Not Found' transitions appear here with diffs.") }
                    items(changes, key = { it.id }) { ev ->
                        val siteName = sites.firstOrNull { it.id == ev.siteId }?.name ?: ev.siteId.take(8)
                        DashboardCard(title = ev.summary.take(90), headerTrailing = { StatusBadge(if (ev.notified) "ALERTED" else "LOGGED", if (ev.notified) ext.warning else MaterialTheme.colorScheme.onSurfaceVariant) }) {
                            Text(siteName + " • " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ev.createdAt)), style = MaterialTheme.typography.labelSmall)
                            if (ev.previousValue.isNotBlank()) Text("Before: ${ev.previousValue.take(200)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            if (ev.newValue.isNotBlank()) Text("Now: ${ev.newValue.take(200)}", style = MaterialTheme.typography.bodySmall, color = ext.success)
                        }
                    }
                }
            } else {
                // ---- Settings tab matching Screenshot 1 ----
                val languageLabel = MonitorSettingsStore.LANGUAGES.firstOrNull { it.first == prefs.languageTag }?.second ?: "English"
                val networkLabel = when (prefs.networkMode) {
                    "WIFI_ONLY" -> s("net_wifi_only")
                    "MANUAL" -> s("net_manual")
                    else -> s("net_wifi_mobile")
                }
                val defaultRingTitle = MonitorSettingsStore.LANGUAGES.firstOrNull { it.first == prefs.languageTag }?.third ?: "Default (Alpha)"

                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        SettingsHeaderRow(title = s("choose_lang"))
                        ClickableSettingRow(value = languageLabel, onClick = { settingsDialog = "lang" }, testTag = "mon_lang_row")
                    }
                    item {
                        SettingsHeaderRow(title = s("auto_checks"))
                        ClickableSettingRow(value = networkLabel, onClick = { settingsDialog = "net" }, testTag = "mon_auto_net_row")
                        CheckboxSettingRow(label = s("standby"), checked = prefs.standbyChecks, onChange = { v -> vm.updateMonitorPrefs { it.copy(standbyChecks = v) } }, tag = "mon_standby_cb")
                        CheckboxSettingRow(label = s("anon"), checked = prefs.anonymousReports, onChange = { v -> vm.updateMonitorPrefs { it.copy(anonymousReports = v) } }, tag = "mon_anon_cb")
                    }
                    item {
                        SettingsHeaderRow(title = s("check_interval"))
                        ClickableSettingRow(title = s("freq_wifi"), value = MonitorSettingsStore.intervalLabel(prefs.wifiIntervalMinutes), onClick = { settingsDialog = "wifi" }, testTag = "mon_freq_wifi_row")
                        ClickableSettingRow(title = s("freq_mobile"), value = MonitorSettingsStore.intervalLabel(prefs.mobileIntervalMinutes), onClick = { settingsDialog = "mobile" }, testTag = "mon_freq_mobile_row")
                    }
                    item {
                        SettingsHeaderRow(title = s("notifications"))
                        CheckboxSettingRow(label = s("notify_changes"), checked = prefs.notifyOnChanges, onChange = { v -> vm.updateMonitorPrefs { it.copy(notifyOnChanges = v) } }, tag = "mon_notify_changes_cb")
                        ClickableSettingRow(
                            title = s("ringtone"),
                            value = prefs.ringtoneTitle.ifBlank { defaultRingTitle },
                            onClick = {
                                val intent = android.content.Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, s("ringtone"))
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                    val cur = prefs.ringtoneUri
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, when {
                                        cur.isBlank() || cur == "default" -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                                        else -> Uri.parse(cur)
                                    })
                                }
                                runCatching { ringtoneLauncher.launch(intent) }
                            },
                            testTag = "mon_ringtone_row"
                        )
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { vm.updateMonitorPrefs { it.copy(ringtoneUri = "", ringtoneTitle = defaultRingTitle) } }) { Text("Reset to ${defaultRingTitle}", style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsHeaderRow(title: String) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

@Composable
private fun ClickableSettingRow(title: String? = null, value: String, onClick: () -> Unit, testTag: String) {
    Surface(modifier = Modifier.fillMaxWidth().testTag(testTag).clickable { onClick() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (title != null) Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(value, style = if (title != null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge, color = if (title != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CheckboxSettingRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    Surface(modifier = Modifier.fillMaxWidth().testTag(tag).clickable { onChange(!checked) }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Checkbox(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag("${tag}_box"))
        }
    }
}

/** Bottom-bar action chip used inside the area picker (Expand / Similar / Choose this). */
@Composable
private fun PickerActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = PickerGreenBright.copy(alpha = 0.14f),
        border = androidx.compose.foundation.BorderStroke(1.dp, PickerGreenBright),
        modifier = modifier.height(40.dp).testTag(tag).clickable { onClick() }
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = label, tint = PickerGreenBright, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

private fun executeAiAction(webView: WebView, cmd: String, fallbackQuery: String) {
    val parts = cmd.trim().split(" ", limit = 2)
    val verb = parts.getOrElse(0) { "" }.uppercase()
    val arg = parts.getOrElse(1) { "" }.trim()
    when (verb) {
        "OPEN" -> if (arg.isNotBlank()) webView.loadUrl(normalizeBrowserUrl(arg))
        "SEARCH" -> webView.loadUrl("https://html.duckduckgo.com/?q=${URLEncoder.encode(arg.ifBlank { fallbackQuery }, "UTF-8")}")
        "BACK" -> if (webView.canGoBack()) webView.goBack()
        "SCROLL" -> webView.evaluateJavascript("window.scrollBy(0, ${arg.toIntOrNull() ?: 600});", null)
        "CLICK_TEXT" -> {
            val esc = arg.replace("\\", "\\\\").replace("'", "\\'")
            val js = """(function(){var t='$esc'.toLowerCase();var els=Array.from(document.querySelectorAll('a,button,[role="button"],input[type="submit"]'));var f=els.find(function(e){var x=((e.innerText||e.value||e.getAttribute('aria-label')||'')).trim().toLowerCase();return x===t})||els.find(function(e){var x=((e.innerText||e.value||e.getAttribute('aria-label')||'')).trim().toLowerCase();return t.length>1&&x.indexOf(t)>=0});if(f){f.click();return 'clicked'}return 'not-found'})()"""
            webView.evaluateJavascript(js, null)
        }
    }
}

// Small local extensions on MonitorViewModel via public APIs to avoid changing signatures elsewhere
private fun MonitorViewModel.showLocalHint(msg: String) {
    com.aether.controlcenter.ui.ToastBus.messages.tryEmit(msg)
}
