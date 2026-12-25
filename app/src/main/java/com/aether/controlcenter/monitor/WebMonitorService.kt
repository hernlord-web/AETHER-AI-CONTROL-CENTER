package com.aether.controlcenter.monitor

import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.notify.NotifyCategories
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class TargetDescriptor(
    val cssSelector: String = "",
    val xpath: String = "",
    val domPath: String = "",
    val elementId: String = "",
    val classes: String = "",
    val attributesJson: String = "{}",
    val textFingerprint: String = "",
    val tagName: String = "",
    val parentTag: String = "",
    val childCount: Int = 0,
    val previewText: String = ""
)

data class CheckSummary(
    val siteId: String,
    val checked: Int = 0,
    val changed: Int = 0,
    val notFound: Int = 0,
    val errors: Int = 0,
    val skippedNotDue: Int = 0,
    val messages: List<String> = emptyList()
)

class WebMonitorService(
    private val db: AetherDatabase,
    private val notifications: NotificationCenter,
    private val zeroTrust: ZeroTrust,
    private val context: android.content.Context? = null,
    private val proxyProvider: () -> java.net.Proxy?
) {
    private val clients = ConcurrentHashMap<String, okhttp3.OkHttpClient>()
    private fun client(): okhttp3.OkHttpClient {
        val p = proxyProvider()
        val key = p?.address()?.toString() ?: "direct"
        return clients.getOrPut(key) { HttpClients.proxiedClient(p, 20, 30) }
    }

    /** Area-picked SPA sites are checked through a JS-enabled WebView DOM so updates to dynamic regions are caught. */
    fun setJsRender(siteId: String, enabled: Boolean) {
        val prefs = context?.getSharedPreferences("aether_monitor_js_sites", android.content.Context.MODE_PRIVATE) ?: return
        prefs.edit().let { e -> if (enabled) e.putBoolean("js_$siteId", true) else e.remove("js_$siteId"); e.apply() }
    }

    fun isJsRender(siteId: String): Boolean =
        context?.getSharedPreferences("aether_monitor_js_sites", android.content.Context.MODE_PRIVATE)?.getBoolean("js_$siteId", false) ?: false
    private val checkMutex = Mutex()
    private val robotsCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private val lastHostFetchAt = ConcurrentHashMap<String, Long>()

    suspend fun addSite(name: String, url: String, intervalMinutes: Int = 30, notifyOnChange: Boolean = true): Result<MonitorSiteEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                zeroTrust.authorize(Permission.MANAGE_KNOWLEDGE, "add monitored site")
                val cleanUrl = url.trim()
                val uri = URI(cleanUrl)
                require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) { "Enter a valid http:// or https:// URL" }
                require(intervalMinutes >= 1) { "Interval must be at least 1 minute" }
                val site = MonitorSiteEntity(
                    id = UUID.randomUUID().toString(),
                    url = cleanUrl,
                    name = name.trim().ifBlank { uri.host!! },
                    active = true,
                    intervalMinutes = intervalMinutes,
                    notifyOnChange = notifyOnChange
                )
                db.monitorDao().upsertSite(site)
                zeroTrust.audit("MONITOR_SITE_ADD", "monitor", true, site.url)
                site
            }
        }

    suspend fun saveSite(site: MonitorSiteEntity) {
        zeroTrust.authorize(Permission.MANAGE_KNOWLEDGE, "update monitored site")
        db.monitorDao().upsertSite(site)
    }

    suspend fun deleteSite(site: MonitorSiteEntity) {
        zeroTrust.authorize(Permission.MANAGE_KNOWLEDGE, "delete monitored site")
        db.monitorDao().deleteTargetsForSite(site.id)
        db.monitorDao().deleteSite(site)
    }

    suspend fun addTargetsFromDescriptors(
        siteId: String,
        items: List<Pair<TargetDescriptor, Boolean>>, // descriptor to isExcluded
        labelPrefix: String,
        kind: String,
        intervalMinutes: Int,
        conditionGroup: ConditionGroup?
    ): Result<List<MonitorTargetEntity>> = runCatching {
        require(items.isNotEmpty()) { "No elements selected to monitor" }
        val now = System.currentTimeMillis()
        val entities = items.take(50).mapIndexed { idx, (d, excluded) ->
            MonitorTargetEntity(
                id = UUID.randomUUID().toString(),
                siteId = siteId,
                label = (if (labelPrefix.isBlank()) d.tagName else labelPrefix).take(80) + if (items.size > 1) " #${idx + 1}" else "",
                cssSelector = d.cssSelector,
                xpath = d.xpath,
                domPath = d.domPath,
                elementId = d.elementId.ifBlank { null },
                classes = d.classes,
                attributesJson = d.attributesJson,
                textFingerprint = d.textFingerprint,
                tagName = d.tagName,
                parentTag = d.parentTag,
                childCount = d.childCount,
                isExcluded = excluded,
                kind = kind,
                attrName = if (kind == "ATTR") "href" else null,
                intervalMinutes = intervalMinutes,
                conditionJson = conditionGroup?.let { appJson.encodeToString(ConditionGroup.serializer(), it) } ?: "",
                currentValue = d.previewText,
                createdAt = now + idx
            )
        }
        db.monitorDao().upsertTargets(entities)
        entities
    }

    suspend fun addManualTarget(
        siteId: String,
        label: String,
        cssSelector: String,
        kind: String = "TEXT",
        intervalMinutes: Int = 0,
        conditionGroup: ConditionGroup? = null
    ): Result<MonitorTargetEntity> = runCatching {
        require(cssSelector.isNotBlank()) { "CSS selector is required" }
        // Validate selector syntax with Jsoup before persisting
        runCatching { org.jsoup.Jsoup.parse("<html><body></body></html>").select(cssSelector) }
            .onFailure { throw IllegalArgumentException("Invalid CSS selector: ${it.message}") }
        val target = MonitorTargetEntity(
            id = UUID.randomUUID().toString(),
            siteId = siteId,
            label = label.ifBlank { cssSelector },
            cssSelector = cssSelector.trim(),
            kind = kind,
            attrName = if (kind == "ATTR") "href" else null,
            intervalMinutes = intervalMinutes,
            conditionJson = conditionGroup?.let { appJson.encodeToString(ConditionGroup.serializer(), it) } ?: ""
        )
        db.monitorDao().upsertTarget(target)
        target
    }

    suspend fun deleteTarget(target: MonitorTargetEntity) {
        db.monitorDao().deleteTarget(target)
    }

    private fun parseConditions(json: String): ConditionGroup =
        runCatching { appJson.decodeFromString(ConditionGroup.serializer(), json) }.getOrDefault(ConditionGroup())

    private suspend fun currentRingtoneUri(): String? = context?.let {
        runCatching { MonitorSettingsStore(it).settings.first().let { st -> if (st.notifyOnChanges) st.ringtoneUri else null } }.getOrNull()
    }

    private suspend fun fetchHtml(url: String): String {
        val req = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "AetherControlCenter/1.0 (Web Monitor; respects robots.txt)")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        val resp = client().newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .build().newCall(req).awaitResponse()
        resp.use { r ->
            if (r.code == 401 || r.code == 403 || r.code == 429 || !r.isSuccessful) {
                throw IllegalStateException("HTTP ${r.code} while fetching monitored page")
            }
            val bytes = r.body?.bytes() ?: throw IllegalStateException("Empty response body")
            if (bytes.size > 8 * 1024 * 1024) throw IllegalStateException("Page HTML exceeds 8MB safety limit")
            val cs = detectCharset(bytes, r.header("Content-Type"))
            return String(bytes, cs)
        }
    }

    internal fun detectCharset(bytes: ByteArray, contentType: String?): java.nio.charset.Charset {
        Regex("charset=([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(contentType.orEmpty())?.let {
            runCatching { return java.nio.charset.Charset.forName(it.groupValues[1]) }
        }
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return Charsets.UTF_8
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return Charsets.UTF_16LE
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        val head = String(bytes, 0, minOf(bytes.size, 8192), Charsets.ISO_8859_1)
        val m1 = Regex("<meta[^>]+charset=[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head)
        if (m1 != null) runCatching { return java.nio.charset.Charset.forName(m1.groupValues[1]) }
        val m2 = Regex("content-type[^>]+charset=([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head)
        if (m2 != null) runCatching { return java.nio.charset.Charset.forName(m2.groupValues[1]) }
        return Charsets.UTF_8
    }

    private suspend fun ensureRobotsAllowed(url: String): String? {
        val uri = URI(url)
        val origin = "${uri.scheme}://${uri.authority}"
        val path = (if (uri.rawPath.isNullOrBlank()) "/" else uri.rawPath) + (uri.rawQuery?.let { "?$it" } ?: "")
        val now = System.currentTimeMillis()
        val cached = robotsCache[origin]
        val robotsBody = if (cached != null && now - cached.first < 15 * 60_000L) cached.second else {
            val body = runCatching { fetchHtml("$origin/robots.txt") }.getOrDefault("")
            robotsCache[origin] = now to body
            body
        }
        if (robotsBody.isNotBlank() && !RobotsPolicyBridge.isAllowed(robotsBody, path)) {
            return "Blocked by site robots.txt for automated path $path"
        }
        return null
    }

    private object RobotsPolicyBridge {
        fun isAllowed(robots: String, path: String): Boolean =
            com.aether.controlcenter.knowledge.RobotsPolicy.isAllowed(robots, path, "AetherControlCenter")
    }

    private suspend fun politeThrottle(host: String) {
        val last = lastHostFetchAt[host] ?: 0L
        val wait = (5_000L - (System.currentTimeMillis() - last)).coerceAtLeast(0)
        if (wait > 0) kotlinx.coroutines.delay(wait)
        lastHostFetchAt[host] = System.currentTimeMillis()
    }

    suspend fun checkSite(siteId: String, force: Boolean = false, htmlOverride: String? = null): Result<CheckSummary> =
        withContext(Dispatchers.IO) {
            checkMutex.withLock {
                runCatching {
                    val site = db.monitorDao().getSite(siteId) ?: throw IllegalArgumentException("Site not found")
                    val now = System.currentTimeMillis()
                    val elapsedMin = site.lastCheckAt?.let { (now - it) / 60_000.0 } ?: Double.MAX_VALUE
                    if (!force && elapsedMin < site.intervalMinutes.toDouble()) {
                        return@runCatching CheckSummary(siteId = site.id, skippedNotDue = 1, messages = listOf("Site not due yet (interval ${site.intervalMinutes}m)"))
                    }

                    if (htmlOverride == null) {
                        val robotsError = ensureRobotsAllowed(site.url)
                        if (robotsError != null) {
                            db.monitorDao().upsertSite(site.copy(lastCheckAt = now, lastStatus = "ERROR", lastError = robotsError))
                            throw SecurityException(robotsError)
                        }
                        politeThrottle(URI(site.url).host ?: site.url)
                    }

                    var renderedJs = false
                    val html = htmlOverride ?: try {
                        if (isJsRender(site.id) && context != null) {
                            val dom = runCatching { HeadlessWebViewChecker.renderHtml(context, site.url, timeoutMs = 42_000L) }.getOrNull()
                            if (!dom.isNullOrBlank()) { renderedJs = true; dom } else fetchHtml(site.url)
                        } else fetchHtml(site.url)
                    } catch (e: Exception) {
                        db.monitorDao().upsertSite(site.copy(lastCheckAt = now, lastStatus = "ERROR", lastError = e.message?.take(300)))
                        notifications.notify(NotifyCategories.WEB, "Monitor check failed: ${site.name}", e.message?.take(160).orEmpty(), 1, "monitor-fail:$siteId")
                        throw e
                    }

                    val targets = db.monitorDao().targetsForSite(siteId)
                    var checked = 0; var changed = 0; var notFound = 0; var errors = 0; var skipped = 0
                    val messages = mutableListOf<String>()

                    for (t in targets.filter { !it.isExcluded }) {
                        val effectiveInterval = if (t.intervalMinutes > 0) t.intervalMinutes else site.intervalMinutes
                        val targetElapsedMin = t.lastCheckedAt?.let { (now - it) / 60_000.0 } ?: Double.MAX_VALUE
                        if (!force && t.lastCheckedAt != null && targetElapsedMin < effectiveInterval) {
                            skipped++
                            continue
                        }
                        checked++
                        val located = runCatching { ElementLocator.locate(html, t) }.getOrElse {
                            LocatedElement(found = false, message = "Selector evaluation error: ${it.message}")
                        }
                        val group = parseConditions(t.conditionJson)
                        if (!located.found) {
                            notFound++
                            val wasFound = t.lastFound
                            db.monitorDao().upsertTarget(
                                t.copy(lastFound = false, lastConfidence = 0f, lastCheckedAt = now)
                            )
                            db.monitorDao().insertSnapshot(
                                SnapshotEntity(UUID.randomUUID().toString(), t.id, siteId, "", "", KeystoreCipher.sha256Hex("NOT_FOUND:$now"), "NOT_FOUND", "{}", 0f, now)
                            )
                            messages.add("${t.label}: Target Not Found")
                            if (wasFound && site.notifyOnChange) {
                                val ev = ChangeEventEntity(
                                    id = UUID.randomUUID().toString(), targetId = t.id, siteId = site.id,
                                    summary = "${t.label}: Target Not Found", previousValue = t.currentValue.take(500),
                                    newValue = "", triggeredRules = true, notified = true
                                )
                                db.monitorDao().insertChange(ev)
                                notifications.notify(NotifyCategories.WEB, "Target Not Found • ${site.name}", "${t.label} (${t.cssSelector})", 2, "notfound:${t.id}", 2 * 3600_000)
                            }
                            continue
                        }

                        val newValue = located.value
                        val newHash = KeystoreCipher.sha256Hex(newValue)
                        if (t.currentHash.isBlank()) {
                            db.monitorDao().upsertTarget(t.copy(currentValue = newValue.take(8000), currentHash = newHash, lastFound = true, lastConfidence = located.confidence, lastCheckedAt = now))
                            db.monitorDao().insertSnapshot(SnapshotEntity(UUID.randomUUID().toString(), t.id, siteId, newValue.take(8000), located.html, newHash, "BASELINE", "{}", located.confidence, now))
                            messages.add("${t.label}: baseline saved (${located.matchedVia})")
                        } else if (newHash != t.currentHash || !t.lastFound) {
                            val diff = DiffEngine.compare(t.currentValue, newValue)
                            val (condOk, reasons) = group.evaluate(t.currentValue, newValue)
                            val appearance = !t.lastFound
                            val summary = if (appearance) "Element appeared" else "${t.label}: ${if (t.kind == "PRICE") "${t.currentValue} → $newValue" else diff.summaryLine()}"
                            val shouldNotify = site.notifyOnChange && (group.isEmpty() || condOk)
                            db.monitorDao().upsertTarget(t.copy(currentValue = newValue.take(8000), currentHash = newHash, lastFound = true, lastConfidence = located.confidence, lastCheckedAt = now))
                            db.monitorDao().insertSnapshot(
                                SnapshotEntity(UUID.randomUUID().toString(), t.id, siteId, newValue.take(8000), located.html, newHash, "CHANGED", DiffEngine.toJson(diff), located.confidence)
                            )
                            db.monitorDao().insertChange(
                                ChangeEventEntity(
                                    id = UUID.randomUUID().toString(), targetId = t.id, siteId = site.id,
                                    summary = summary.take(400), previousValue = t.currentValue.take(1500), newValue = newValue.take(1500),
                                    diffJson = DiffEngine.toJson(diff), triggeredRules = condOk && !group.isEmpty(), notified = shouldNotify
                                )
                            )
                            changed++
                            messages.add(summary + if (group.isEmpty()) "" else " (rules ${if (condOk) "matched: ${reasons.joinToString()}" else "not met"})")
                            if (shouldNotify) {
                                notifications.notify(
                                    NotifyCategories.WEB,
                                    "Change detected • ${site.name}",
                                    "$summary\n${newValue.take(160)}${if (reasons.isNotEmpty()) "\nTriggered: ${reasons.joinToString()}" else ""}",
                                    if (!group.isEmpty() && condOk) 2 else 1,
                                    "change:${t.id}:$newHash",
                                    24 * 3600_000,
                                    currentRingtoneUri()
                                )
                            }
                        } else {
                            db.monitorDao().upsertTarget(t.copy(lastFound = true, lastConfidence = located.confidence, lastCheckedAt = now))
                            val lastSnap = db.monitorDao().latestSnapshot(t.id)
                            if (lastSnap == null || now - lastSnap.createdAt > 60 * 60_000L) {
                                db.monitorDao().insertSnapshot(SnapshotEntity(UUID.randomUUID().toString(), t.id, siteId, newValue.take(8000), located.html, newHash, "OK", "{}", located.confidence, now))
                            }
                        }
                    }
                    if (renderedJs) messages.add(0, "Checked via live JavaScript DOM rendering")
                    val newStatus = when {
                        errors > 0 -> "ERROR"
                        notFound > 0 && checked > 0 -> "PARTIAL_NOT_FOUND"
                        changed > 0 -> "CHANGED"
                        else -> "OK"
                    }
                    db.monitorDao().upsertSite(site.copy(lastCheckAt = now, lastStatus = newStatus, lastError = null))
                    // Periodic retention cleanup (keep 60 days)
                    runCatching {
                        val cutoff = now - 60L * 24 * 3600 * 1000
                        db.monitorDao().pruneSnapshots(cutoff)
                        db.monitorDao().pruneChanges(cutoff)
                    }
                    CheckSummary(siteId, checked, changed, notFound, errors, skipped, messages)
                }
            }
        }

    suspend fun checkDueSites(): List<CheckSummary> = withContext(Dispatchers.IO) {
        val out = mutableListOf<CheckSummary>()
        for (site in db.monitorDao().activeSites()) {
            val r = checkSite(site.id, force = false)
            r.onSuccess { out.add(it) }
        }
        out
    }
}
