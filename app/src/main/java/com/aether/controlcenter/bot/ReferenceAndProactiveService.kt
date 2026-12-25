package com.aether.controlcenter.bot

import com.aether.controlcenter.ai.LlmCompletionService
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.MemoryScope
import com.aether.controlcenter.notify.NotifyCategories
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.Proxy
import java.util.UUID

data class FeedItem(
    val guid: String,
    val title: String,
    val text: String,
    val url: String,
    val author: String = "",
    val publishedAt: String = ""
)

/** RSS 2.0 / Atom parser (pure JVM Jsoup XML parser — works in unit tests and on Android). */
object FeedParser {
    fun parse(xml: String): List<FeedItem> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val out = mutableListOf<FeedItem>()
        doc.select("item").forEach { item ->
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            val desc = item.selectFirst("description")?.text()?.trim().orEmpty()
            val guid = item.selectFirst("guid")?.text()?.trim().takeUnless { it.isNullOrBlank() } ?: link.ifBlank { title }
            val date = item.selectFirst("pubDate, dc\\:date, date")?.text()?.trim().orEmpty()
            val author = item.selectFirst("dc\\:creator, creator, author")?.text()?.trim().orEmpty()
            if (title.isNotBlank() || desc.isNotBlank()) {
                out.add(FeedItem(guid, title, stripHtml(desc).ifBlank { title }, link, author, date))
            }
        }
        doc.select("entry").forEach { entry ->
            val title = entry.selectFirst("title")?.text()?.trim().orEmpty()
            val linkEl = entry.select("link").firstOrNull { it.attr("rel").isBlank() || it.attr("rel") == "alternate" } ?: entry.selectFirst("link")
            val link = linkEl?.attr("href")?.ifBlank { linkEl.text() }.orEmpty().trim()
            val summary = entry.selectFirst("summary, content")?.text()?.trim().orEmpty()
            val id = entry.selectFirst("id")?.text()?.trim().takeUnless { it.isNullOrBlank() } ?: link.ifBlank { title }
            val date = entry.selectFirst("published, updated")?.text()?.trim().orEmpty()
            val author = entry.selectFirst("author > name, author")?.text()?.trim().orEmpty()
            if (title.isNotBlank() || summary.isNotBlank()) {
                out.add(FeedItem(id, title, stripHtml(summary).ifBlank { title }, link, author, date))
            }
        }
        return out
    }

    private fun stripHtml(raw: String): String = Jsoup.parse(raw).text().replace(Regex("\\s+"), " ").trim()
}

