package com.aether.controlcenter

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.EngineState
import com.aether.controlcenter.ai.InferenceConfig
import com.aether.controlcenter.bot.PersonaService
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.MemoryScope
import com.aether.controlcenter.monitor.ConditionGroup
import com.aether.controlcenter.monitor.ConditionRule
import com.aether.controlcenter.monitor.TargetDescriptor
import com.aether.controlcenter.monitor.WebMonitorService
import com.aether.controlcenter.monitor.parseSelectorPayload
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.notify.NotifyCategories
import com.aether.controlcenter.security.ZeroTrust
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServiceLayerIntegrationTests {
    private lateinit var app: Application
    private lateinit var db: AetherDatabase

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { resetTestDataStores(app) }
        db = Room.inMemoryDatabaseBuilder(app, AetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close() }

    private class NoopEngine : AIModelEngine {
        override val state: StateFlow<EngineState> = MutableStateFlow(EngineState())
        override suspend fun loadModel(model: ModelEntity): Result<Unit> = Result.success(Unit)
        override suspend fun unloadModel(): Result<Unit> = Result.success(Unit)
        override fun cancelGeneration() {}
        override fun generate(prompt: String, systemPrompt: String, config: InferenceConfig): Flow<String> =
            kotlinx.coroutines.flow.flowOf("preview-ok")
    }

    @Test fun notificationPersistenceDedupAndCategoryToggle() = runBlocking {
        val nc = NotificationCenter(app, db)
        // Category enabled, priority 2 critical -> recorded in history
        nc.notify(NotifyCategories.WEB, "Change A", "Price dropped", 2, "dedup-key-1", 60_000)
        nc.notify(NotifyCategories.WEB, "Change A duplicate", "Same event again", 2, "dedup-key-1", 60_000)
        val list1 = db.systemDao().observeNotifications(20).first()
        assertEquals(1, list1.size)
        assertEquals("Change A", list1[0].title)

        // Disable web category in settings, verify row still persisted as history with delivered=false
        val current = nc.settings.first()
        nc.updateSettings(current.copy(categoryWeb = false))
        nc.notify(NotifyCategories.WEB, "Silent web change", "Web category muted", 2, "dedup-key-2", 60_000)
        val list2 = db.systemDao().observeNotifications(20).first()
        assertEquals(2, list2.size)
        val silent = list2.first { it.title == "Silent web change" }
        assertFalse(silent.delivered)
    }

    @Test fun personaCrudActivationDuplicateAndBotAssignment() = runBlocking {
        val zt = ZeroTrust(app, db); zt.initialize()
        val ps = PersonaService(db, NoopEngine(), KnowledgeEngine(app, db), zt)
        ps.createDefaultIfEmpty()
        val existing = ps.createDefaultIfEmpty()
        val p = ps.save(PersonaEntity(id = UUID.randomUUID().toString(), name = "Support Specialist", systemPrompt = "Be helpful and accurate.", isActive = false)).getOrThrow()
        ps.activate(p.id)
        assertEquals(p.id, db.personaDao().active()?.id)

        val dup = ps.duplicate(p)
        assertTrue(dup.name.contains("Copy"))
        assertNotEquals(p.id, dup.id)

        db.botDao().upsert(BotEntity(id = "bot-p", platform = "TELEGRAM", name = "TBot", secretCipher = ""))
        ps.assignToBot(p.id, "bot-p")
        assertEquals(p.id, db.botDao().getById("bot-p")!!.personaId)
        ps.delete(dup)
        assertNull(db.personaDao().getById(dup.id))
    }

    @Test fun knowledgeScopesTtlAndAdminIsolation() = runBlocking {
        val ke = KnowledgeEngine(app, db)
        val zt = ZeroTrust(app, db); zt.initialize()

        // Save unique admin secret phrase into ADMIN scope
        ke.addText("Admin PIN Policy", "ZephyrQuasar custom admin override phrase for rotation policy", "NOTE", "test", MemoryScope.ADMIN).getOrThrow()
        // Save general long-term knowledge
        ke.addText("Keyboard Guide", "Mechanical keyboard switches come in linear tactile and clicky variants.", "NOTE", "test", MemoryScope.LONG_TERM).getOrThrow()

        val publicResults = ke.retrieve("ZephyrQuasar admin override phrase", limit = 5, forAdmin = false)
        assertFalse("Admin knowledge leaked into non-admin retrieval!", publicResults.any { it.scope == MemoryScope.ADMIN.name })

        val adminResults = ke.retrieve("ZephyrQuasar admin override phrase", limit = 5, forAdmin = true)
        assertTrue("Expected admin knowledge in admin pool retrieval", adminResults.any { it.scope == MemoryScope.ADMIN.name })

        val kbResults = ke.retrieve("mechanical keyboard linear tactile switches", limit = 5, forAdmin = false)
        assertTrue(kbResults.any { it.docTitle == "Keyboard Guide" })
        assertTrue(ke.formatRagContext(kbResults).isNotBlank())

        // Short expiry task context purged
        ke.addText("Ephemeral task note", "temporary scratchpad context for task", "NOTE", "tmp", MemoryScope.TASK_CONTEXT, customTtlMs = -10_000L).getOrThrow()
        ke.purgeExpired()
        assertTrue(db.knowledgeDao().docsByScope(MemoryScope.TASK_CONTEXT.name).none { it.title == "Ephemeral task note" })
    }

    @Test fun webMonitorBaselinePriceConditionChangeAndTargetNotFound() = runBlocking {
        val zt = ZeroTrust(app, db); zt.initialize()
        val nc = NotificationCenter(app, db)
        val service = WebMonitorService(db, nc, zt) { null }

        val site = service.addSite("Demo Shop", "http://127.0.0.1:18080/item/1", 5, true).getOrThrow()
        // Invalid CSS rejected cleanly
        assertTrue(service.addManualTarget(site.id, "BadCSS", "div[[[", "TEXT", 0, null).isFailure)

        // Selector bridge descriptors (Choose This + Exclude mode)
        val js = """
            {"selected":[
              {"css":".price","exclude":false,"descriptor":{"cssSelector":".price","xpath":"","domPath":"","elementId":"p1","classes":"price","attributesJson":"{}","textFingerprint":"Price: $650","tagName":"span","parentTag":"div","childCount":0,"previewText":"Price: $650"}},
              {"css":".ad-banner","exclude":true,"descriptor":{"cssSelector":".ad-banner","xpath":"","domPath":"","elementId":"","classes":"ad-banner","attributesJson":"{}","textFingerprint":"Sponsored","tagName":"div","parentTag":"div","childCount":0,"previewText":"Sponsored"}}
            ]}
        """.trimIndent()
        val items = parseSelectorPayload(js)
        val saved = service.addTargetsFromDescriptors(site.id, items, "Shop", "PRICE", 0, ConditionGroup("OR", listOf(ConditionRule("LESS_THAN", "500")))).getOrThrow()
        assertEquals(2, saved.size)
        assertTrue(saved[1].isExcluded)
        // Manually add stock CSS target without condition (notify on any change)
        val stockTarget = service.addManualTarget(site.id, "Stock", ".stock", "TEXT", 0, null).getOrThrow()

        val html1 = """<html><body><span class="price" id="p1">$650</span><div class="stock">In Stock</div></body></html>"""
        val r1 = service.checkSite(site.id, force = true, htmlOverride = html1).getOrThrow()
        assertEquals(2, r1.checked) // excluded banner skipped
        assertEquals(0, r1.changed)

        // Price drops to $450 (<500 rule) + stock text changes -> 2 changed, rule triggered, notifications recorded
        val html2 = """<html><body><span class="price" id="p1">$450</span><div class="stock">Low Stock</div></body></html>"""
        val r2 = service.checkSite(site.id, force = true, htmlOverride = html2).getOrThrow()
        assertEquals(2, r2.changed)
        assertTrue(r2.messages.any { it.contains("rules matched") })
        val events = db.monitorDao().recentChanges(20)
        assertEquals(2, events.size)
        assertTrue(events.any { it.triggeredRules })
        val priceTarget = db.monitorDao().targetsForSite(site.id).first { it.label.startsWith("Shop") }
        assertEquals("$450", priceTarget.currentValue)
        val snaps = db.monitorDao().snapshotsFor(priceTarget.id, 10)
        assertEquals(2, snaps.size)

        // Element removed -> Target Not Found recorded, never fabricated
        val html3 = """<html><body><div class="other">Page redesigned</div></body></html>"""
        val r3 = service.checkSite(site.id, force = true, htmlOverride = html3).getOrThrow()
        assertEquals(2, r3.notFound)
        assertTrue(r3.messages.all { it.contains("Target Not Found") })
        assertEquals("PARTIAL_NOT_FOUND", db.monitorDao().getSite(site.id)!!.lastStatus)
        assertEquals(1, db.monitorDao().latestSnapshot(stockTarget.id)!!.status.let { if (it == "NOT_FOUND") 1 else 0 })
    }
}
