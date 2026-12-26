package com.aether.controlcenter

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.InferenceConfig
import com.aether.controlcenter.ai.PrivateStorageReader
import com.aether.controlcenter.ai.StorageAttachment
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.ModelEntity
import com.aether.controlcenter.data.db.QueueTaskEntity
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.LinkIntelligence
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.queue.QueueEngine
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.work.BatteryOptimizationHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import androidx.room.Room
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V15ReliabilityTests {

    private lateinit var app: Context
    private lateinit var db: AetherDatabase

    private class RecordingEngine : AIModelEngine {
        override val state: StateFlow<com.aether.controlcenter.ai.EngineState> = MutableStateFlow(com.aether.controlcenter.ai.EngineState())
        val prompts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val systemPrompts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val maxActive = AtomicInteger(0)
        private val active = AtomicInteger(0)

        override suspend fun loadModel(model: ModelEntity): Result<Unit> = Result.success(Unit)
        override suspend fun unloadModel(): Result<Unit> = Result.success(Unit)
        override fun cancelGeneration() {}

        override fun generate(prompt: String, systemPrompt: String, config: InferenceConfig): Flow<String> = flow {
            val now = active.incrementAndGet()
            maxActive.updateAndGet { m -> maxOf(m, now) }
            try {
                prompts.add(prompt)
                systemPrompts.add(systemPrompt)
                delay(50)
                emit("reply:")
                delay(30)
                emit(prompt.take(10))
            } finally {
                active.decrementAndGet()
            }
        }
    }

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(PrivateStorageReader.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close() }

    private suspend fun makeQueue(engine: AIModelEngine, llmProvider: (() -> com.aether.controlcenter.ai.LlmCompletionService)? = null): QueueEngine {
        val ke = KnowledgeEngine(app, db)
        val li = LinkIntelligence(ke)
        val nc = NotificationCenter(app, db)
        val zt = ZeroTrust(app, db)
        zt.initialize()
        return QueueEngine(db, engine, ke, li, nc, zt, llmCompletionProvider = llmProvider, botManagerProvider = { error("bot not used in this test") })
    }

    private suspend fun awaitTerminal(vararg ids: String) {
        withTimeout(20_000) {
            while (true) {
                val rows = ids.mapNotNull { db.queueDao().getById(it) }
                if (rows.size == ids.size && rows.all { it.status in setOf("COMPLETED", "FAILED", "CANCELLED") }) return@withTimeout
                delay(40)
            }
        }
    }

    // ---- LLM priority lane ----

    @Test fun llmPromptJumpsAheadOfPendingBotReplies() = runBlocking {
        val engine = RecordingEngine()
        val qe = makeQueue(engine)
        qe.pauseQueue()
        qe.startLoop()

        // Bot chatter is already waiting when the user asks the LLM something.
        val botLow = QueueTaskEntity(id = "bot-low", idempotencyKey = "k-bl", type = "DISCORD_REPLY", platform = "DISCORD", prompt = "bot-low", priority = 10)
        val botHigh = QueueTaskEntity(id = "bot-high", idempotencyKey = "k-bh", type = "TELEGRAM_REPLY", platform = "TELEGRAM", prompt = "bot-high", priority = 5)
        db.queueDao().insertIgnore(botLow)
        db.queueDao().insertIgnore(botHigh)

        // User asks the LLM (chat priority 1) -> must be answered before both bot replies.
        val llmId = qe.enqueueAiPrompt("what is the capital of France?", priority = QueueEngine.PRIORITY_LLM_CHAT, source = "AI_CHAT").getOrThrow()

        qe.resumeQueue()
        awaitTerminal(botLow.id, botHigh.id, llmId)
        qe.stopLoop()

        assertEquals("LLM prompt must be processed first", "what is the capital of France?", engine.prompts.first().trim())
        // Relative order of the bot replies is preserved, just behind the LLM. (Bot replies without a
        // configured bot connector fail after generating and may be retried once by the queue; what
        // matters is that the LLM answer came first and the bot order stayed high-before-low.)
        val trimmed = engine.prompts.map { it.trim() }
        assertEquals("what is the capital of France?", trimmed.first())
        assertEquals(listOf("bot-high", "bot-low"), trimmed.drop(1).distinct())
        assertEquals(1, engine.maxActive.get())
        // The demoted bot tasks were shifted behind the LLM, not dropped.
        assertEquals(105, db.queueDao().getById("bot-high")!!.priority)
    }

    @Test fun llmPriorityBoostIsIdempotent() {
        val llmWaiting = true
        val bot = QueueTaskEntity(id = "b", idempotencyKey = "k", type = "TELEGRAM_REPLY", prompt = "x", priority = 5)
        val llm = QueueTaskEntity(id = "l", idempotencyKey = "k2", type = "AI_PROMPT", prompt = "y", priority = 1)
        assertEquals(105, QueueEngine.boostLlmPriority(bot, llmWaiting).priority)
        assertEquals(5, QueueEngine.boostLlmPriority(bot, false).priority)
        assertEquals(1, QueueEngine.boostLlmPriority(llm, llmWaiting).priority)
    }

    // ---- private storage attachments ----

    @Test fun attachedFileIsReadableAndSerialized() = runBlocking {
        val dir = File(app.cacheDir, "storage-test").apply { mkdirs() }
        val file = File(dir, "secret-note.txt")
        file.writeText("The launch code is ZEBRA-42. The project is called Aurora.")
        val uri = Uri.fromFile(file)

        val att = PrivateStorageReader.readUri(app, uri).getOrThrow()
        assertEquals("secret-note.txt", att.name)
        assertTrue(att.preview.contains("ZEBRA-42"))

        // Persisting + reloading the list round-trips through JSON.
        val added = PrivateStorageReader.add(app, att)
        assertEquals(1, added.size)
        val loaded = PrivateStorageReader.load(app)
        assertEquals("ZEBRA-42", loaded.first().preview.take(80).let { if (it.contains("ZEBRA-42")) "ZEBRA-42" else it })

        // Context built for the LLM includes the file contents.
        val ctx = PrivateStorageReader.buildContext(app)
        assertTrue(ctx.contains("===== FILE: secret-note.txt ====="))
        assertTrue(ctx.contains("ZEBRA-42"))

        // Removing the attachment removes it from the prompt context.
        PrivateStorageReader.remove(app, uri.toString())
        assertFalse(PrivateStorageReader.buildContext(app).contains("ZEBRA-42"))
    }

    @Test fun attachmentSerializerRoundTrip() {
        val list = listOf(StorageAttachment(uri = "content://x/1", name = "a.txt", mime = "text/plain", sizeBytes = 3, charCount = 3, preview = "abc"))
        val json = PrivateStorageReader.toJson(list)
        val back = PrivateStorageReader.fromJson(json)
        assertEquals(list, back)
        assertTrue(PrivateStorageReader.fromJson("not json").isEmpty())
    }

    // ---- battery optimization ----

    @Test fun batteryHelperReportsExemptionState() {
        // Robolectric defaults to the app being subject to battery optimization; the helper must
        // answer without throwing and the direct request must target this package.
        assertFalse(BatteryOptimizationHelper.isExempt(app))
        val intent = BatteryOptimizationHelper.directRequestIntent(app)
        assertEquals("android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", intent.action)
        assertNotNull(intent.data)
        assertTrue(intent.data.toString().endsWith(app.packageName))
        val list = BatteryOptimizationHelper.batteryListIntent()
        assertEquals("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS", list.action)
    }

    @Test fun attachmentJobIsDeferredWhenProviderIsGivenForChat() = runBlocking {
        // Chat sends attachments via explicit extra in the queue task; verify an AI_PROMPT task
        // keeps them in extraJson so the queue worker (another process restart) still has them.
        val engine = RecordingEngine()
        val qe = makeQueue(engine)
        val att = StorageAttachment(uri = "content://x/note.txt", name = "note.txt", mime = "text/plain", sizeBytes = 10, charCount = 10, preview = "hello")
        val id = qe.enqueueAiPrompt("tell me the code", priority = QueueEngine.PRIORITY_LLM_CHAT, attachments = listOf(att)).getOrThrow()
        val task = db.queueDao().getById(id)
        assertNotNull(task)
        assertTrue(task!!.extraJson.contains("note.txt"))
        assertTrue(task.extraJson.contains("content://x/note.txt"))
        qe.stopLoop()
    }
}