class ReferenceService(
    private val context: android.content.Context,
    private val db: AetherDatabase,
    private val knowledge: KnowledgeEngine,
    private val botManager: BotManager,
    private val llm: LlmCompletionService,
    private val notifications: NotificationCenter,
    private val zeroTrust: ZeroTrust,
    private val proxyProvider: () -> Proxy?
) {
    private val clients = java.util.concurrent.ConcurrentHashMap<String, okhttp3.OkHttpClient>()
    private fun client(): okhttp3.OkHttpClient {
        val p = proxyProvider()
        val key = p?.address()?.toString() ?: "direct"
        return clients.getOrPut(key) { HttpClients.proxiedClient(p, 15, 25) }
    }
    private val syncMutex = Mutex()

    suspend fun addSource(
        handleOrFeed: String,
        label: String,
        feedUrl: String = "",
        intervalMinutes: Int = 60,
        maxItemsPerRun: Int = 3,
        autoPostEnabled: Boolean = false,
        targetBotId: String? = null,
        targetChannelId: String = "",
        llmRewrite: Boolean = true,
        personaId: String? = null
    ): Result<ReferenceSourceEntity> = withContext(Dispatchers.IO) {
        runCatching {
            zeroTrust.authorize(Permission.MANAGE_BOTS, "add reference source")
            val raw = handleOrFeed.trim()
            val resolvedFeed = feedUrl.trim().ifBlank { if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "" }
            val handle = if (resolvedFeed.isNotBlank() && raw == resolvedFeed) URIHostLabel(raw) else raw.removePrefix("@")
            require(handle.isNotBlank() || resolvedFeed.isNotBlank()) { "Enter an X/Twitter handle (@name) or a feed/RSS URL" }
            if (resolvedFeed.isNotBlank()) require(resolvedFeed.startsWith("http://") || resolvedFeed.startsWith("https://")) { "Feed URL must start with http:// or https://" }
            val s = ReferenceSourceEntity(
                id = UUID.randomUUID().toString(),
                handle = handle,
                label = label.trim().ifBlank { handle },
                feedUrl = resolvedFeed,
                intervalMinutes = intervalMinutes.coerceIn(5, 1440),
                maxItemsPerRun = maxItemsPerRun.coerceIn(1, 10),
                autoPostEnabled = autoPostEnabled,
                targetBotId = targetBotId,
                targetChannelId = targetChannelId.trim(),
                llmRewrite = llmRewrite,
                personaId = personaId
            )
            db.referenceSourceDao().upsert(s)
            s
        }
    }

    private fun URIHostLabel(u: String): String = runCatching { java.net.URI(u).host ?: u }.getOrDefault(u)

    private fun ReferenceSourceEntity.nextStatusIdle() = "IDLE"

    suspend fun fetchItems(source: ReferenceSourceEntity): List<FeedItem> = withContext(Dispatchers.IO) {
        if (source.feedUrl.isNotBlank()) {
            val req = okhttp3.Request.Builder().url(source.feedUrl)
                .header("User-Agent", "AETHER-Reference/1.0 (+RSS/Atom reader)")
                .header("Accept", "application/rss+xml,application/atom+xml,application/xml,text/xml,*/*;q=0.8")
                .get().build()
            client().newCall(req).awaitResponse().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("Feed HTTP ${r.code}")
                val bytes = r.body?.bytes() ?: throw IllegalStateException("Empty feed body")
                val cs = Regex("charset=([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(r.header("Content-Type").orEmpty())
                    ?.let { runCatching { java.nio.charset.Charset.forName(it.groupValues[1]) }.getOrNull() } ?: Charsets.UTF_8
                FeedParser.parse(String(bytes, cs))
            }
        } else {
            // X/Twitter handle via configured X bot credentials
            val bot = source.targetBotId?.let { db.botDao().getById(it) }?.takeIf { it.platform == "TWITTER" }
                ?: db.botDao().listAll().firstOrNull { it.platform == "TWITTER" }
                ?: throw IllegalStateException("Add a TWITTER bot in Bot Manager to fetch X handles, or provide an RSS/feed URL instead.")
            val tapi = botManager.twitterApiFor(bot)
            val posts = if (source.handle.startsWith("query:")) {
                tapi.searchRecent(source.handle.removePrefix("query:").trim(), source.maxItemsPerRun.coerceAtLeast(10))
            } else {
                val user = tapi.getUsersByUsername(source.handle) ?: throw IllegalStateException("X user @${source.handle} not found or token lacks read access")
                tapi.getUserPosts(user.id, maxResults = (source.maxItemsPerRun * 3).coerceIn(10, 30))
            }
            posts.map { p ->
                val url = "https://x.com/${p.authorUsername.ifBlank { source.handle }}/status/${p.id}"
                FeedItem(p.id, "@${p.authorUsername.ifBlank { source.handle }}", p.text, url, p.authorUsername, p.createdAt)
            }
        }
    }

    suspend fun syncSource(sourceId: String): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val src = db.referenceSourceDao().getById(sourceId) ?: throw IllegalArgumentException("Reference source not found")
                val items = fetchItems(src)
                val prevSeen = parseSeen(src.seenIdsJson)
                val newItems = items.filter { item ->
                    val key = item.url.ifBlank { item.guid }
                    key !in prevSeen && item.guid !in prevSeen
                }

                for (item in items.take(25)) {
                    runCatching {
                        knowledge.addText(
                            title = (item.title.ifBlank { "Post by @${src.handle}" }).take(120),
                            text = "Source: ${src.label} (@${src.handle})\nAuthor: ${item.author}\nLink: ${item.url}\n\n${item.text}",
                            sourceType = "URL",
                            sourceUri = item.url.ifBlank { src.feedUrl },
                            scope = MemoryScope.LONG_TERM,
                            url = item.url.ifBlank { "${src.id}:${item.guid}" },
                            summaryTag = "reference"
                        )
                    }
                }

                var status = "OK"
                var errMsg: String? = null
                var postCount = 0

                if (src.autoPostEnabled && src.targetBotId != null && src.targetChannelId.isNotBlank()) {
                    val bot = db.botDao().getById(src.targetBotId)
                    if (bot == null) {
                        status = "ERROR"; errMsg = "Target bot not found"
                    } else {
                        val adminOk = if (bot.platform == "TELEGRAM") {
                            botManager.isBotAdminOfChannel(bot.id, src.targetChannelId).getOrDefault(false)
                        } else true
                        if (!adminOk) {
                            status = "NOT_ADMIN"
                            errMsg = "Bot '${bot.name}' is NOT an administrator in ${src.targetChannelId}. Make the bot admin with Post permission, then sync."
                        } else {
                            val candidates = if (src.lastSyncAt == null) newItems.take(1) else newItems.take(src.maxItemsPerRun)
                            for (item in candidates) {
                                val rewritten = if (src.llmRewrite) {
                                    runCatching {
                                        val sys = if (bot.platform == "TWITTER") "Write a concise original social post (max 260 chars) inspired by the reference below. No surrounding quotes."
                                            else "Rewrite and summarize the reference item for a Telegram/Discord channel post in clear, engaging formatting (under 900 chars). Reply in the reference item's language unless persona specifies otherwise."
                                        llm.complete(
                                            prompt = "Title: ${item.title}\nSource URL: ${item.url}\nContent:\n${item.text.take(3000)}",
                                            systemPrompt = sys,
                                            persona = src.personaId?.let { db.personaDao().getById(it) },
                                            maxTokensOverride = 350
                                        )
                                    }.getOrNull()
                                } else null
                                val text = (rewritten ?: "${item.title}\n\n${item.text.take(600)}").let { t ->
                                    if (item.url.isNotBlank() && !t.contains(item.url) && bot.platform != "TWITTER") "$t\n\n${item.url}" else t
                                }.take(3900)
                                val kind = when (bot.platform) {
                                    "TWITTER" -> "X_POST"
                                    "TELEGRAM" -> "TELEGRAM_POST"
                                    else -> "DISCORD_POST"
                                }
                                val posted = botManager.publishDirect(bot.id, src.targetChannelId, text, kind)
                                if (posted.isSuccess) postCount++ else { status = "PARTIAL_ERROR"; errMsg = posted.exceptionOrNull()?.message }
                            }
                        }
                    }
                }

                val updatedSeen = (prevSeen + items.flatMap { listOf(it.url.ifBlank { it.guid }, it.guid) }).toList().takeLast(400)
                db.referenceSourceDao().upsert(
                    src.copy(
                        seenIdsJson = JsonArray(updatedSeen.map { JsonPrimitive(it) }).toString(),
                        lastSyncAt = System.currentTimeMillis(),
                        lastStatus = status,
                        lastError = errMsg,
                        postsCollected = src.postsCollected + newItems.size
                    )
                )
                notifications.notify(NotifyCategories.BOTS, "Reference synced: ${src.label}", "New: $newItems.size, posted $postCount.", 0, "ref:${src.id}:${System.currentTimeMillis() / 3600000}", 3600_000)
                newItems.size
            }.onFailure { e ->
                runCatching {
                    db.referenceSourceDao().getById(sourceId)?.let { s ->
                        db.referenceSourceDao().upsert(s.copy(lastSyncAt = System.currentTimeMillis(), lastStatus = "ERROR", lastError = e.message?.take(300)))
                    }
                }
            }
        }
    }

    private fun parseSeen(json: String): Set<String> = runCatching {
        appJson.parseToJsonElement(json).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
    }.getOrDefault(emptySet())

    suspend fun syncDueSources(): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        var n = 0
        for (s in db.referenceSourceDao().listEnabled()) {
            val due = s.lastSyncAt == null || now - s.lastSyncAt >= s.intervalMinutes * 60_000L
            if (due) { syncSource(s.id); n++ }
        }
        n
    }
}

