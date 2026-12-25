package com.aether.controlcenter.ui.screens

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.aether.controlcenter.data.db.MonitorSiteEntity
import com.aether.controlcenter.data.db.MonitorTargetEntity
import com.aether.controlcenter.data.db.SnapshotEntity
import com.aether.controlcenter.monitor.ConditionGroup
import com.aether.controlcenter.monitor.ConditionRule
import com.aether.controlcenter.monitor.TargetDescriptor
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.ButtonCatalog
import com.aether.controlcenter.ui.action
import com.aether.controlcenter.ui.components.*
import com.aether.controlcenter.ui.components.IconButton as AetherIconButton
import com.aether.controlcenter.ui.forItem
import com.aether.controlcenter.ui.theme.LocalExtendedColors
import com.aether.controlcenter.ui.vm.MonitorViewModel
import com.aether.controlcenter.util.appJson
import kotlinx.serialization.json.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class AetherJsBridge(
    private val onSelectedJson: (String) -> Unit
) {
    @JavascriptInterface
    fun onCandidate(json: String) {
        onSelectedJson(json)
    }
}

private fun unwrapJsString(raw: String?): String {
    if (raw.isNullOrBlank() || raw == "null") return ""
    return runCatching { appJson.decodeFromString<String>(raw) }.getOrDefault(raw)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebMonitorScreen(vm: MonitorViewModel) {
    val sites by vm.sites.collectAsState()
    val selectedSiteId by vm.selectedSiteId.collectAsState()
    val targets by vm.selectedTargets.collectAsState()
    val changes by vm.recentChanges.collectAsState()
    val snapshots by vm.snapshots.collectAsState()
    val activeSnapTarget by vm.activeSnapshotTarget.collectAsState()
    val busy by vm.busy.collectAsState()
    val lastSummary by vm.lastSummary.collectAsState()
    val ext = LocalExtendedColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val bridgeJs = remember { context.assets.open("selector_bridge.js").bufferedReader().use { it.readText() } }

    var tab by remember { mutableStateOf("browser") }
    var urlText by remember { mutableStateOf("https://example.com") }
    var currentUrl by remember { mutableStateOf(urlText) }
    var progress by remember { mutableStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var desktopMode by remember { mutableStateOf(false) }
    var selectMode by remember { mutableStateOf(false) }
    var multiSelect by remember { mutableStateOf(false) }
    var excludeMode by remember { mutableStateOf(false) }
    var selectedItems by remember { mutableStateOf<List<Pair<TargetDescriptor, Boolean>>>(emptyList()) }
    var selectionMsg by remember { mutableStateOf<String?>(null) }

    var dialog by remember { mutableStateOf<String?>(null) }
    var siteName by remember { mutableStateOf("") }
    var siteUrl by remember { mutableStateOf("") }
    var siteInterval by remember { mutableStateOf("30") }
    var siteNotify by remember { mutableStateOf(true) }
    var editingSite by remember { mutableStateOf<MonitorSiteEntity?>(null) }

    var targetLabel by remember { mutableStateOf("") }
    var targetKind by remember { mutableStateOf("TEXT") }
    var targetInterval by remember { mutableStateOf("0") }
    var targetSiteChoice by remember { mutableStateOf("NEW_SITE") }
    var newSiteNameForTarget by remember { mutableStateOf("") }
    var manualCss by remember { mutableStateOf("") }
    var editingTarget by remember { mutableStateOf<MonitorTargetEntity?>(null) }
    var condOperator by remember { mutableStateOf("OR") }
    var rule1Op by remember { mutableStateOf("CONTAINS") }
    var rule1Val by remember { mutableStateOf("") }
    var rule2Op by remember { mutableStateOf("LESS_THAN") }
    var rule2Val by remember { mutableStateOf("") }

    var similarCount by remember { mutableIntStateOf(0) }
    var similarPreviews by remember { mutableStateOf<List<String>>(emptyList()) }

    var snapTargetId by remember { mutableStateOf<String?>(null) }
    var snapA by remember { mutableStateOf<String?>(null) }
    var snapB by remember { mutableStateOf<String?>(null) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val wvHolder = remember { arrayOfNulls<WebView>(1) }

    fun evalJs(code: String, cb: (String) -> Unit = {}) {
        val w = wvHolder[0] ?: return
        w.evaluateJavascript(code) { raw -> cb(unwrapJsString(raw)) }
    }

    fun injectBridge(enableSelection: Boolean? = null) {
        evalJs(bridgeJs)
        val on = enableSelection ?: selectMode
        evalJs("window.__aether.enable($on); window.__aether.setFlags($multiSelect, $excludeMode);")
    }

    fun applySelectionJson(json: String) {
        val list = com.aether.controlcenter.monitor.parseSelectorPayload(json)
        selectedItems = list
        runCatching {
            val msg = appJson.parseToJsonElement(json).jsonObject["message"]?.jsonPrimitive?.contentOrNull
            if (msg != null) selectionMsg = msg
        }
    }

    LaunchedEffect(selectMode, multiSelect, excludeMode) {
        if (selectMode) {
            injectBridge(true)
        } else {
            evalJs("if (window.__aether) window.__aether.enable(false);")
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> wvHolder[0]?.onResume()
                Lifecycle.Event.ON_PAUSE -> wvHolder[0]?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            wvHolder[0]?.let { w -> w.post { runCatching { w.destroy() } } }
            wvHolder[0] = null
        }
    }

    if (dialog == "similarPreview") {
        AlertDialog(
            onDismissRequest = { dialog = null; evalJs("window.__aether.clear();") },
            title = { Text("Similar Elements Preview ($similarCount found)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Previewing up to ${similarPreviews.size} matches on the page before confirmation. Nothing is saved until you confirm and add monitoring targets.", style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(similarPreviews) { p ->
                            Text("• $p", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.monSelectSimilarConfirm) {
                    evalJs("window.__aether.commitSimilar()") { res -> applySelectionJson(res) }
                    dialog = null
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { dialog = null; evalJs("window.__aether.clear();") }) }
        )
    }

    if (dialog == "saveDescriptors") {
        val effectiveInterval = targetInterval.toIntOrNull() ?: 0
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Add monitoring target (${selectedItems.size} selected)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DropdownMenu(
                        label = "Destination Website",
                        selected = if (targetSiteChoice == "NEW_SITE") "＋ Create new site for current page" else (sites.firstOrNull { it.id == targetSiteChoice }?.name ?: "Select site"),
                        options = listOf("NEW_SITE" to "＋ Create new site for current page") + sites.map { it.id to it.name },
                        onSelected = { targetSiteChoice = it }
                    )
                    if (targetSiteChoice == "NEW_SITE") {
                        InputField(newSiteNameForTarget, { newSiteNameForTarget = it }, "New site name")
                        Text("URL: $currentUrl", style = MaterialTheme.typography.bodySmall)
                    }
                    InputField(targetLabel, { targetLabel = it }, "Target label")
                    DropdownMenu("Value kind", targetKind, listOf("TEXT", "HTML", "PRICE", "IMAGE", "ATTR").map { it to it }, { targetKind = it })
                    InputField(targetInterval, { targetInterval = it.filter { ch -> ch.isDigit() } }, "Override interval min (0 = site default)")
                    Text("Condition rules can be added after saving via Edit Conditions on each target.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.monSaveTarget, enabled = selectedItems.isNotEmpty()) {
                    val saveInto: (String) -> Unit = { sid ->
                        vm.saveDescriptorTargets(sid, selectedItems, targetLabel, targetKind, effectiveInterval, null) {
                            dialog = null
                            selectedItems = emptyList()
                        }
                    }
                    if (targetSiteChoice == "NEW_SITE") {
                        vm.addSite(newSiteNameForTarget.ifBlank { "Page " + currentUrl.take(28) }, currentUrl, siteInterval.toIntOrNull() ?: 30, true) {
                            vm.selectedSiteId.value?.let(saveInto)
                        }
                    } else saveInto(targetSiteChoice)
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { dialog = null }) }
        )
    }

    if (dialog == "addSite" || dialog == "editSite") {
        val editing = editingSite
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(if (editing == null) "Add Website" else "Edit Website") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputField(siteName, { siteName = it }, "Website name")
                    InputField(siteUrl, { siteUrl = it }, "https:// URL")
                    DropdownMenu("Check interval (minutes)", siteInterval, listOf(1, 5, 15, 30, 60, 360, 720, 1440).map { it.toString() to "$it min" }, { siteInterval = it })
                    ToggleSwitch("Notify on matching change", siteNotify, { siteNotify = it })
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.monSaveSite.forItem(dialog ?: "add"), enabled = siteUrl.isNotBlank() && siteName.isNotBlank()) {
                    if (editing == null) {
                        vm.addSite(siteName, siteUrl, siteInterval.toIntOrNull() ?: 30, siteNotify) { dialog = null }
                    } else {
                        vm.saveSite(editing.copy(name = siteName.trim(), url = siteUrl.trim(), intervalMinutes = siteInterval.toIntOrNull() ?: 30, notifyOnChange = siteNotify))
                        dialog = null
                    }
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { dialog = null }) }
        )
    }

    if (dialog == "manualCss") {
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Add CSS Selector Target") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Valid CSS selectors are validated with Jsoup before saving (e.g. .price, #stock-status).", style = MaterialTheme.typography.bodySmall)
                    InputField(targetLabel, { targetLabel = it }, "Label")
                    InputField(manualCss, { manualCss = it }, "CSS selector")
                    DropdownMenu("Value kind", targetKind, listOf("TEXT", "HTML", "PRICE", "IMAGE", "ATTR").map { it to it }, { targetKind = it })
                    InputField(targetInterval, { targetInterval = it.filter { ch -> ch.isDigit() } }, "Override interval min (0 = site default)")
                }
            },
            confirmButton = {
                PrimaryButton(action(BC.monSaveTarget, enabled = !selectedSiteId.isNullOrBlank() && manualCss.isNotBlank()) {
                    val sid = selectedSiteId
                    if (sid != null) {
                        vm.addManualTarget(sid, targetLabel, manualCss, targetKind, targetInterval.toIntOrNull() ?: 0, null)
                        dialog = null
                        manualCss = ""
                    }
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { dialog = null }) }
        )
    }

    editingTarget?.let { t ->
        val ops = listOf("EQUALS", "CONTAINS", "NOT_CONTAINS", "GREATER_THAN", "LESS_THAN", "INCREASED", "DECREASED", "DECREASED_PERCENT", "ADDED", "REMOVED", "REGEX")
        val opLabels = ops.map { it to it.replace('_', ' ') }
        AlertDialog(
            onDismissRequest = { editingTarget = null },
            title = { Text("Target Settings & Smart Conditions") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t.label, style = MaterialTheme.typography.titleSmall)
                    Text(t.cssSelector, style = MaterialTheme.typography.bodySmall)
                    DropdownMenu("Value kind", targetKind, listOf("TEXT", "HTML", "PRICE", "IMAGE", "ATTR").map { it to it }, { targetKind = it })
                    InputField(targetInterval, { targetInterval = it.filter { ch -> ch.isDigit() } }, "Override interval min (0 = site default)")
                    DropdownMenu("Condition logic", condOperator, listOf("OR" to "OR — match any rule", "AND" to "AND — match all rules"), { condOperator = it })
                    DropdownMenu("Rule 1", rule1Op, opLabels, { rule1Op = it })
                    InputField(rule1Val, { rule1Val = it }, "Rule 1 value (e.g. 500, in stock)")
                    DropdownMenu("Rule 2", rule2Op, opLabels, { rule2Op = it })
                    InputField(rule2Val, { rule2Val = it }, "Rule 2 value (optional)")
                }
            },
            confirmButton = {
                PrimaryButton(action(ButtonCatalog.monitorConditionSave) {
                    val rules = mutableListOf<ConditionRule>()
                    if (rule1Val.isNotBlank() || rule1Op in listOf("INCREASED", "DECREASED")) rules.add(ConditionRule(rule1Op, rule1Val))
                    if (rule2Val.isNotBlank() || rule2Op in listOf("INCREASED", "DECREASED")) rules.add(ConditionRule(rule2Op, rule2Val))
                    vm.updateTargetSettings(t, targetKind, targetInterval.toIntOrNull() ?: 0, ConditionGroup(condOperator, rules))
                    editingTarget = null
                })
            },
            dismissButton = { SecondaryButton(action(BC.dialogCancel) { editingTarget = null }) }
        )
    }

    Column(Modifier.fillMaxSize()) {
        ChoiceChips(
            options = listOf("browser" to "Integrated Browser", "sites" to "Sites & Targets (${sites.size})", "history" to "History & Diff"),
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
        lastSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) }

        when (tab) {
            "browser" -> {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AetherIconButton(action(BC.monBrowserBack, enabled = wvHolder[0]?.canGoBack() == true) { wvHolder[0]?.goBack() })
                        AetherIconButton(action(BC.monBrowserForward, enabled = wvHolder[0]?.canGoForward() == true) { wvHolder[0]?.goForward() })
                        AetherIconButton(action(BC.monBrowserReload) { wvHolder[0]?.reload() })
                        OutlinedTextField(
                            value = urlText, onValueChange = { urlText = it },
                            modifier = Modifier.weight(1f), singleLine = true,
                            label = { Text("URL", style = MaterialTheme.typography.labelSmall) }
                        )
                        AetherIconButton(action(BC.monBrowserGo, enabled = urlText.startsWith("http")) { wvHolder[0]?.loadUrl(urlText) })
                    }
                    if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    pageError?.let { ErrorState(it, Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) }

                    // Contextual selection toolbar with exact required labels
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 132.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        item {
                            FlowRowCompact {
                                SecondaryButton(action(BC.monSelectArea) { selectMode = !selectMode }, textOverride = if (selectMode) "Stop Selecting" else "Select Area")
                                SecondaryButton(action(BC.monChooseThis, enabled = selectMode) { evalJs("window.__aether.chooseThis()") { r -> applySelectionJson(r) } })
                                SecondaryButton(action(BC.monExpand, enabled = selectMode) { evalJs("window.__aether.expandSelection()") { r -> applySelectionJson(r) } })
                                SecondaryButton(action(BC.monSimilar, enabled = selectMode) {
                                    evalJs("window.__aether.includeSimilar(true)") { r ->
                                        runCatching {
                                            val o = appJson.parseToJsonElement(r).jsonObject
                                            if (o["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                                                similarCount = o["count"]?.jsonPrimitive?.intOrNull ?: 0
                                                similarPreviews = o["previews"]?.jsonArray?.mapNotNull { p ->
                                                    val po = p.jsonObject
                                                    (po["text"]?.jsonPrimitive?.contentOrNull ?: "").take(110).ifBlank { po["css"]?.jsonPrimitive?.contentOrNull }
                                                } ?: emptyList()
                                                dialog = "similarPreview"
                                            } else {
                                                selectionMsg = o["message"]?.jsonPrimitive?.contentOrNull ?: "Cannot include similar elements here"
                                            }
                                        }
                                    }
                                })
                                PrimaryButton(action(BC.monConfirmSelection, enabled = selectMode || selectedItems.isNotEmpty()) { selectMode = false })
                                SecondaryButton(action(BC.monCancelSelection) { selectMode = false; selectedItems = emptyList(); evalJs("window.__aether.clear(); window.__aether.enable(false);") })
                                TextActionButton(action(BC.monUndo, enabled = selectMode) { evalJs("window.__aether.undo()") { r -> applySelectionJson(r) } })
                                TextActionButton(action(BC.monRedo, enabled = selectMode) { evalJs("window.__aether.redo()") { r -> applySelectionJson(r) } })
                                TextActionButton(action(BC.monClear, enabled = selectMode || selectedItems.isNotEmpty()) { selectedItems = emptyList(); evalJs("window.__aether.clear()") { r -> applySelectionJson(r) } })
                                PrimaryButton(action(BC.monAddTarget, enabled = selectedItems.isNotEmpty()) {
                                    targetSiteChoice = selectedSiteId ?: "NEW_SITE"
                                    newSiteNameForTarget = ""
                                    targetLabel = selectedItems.firstOrNull()?.first?.previewText?.take(32).orEmpty()
                                    dialog = "saveDescriptors"
                                })
                                SecondaryButton(action(BC.monMultiSelect) { multiSelect = !multiSelect })
                                SecondaryButton(action(BC.monExcludeMode) { excludeMode = !excludeMode })
                                SecondaryButton(action(BC.monBrowserDesktop) {
                                    desktopMode = !desktopMode
                                    wvHolder[0]?.settings?.userAgentString = if (desktopMode) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36" else null
                                    wvHolder[0]?.settings?.useWideViewPort = desktopMode
                                    wvHolder[0]?.settings?.loadWithOverviewMode = desktopMode
                                    wvHolder[0]?.reload()
                                })
                            }
                        }
                    }

                    Text(
                        "Mode: ${if (selectMode) "SELECTING" else "Browsing"} • Multi-select: ${if (multiSelect) "ON" else "OFF"} • Exclude: ${if (excludeMode) "ON" else "OFF"} • Selected: ${selectedItems.size} item(s)" + (selectionMsg?.let { " • $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                    )

                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        url?.let { currentUrl = it; urlText = it }
                                        pageError = null
                                        injectBridge(selectMode)
                                    }
                                    override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                                        if (failingUrl == null || failingUrl == view?.url) pageError = "WebView load error ($errorCode): ${description ?: "unknown"}"
                                    }
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
                                }
                                addJavascriptInterface(AetherJsBridge { payload ->
                                    mainHandler.post { applySelectionJson(payload) }
                                }, "AetherBridge")
                                loadUrl(urlText)
                                wvHolder[0] = this
                            }
                        }
                    )
                }
            }

            "sites" -> {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        FlowRowCompact {
                            PrimaryButton(action(BC.monAddSite) {
                                siteName = ""; siteUrl = currentUrl; siteInterval = "30"; siteNotify = true; editingSite = null; dialog = "addSite"
                            })
                            SecondaryButton(action(BC.monManualTarget, enabled = !selectedSiteId.isNullOrBlank()) {
                                targetLabel = ""; manualCss = ""; targetKind = "TEXT"; targetInterval = "0"; dialog = "manualCss"
                            })
                            SecondaryButton(action(BC.monHistory) { tab = "history" })
                        }
                    }
                    item {
                        DashboardCard {
                            Text("Android background scheduling: intervals < 15 min run while the app is in the foreground; WorkManager enforces a 15-minute minimum in background. Robots.txt and a 5s per-host polite delay are respected; CAPTCHAs or auth walls are never bypassed.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (sites.isEmpty()) item { EmptyState("No monitored websites", "Add a website or select elements in the Integrated Browser.") }
                    items(sites, key = { it.id }) { s ->
                        val isSel = s.id == selectedSiteId
                        DashboardCard(
                            title = s.name,
                            modifier = Modifier.clickable { vm.selectSite(s.id) },
                            headerTrailing = { StatusBadge(s.lastStatus, statusColor(s.lastStatus)) }
                        ) {
                            Text(s.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (isSel) StatusBadge("SELECTED SITE", ext.success)
                            s.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            DropdownMenu("Interval (minutes)", s.intervalMinutes.toString(), listOf(1, 5, 15, 30, 60, 360, 720, 1440).map { it.toString() to "$it min" }, { v -> vm.saveSite(s.copy(intervalMinutes = v.toInt())) })
                            ToggleSwitch("Monitoring active", s.active, { vm.saveSite(s.copy(active = it)) })
                            FlowRowCompact {
                                PrimaryButton(action(BC.monCheckNow.forItem(s.id), loading = busy != null) { vm.checkSite(s.id) })
                                SecondaryButton(action(BC.monCheckBrowserDom.forItem(s.id), enabled = wvHolder[0] != null, loading = busy != null) {
                                    evalJs("document.documentElement.outerHTML") { html ->
                                        if (html.isBlank()) vm.checkSite(s.id) else vm.checkViaBrowserDom(s.id, html)
                                    }
                                })
                                SecondaryButton(action(BC.monToggleSite.forItem(s.id)) { vm.saveSite(s.copy(active = !s.active)) }, textOverride = if (s.active) "Pause" else "Resume")
                                SecondaryButton(action(BC.monAddSite.forItem("ed" + s.id)) {
                                    editingSite = s; siteName = s.name; siteUrl = s.url; siteInterval = s.intervalMinutes.toString(); siteNotify = s.notifyOnChange; dialog = "editSite"
                                }, textOverride = "Edit Site")
                                DangerButton(action(BC.monDeleteSite.forItem(s.id)) { vm.deleteSite(s) })
                            }
                            if (isSel) {
                                HorizontalDivider()
                                Text("Targets for ${s.name} (${targets.size})", style = MaterialTheme.typography.titleSmall)
                                if (targets.isEmpty()) Text("No targets yet. Use Select Area in browser or Add CSS Target.", style = MaterialTheme.typography.bodySmall)
                                targets.forEach { t ->
                                    DashboardCard {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(t.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                            StatusBadge(if (t.isExcluded) "EXCLUDED" else if (!t.lastFound) "TARGET_NOT_FOUND" else t.kind, statusColor(if (t.lastFound) "OK" else "ERROR"))
                                        }
                                        Text("CSS: ${t.cssSelector}", style = MaterialTheme.typography.bodySmall)
                                        if (t.currentValue.isNotBlank()) Text("Value: ${t.currentValue.take(160)}", style = MaterialTheme.typography.bodySmall)
                                        Text("Confidence: ${"%.2f".format(t.lastConfidence)} • Interval override: ${if (t.intervalMinutes > 0) "${t.intervalMinutes}m" else "site default"}", style = MaterialTheme.typography.labelSmall)
                                        if (t.conditionJson.isNotBlank()) Text("Conditions: ${t.conditionJson}", style = MaterialTheme.typography.labelSmall)
                                        FlowRowCompact {
                                            SecondaryButton(action(ButtonCatalog.monitorConditionSave.forItem(t.id)) {
                                                editingTarget = t; targetKind = t.kind; targetInterval = t.intervalMinutes.toString()
                                                condOperator = "OR"; rule1Op = "CONTAINS"; rule1Val = ""; rule2Op = "LESS_THAN"; rule2Val = ""
                                                runCatching {
                                                    val g = appJson.decodeFromString(ConditionGroup.serializer(), t.conditionJson)
                                                    condOperator = g.operator; g.rules.getOrNull(0)?.let { rule1Op = it.op; rule1Val = it.value }; g.rules.getOrNull(1)?.let { rule2Op = it.op; rule2Val = it.value }
                                                }
                                            }, textOverride = "Edit Conditions")
                                            SecondaryButton(action(BC.monExcludeTarget.forItem(t.id)) { vm.toggleExclude(t) }, textOverride = if (t.isExcluded) "Include" else "Exclude")
                                            SecondaryButton(action(BC.monHistory.forItem(t.id)) { vm.loadSnapshots(t.id); snapTargetId = t.id; snapA = null; snapB = null; tab = "history" })
                                            DangerButton(action(BC.monDeleteTarget.forItem(t.id)) { vm.deleteTarget(t) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            "history" -> {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        DashboardCard(title = "Snapshots & Visual Diff") {
                            Text("Tap 'View Snapshots & Diff' on a target (Sites tab) to load its last 50 snapshots, then pick Snapshot A and B.", style = MaterialTheme.typography.bodySmall)
                            if (snapTargetId != null) Text("Showing snapshots for target: $snapTargetId (${snapshots.size} loaded)", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (snapshots.isNotEmpty()) {
                        item {
                            DashboardCard(title = "Compare Two Snapshots") {
                                ChoiceChips(options = snapshots.map { it.id to it.status + " " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(it.createdAt)) }, selected = snapA ?: "", onSelect = { snapA = it })
                                Text("A = baseline / earlier", style = MaterialTheme.typography.labelSmall)
                                ChoiceChips(options = snapshots.map { it.id to it.status + " " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(it.createdAt)) }, selected = snapB ?: "", onSelect = { snapB = it })
                                val a = snapshots.firstOrNull { it.id == snapA }
                                val b = snapshots.firstOrNull { it.id == snapB }
                                if (a != null && b != null) {
                                    val diff = vm.compareSnapshots(a, b)
                                    StatusBadge(diff.summaryLine(), MaterialTheme.colorScheme.primary)
                                    LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        items(diff.entries.filter { it.type != "UNCHANGED" }.take(80)) { e ->
                                            val bg = when (e.type) {
                                                "ADDED" -> ext.success.copy(alpha = 0.16f)
                                                "REMOVED" -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                                                else -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.18f)
                                            }
                                            Column(Modifier.fillMaxWidth().background(bg, RoundedCornerShape(6.dp)).padding(8.dp)) {
                                                Text(e.type, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                                if (e.oldValue.isNotBlank()) Text("- ${e.oldValue.take(200)}", style = MaterialTheme.typography.bodySmall)
                                                if (e.newValue.isNotBlank()) Text("+ ${e.newValue.take(200)}", style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { Text("Recent Change Events (${changes.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
                    if (changes.isEmpty()) item { EmptyState("No change events recorded", "Run Check Now on a site with saved targets to capture a baseline and later detect changes.") }
                    items(changes, key = { it.id }) { c ->
                        DashboardCard {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(c.createdAt)), style = MaterialTheme.typography.labelSmall)
                                StatusBadge(if (c.triggeredRules) "RULE MATCHED" else "CHANGED", if (c.triggeredRules) ext.warning else MaterialTheme.colorScheme.secondary)
                            }
                            Text(c.summary, style = MaterialTheme.typography.bodyMedium)
                            Text("Before: ${c.previousValue.take(140)}", style = MaterialTheme.typography.bodySmall)
                            Text("After: ${c.newValue.take(140)}", style = MaterialTheme.typography.bodySmall)
                            Text("Notified: ${c.notified}", style = MaterialTheme.typography.labelSmall)
                            SecondaryButton(action(BC.monHistory.forItem("chg" + c.id.take(8))) { vm.loadSnapshots(c.targetId); snapTargetId = c.targetId; snapA = null; snapB = null })
                        }
                    }
                }
            }
        }
    }
}