class ProactiveService(
    private val db: AetherDatabase,
    private val botManager: BotManager,
    private val llm: LlmCompletionService,
    private val queueEngine: com.aether.controlcenter.queue.QueueEngine,
    private val notifications: NotificationCenter,
    private val zeroTrust: ZeroTrust
) {
    private val mutex = Mutex()

    suspend fun saveRule(rule: ProactiveRuleEntity): Result<ProactiveRuleEntity> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "save proactive rule")
        require(rule.name.isNotBlank()) { "Rule name is required" }
        require(rule.topic.isNotBlank()) { "Topic is required" }
        require(rule.actionType in listOf("X_POST", "TELEGRAM_POST", "DISCORD_POST")) { "Invalid action type" }
        val bot = db.botDao().getById(rule.botId) ?: throw IllegalArgumentException("Choose a valid bot for this rule")
        db.proactiveRuleDao().upsert(rule.copy(nextRunAt = if (rule.nextRunAt > 0L) rule.nextRunAt else System.currentTimeMillis()))
        rule
    }

    suspend fun runDueRules(): Int = mutex.withLock {
        val now = System.currentTimeMillis()
        val due = db.proactiveRuleDao().dueRules(now)
        due.forEach { runRuleNow(it.id) }
        due.size
    }

    suspend fun runRuleNow(id: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val rule = db.proactiveRuleDao().getById(id) ?: throw IllegalArgumentException("Rule not found")
            val bot = db.botDao().getById(rule.botId) ?: throw IllegalArgumentException("Bot for rule no longer exists")
            val targetId = rule.targetId.ifBlank { bot.defaultTargetId.orEmpty() }

            // Optional reference grounding from reference sources matching handles
            val refText = StringBuilder()
            val handles = rule.referenceHandles.split(',', '\n').map { it.trim().removePrefix("@") }.filter { it.isNotBlank() }
            if (handles.isNotEmpty()) {
                for (src in db.referenceSourceDao().listAll().filter { s -> handles.any { h -> s.handle.equals(h, ignoreCase = true) } }.take(3)) {
                    runCatching { fetchFreshSnippet(src.handle) }.getOrNull()?.let { refText.append("\nReference from @$src.handle: ").append(it) }
                }
            }

            val sys = buildString {
                append("You are creating an original proactive ${when (rule.actionType) { "X_POST" -> "X/Twitter post (max 270 characters)"; else -> "channel post (max 900 characters)" }} for topic: ${rule.topic}. ")
                append("Write ONLY the post text, engaging and accurate, no surrounding quotes. Use the user's/persona's language or topic language.")
            }
            val draft = llm.complete(
                "Create a fresh post about: ${rule.topic}." + if (refText.isNotBlank()) "\nRecent reference material:$refText" else "",
                sys, persona = rule.personaId?.let { db.personaDao().getById(it) }, maxTokensOverride = 320
            )

            val finalStatus: String
            val finalResult: String
            var err: String? = null
            if (rule.requireApproval) {
                val taskType = when (rule.actionType) {
                    "X_POST" -> "X_POST"
                    "TELEGRAM_POST" -> "TELEGRAM_POST"
                    else -> "DISCORD_POST"
                }
                val q = QueueTaskEntity(
                    id = UUID.randomUUID().toString(),
                    idempotencyKey = "proactive:${rule.id}:${System.currentTimeMillis()}",
                    type = taskType,
                    platform = when (rule.actionType) { "X_POST" -> "TWITTER"; "TELEGRAM_POST" -> "TELEGRAM"; else -> "DISCORD" },
                    botId = bot.id,
                    targetExternalId = targetId.ifBlank { null },
                    prompt = "Proactive draft on ${rule.topic}",
                    result = draft,
                    status = "WAITING_APPROVAL",
                    requireApproval = true
                )
                db.queueDao().insertIgnore(q)
                finalStatus = "WAITING_APPROVAL"
                finalResult = draft
            } else {
                if (rule.actionType == "TELEGRAM_POST" && targetId.isNotBlank()) {
                    val adminOk = botManager.isBotAdminOfChannel(bot.id, targetId).getOrDefault(false)
                    if (!adminOk) throw IllegalStateException("Bot '${bot.name}' is NOT an administrator in channel $targetId. Make it admin first.")
                }
                val kind = when (rule.actionType) { "X_POST" -> "X_POST"; "TELEGRAM_POST" -> "TELEGRAM_POST"; else -> "DISCORD_POST" }
                botManager.publishDirect(bot.id, targetId, draft, kind).getOrThrow()
                finalStatus = "POSTED"
                finalResult = draft
            }

            val now = System.currentTimeMillis()
            db.proactiveRuleDao().upsert(
                rule.copy(
                    lastRunAt = now,
                    nextRunAt = now + rule.intervalMinutes.coerceIn(5, 10080) * 60_000L,
                    lastStatus = finalStatus,
                    lastResult = finalResult.take(600),
                    lastError = err,
                    runsCount = rule.runsCount + 1
                )
            )
            notifications.notify(NotifyCategories.BOTS, "Proactive: ${rule.name}", finalResult.take(140), 0, "proactive:${rule.id}:${now / 300000}", 180_000)
            finalResult
        }.onFailure { e ->
            runCatching {
                db.proactiveRuleDao().getById(id)?.let { r ->
                    val now = System.currentTimeMillis()
                    db.proactiveRuleDao().upsert(r.copy(lastRunAt = now, nextRunAt = now + r.intervalMinutes.coerceIn(5, 10080) * 60_000L, lastStatus = "ERROR", lastError = e.message?.take(300)))
                }
            }
        }
    }

    private suspend fun fetchFreshSnippet(handle: String): String? {
        return runCatching {
            val tbot = db.botDao().listAll().firstOrNull { it.platform == "TWITTER" } ?: return null
            val tapi = botManager.twitterApiFor(tbot)
            val u = tapi.getUsersByUsername(handle) ?: return null
            tapi.getUserPosts(u.id, 3).joinToString(" | ") { it.text }
        }.getOrNull()
    }
}
