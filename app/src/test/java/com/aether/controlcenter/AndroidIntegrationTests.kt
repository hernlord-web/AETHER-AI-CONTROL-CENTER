package com.aether.controlcenter

import android.app.Application
import androidx.room.Room
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.EngineState
import com.aether.controlcenter.ai.InferenceConfig
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.LinkIntelligence
import com.aether.controlcenter.knowledge.MemoryScope
import com.aether.controlcenter.monitor.ConditionGroup
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.queue.QueueEngine
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.security.ztDataStore
import com.aether.controlcenter.notify.notifyPrefs
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.security.ZeroTrustException
import com.aether.controlcenter.ui.ActionBus
import com.aether.controlcenter.ui.BC
import com.aether.controlcenter.ui.ButtonCatalog
import com.aether.controlcenter.ui.NavDest
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

suspend fun resetTestDataStores(app: android.app.Application) {
    app.ztDataStore.edit { it.clear() }
    app.notifyPrefs.edit { it.clear() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomDaoIntegrationTest {
    private lateinit var app: Application
    private lateinit var db: AetherDatabase

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close() }

    @Test fun modelsBotsAndFlowPersistence() = runBlocking {
        val m = ModelEntity(id = "m1", path = "/tmp/a.gguf", displayName = "Test GGUF", sizeBytes = 12345, quantization = "Q4_K_M", architecture = "llama", parameterLabel = "7B", tensorCount = 100, contextSize = 4096, threads = 4)
        db.modelDao().upsert(m)
        assertEquals("Test GGUF", db.modelDao().getById("m1")?.displayName)
        assertEquals(listOf("m1"), db.modelDao().observeAll().first().map { it.id })

        val bot = BotEntity(id = "b1", platform = "TELEGRAM", name = "SupportBot", secretCipher = "cipher")
        db.botDao().upsert(bot)
        assertEquals(1, db.botDao().listAll().size)
        db.botDao().updateRuntime("b1", true, "CONNECTED")
        assertTrue(db.botDao().getById("b1")!!.active)
    }

    @Test fun queueIdempotencyAtomicClaimAndCrashRecovery() = runBlocking {
        val now = System.currentTimeMillis()
        val q = QueueTaskEntity(id = "q1", idempotencyKey = "same-key", type = "AI_PROMPT", prompt = "hi", priority = 5, createdAt = now)
        assertTrue(db.queueDao().insertIgnore(q) != -1L)
        assertEquals(-1L, db.queueDao().insertIgnore(q.copy(id = "q2")).also { assertEquals(-1L, it) })
        assertEquals(1, db.queueDao().counts().sumOf { it.count })

        assertEquals(1, db.queueDao().claim("q1"))
        assertEquals(0, db.queueDao().claim("q1")) // second consumer cannot claim
        assertEquals("PROCESSING", db.queueDao().getById("q1")!!.status)

        // Simulate crash after 1 claim (retryCount=1 < maxRetries=2): must be requeued, not failed
        db.queueDao().recoverInterrupted()
        assertEquals("PENDING", db.queueDao().getById("q1")!!.status)
        assertEquals(1, db.queueDao().claim("q1")) // retryCount becomes 2
        // Simulate crash again (retryCount=2 >= maxRetries): must be FAILED
        db.queueDao().recoverInterrupted()
        db.queueDao().failUnrecoverableInterrupted(now + 10)
        assertEquals("FAILED", db.queueDao().getById("q1")!!.status)
    }

    @Test fun monitorAndKnowledgeScopeQueries() = runBlocking {
        val site = MonitorSiteEntity(id = "s1", name = "Example", url = "https://example.com")
        db.monitorDao().upsertSite(site)
        val target = MonitorTargetEntity(id = "t1", siteId = "s1", label = "Price", cssSelector = ".price", kind = "PRICE")
        db.monitorDao().upsertTarget(target)
        assertEquals(1, db.monitorDao().observeTargets("s1").first().size)
        val snap = SnapshotEntity(id = "sn1", targetId = "t1", siteId = "s1", valueText = "$100", valueHash = "abc", status = "BASELINE")
        db.monitorDao().insertSnapshot(snap)
        assertEquals(listOf("sn1"), db.monitorDao().snapshotsFor("t1", 10).map { it.id })

        val adminDoc = KnowledgeDocEntity(id = "d-admin", title = "Secret", sourceType = "NOTE", scope = "ADMIN", charCount = 20, chunkCount = 1)
        db.knowledgeDao().upsertDoc(adminDoc)
        db.knowledgeDao().insertChunks(listOf(KnowledgeChunkEntity(id = "c1", docId = "d-admin", docTitle = "Secret", scope = "ADMIN", ordinal = 0, text = "confidential token rotation schedule", sourceLabel = "note", vectorB64 = "AA==")))
        assertEquals(1, db.knowledgeDao().adminChunks().size)
        assertTrue(db.knowledgeDao().candidateChunks("ADMIN", null, "LONG_TERM").isEmpty() || db.knowledgeDao().candidateChunks("LONG_TERM", null, "LONG_TERM").none { it.scope == "ADMIN" })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityAndKeystoreTest {

    private object TestKsStore {
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32).apply { java.security.SecureRandom().nextBytes(this) }, "AES")
    }

    class InMemoryAndroidKeyStore : java.security.KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): java.security.Key? = if (alias == "aether_master_aes_v1") TestKsStore.key else null
        override fun engineGetEntry(alias: String?, param: java.security.KeyStore.ProtectionParameter?): java.security.KeyStore.Entry? =
            if (alias == "aether_master_aes_v1") java.security.KeyStore.SecretKeyEntry(TestKsStore.key) else null
        override fun engineGetCertificateChain(alias: String?): Array<java.security.cert.Certificate>? = null
        override fun engineGetCertificate(alias: String?): java.security.cert.Certificate? = null
        override fun engineGetCreationDate(alias: String?): java.util.Date? = null
        override fun engineSetKeyEntry(alias: String?, key: java.security.Key?, password: CharArray?, chain: Array<out java.security.cert.Certificate>?) {}
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out java.security.cert.Certificate>?) {}
        override fun engineSetCertificateEntry(alias: String?, cert: java.security.cert.Certificate?) {}
        override fun engineDeleteEntry(alias: String?) {}
        override fun engineAliases(): java.util.Enumeration<String> = java.util.Collections.enumeration(listOf("aether_master_aes_v1"))
        override fun engineContainsAlias(alias: String?): Boolean = alias == "aether_master_aes_v1"
        override fun engineSize(): Int = 1
        override fun engineIsKeyEntry(alias: String?): Boolean = alias == "aether_master_aes_v1"
        override fun engineIsCertificateEntry(alias: String?): Boolean = false
        override fun engineGetCertificateAlias(cert: java.security.cert.Certificate?): String? = null
        override fun engineStore(param: java.security.KeyStore.LoadStoreParameter?) {}
        override fun engineLoad(param: java.security.KeyStore.LoadStoreParameter?) {}
        override fun engineStore(stream: java.io.OutputStream?, password: CharArray?) {}
        override fun engineLoad(stream: java.io.InputStream?, password: CharArray?) {}
    }

    class Aes256KeyGeneratorSpi : javax.crypto.KeyGeneratorSpi() {
        override fun engineGenerateKey(): javax.crypto.SecretKey = javax.crypto.spec.SecretKeySpec(ByteArray(32).apply { java.security.SecureRandom().nextBytes(this) }, "AES")
        override fun engineInit(random: java.security.SecureRandom?) {}
        override fun engineInit(params: java.security.spec.AlgorithmParameterSpec?, random: java.security.SecureRandom?) {}
        override fun engineInit(keysize: Int, random: java.security.SecureRandom?) {}
    }

    class FakeAndroidKeyStoreProvider : java.security.Provider("AndroidKeyStore", 1.0, "Robolectric test keystore bridge") {
        init {
            put("KeyStore.AndroidKeyStore", InMemoryAndroidKeyStore::class.java.name)
            put("KeyGenerator.AES", Aes256KeyGeneratorSpi::class.java.name)
        }
    }

    private lateinit var app: Application
    private lateinit var db: AetherDatabase

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { resetTestDataStores(app) }
        db = Room.inMemoryDatabaseBuilder(app, AetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close() }

    @Test fun keystoreAesGcmRoundtripAndTamperDetection() {
        java.security.Security.removeProvider("AndroidKeyStore")
        java.security.Security.insertProviderAt(FakeAndroidKeyStoreProvider(), 1)
        val secret = "tg-token-123456:ABCdefSecretValue"
        val enc1 = KeystoreCipher.encrypt(secret)
        val enc2 = KeystoreCipher.encrypt(secret)
        assertTrue(enc1.startsWith("v1:"))
        assertNotEquals(enc1, enc2) // random IV
        assertFalse(enc1.contains(secret))
        assertEquals(secret, KeystoreCipher.decrypt(enc1))
        assertEquals("", KeystoreCipher.encryptNullable(""))
        assertNull(KeystoreCipher.decryptOrNull("not-a-valid-cipher"))
        // Tampered ciphertext must throw
        assertTrue(runCatching { KeystoreCipher.decrypt(enc1.dropLast(2) + "AA") }.isFailure)
        assertEquals(64, KeystoreCipher.sha256Hex("abc").length)
        assertEquals("123…e9", KeystoreCipher.redact("123456789e9"))
    }

    @Test fun zeroTrustPinLifecycleAndRbacEnforcement() = runBlocking {
        val zt = ZeroTrust(app, db)
        zt.initialize()
        assertEquals(com.aether.controlcenter.security.Role.ADMIN, zt.role.value)

        // Locking before PIN drops to VIEWER; RUN_AI denied
        zt.lockSession()
        assertEquals(com.aether.controlcenter.security.Role.VIEWER, zt.role.value)
        assertTrue(runCatching { zt.authorize(com.aether.controlcenter.security.Permission.RUN_AI, "test") }.isFailure)

        // Short PIN rejected, valid 6-digit PIN accepted
        assertTrue(runCatching { zt.setPin("12") }.isFailure || runCatching { zt.setPin("1234") }.isFailure)
        assertTrue(zt.setPin("482917"))
        assertTrue(zt.hasPin())
        assertEquals(com.aether.controlcenter.security.Role.ADMIN, zt.role.value)

        zt.lockSession()
        assertEquals(com.aether.controlcenter.security.Role.OPERATOR, zt.role.value)
        // OPERATOR cannot read admin knowledge
        assertTrue(runCatching { zt.authorize(com.aether.controlcenter.security.Permission.READ_ADMIN_KNOWLEDGE, "admin read") }.isFailure)
        assertFalse(zt.unlock("000000"))
        assertTrue(zt.unlock("482917"))
        assertEquals(com.aether.controlcenter.security.Role.ADMIN, zt.role.value)
        assertTrue(db.systemDao().listAuditLogs(100).isNotEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueueEngineIntegrationTest {
    private lateinit var app: Application
    private lateinit var db: AetherDatabase

    private class FakeEngine : AIModelEngine {
        override val state: StateFlow<EngineState> = MutableStateFlow(EngineState())
        val prompts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val maxActive = AtomicInteger(0)
        private val active = AtomicInteger(0)
        val failOnPrompt: (String) -> Boolean = { false }
        private val failRef = failOnPrompt

        override suspend fun loadModel(model: ModelEntity): Result<Unit> = Result.success(Unit)
        override suspend fun unloadModel(): Result<Unit> = Result.success(Unit)
        override fun cancelGeneration() {}

        override fun generate(prompt: String, systemPrompt: String, config: InferenceConfig): Flow<String> = flow {
            val now = active.incrementAndGet()
            maxActive.updateAndGet { m -> maxOf(m, now) }
            try {
                prompts.add(prompt)
                kotlinx.coroutines.delay(60)
                emit("reply:")
                kotlinx.coroutines.delay(40)
                emit(prompt.take(12))
            } finally {
                active.decrementAndGet()
            }
        }
    }

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { resetTestDataStores(app) }
        db = Room.inMemoryDatabaseBuilder(app, AetherDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() { db.close() }

    private suspend fun makeEngine(zt: ZeroTrust, fake: AIModelEngine): QueueEngine {
        val ke = KnowledgeEngine(app, db)
        val li = LinkIntelligence(ke)
        val nc = NotificationCenter(app, db)
        val qe = QueueEngine(db, fake, ke, li, nc, zt, botManagerProvider = { error("BotManager must not be called in test path") })
        zt.initialize()
        return qe
    }

    private suspend fun awaitTasks(db: AetherDatabase, ids: List<String>, predicate: (List<QueueTaskEntity>) -> Boolean) {
        withTimeout(25_000) {
            while (true) {
                val list = ids.mapNotNull { db.queueDao().getById(it) }
                if (predicate(list)) return@withTimeout
                kotlinx.coroutines.delay(100)
            }
        }
    }

    @Test fun strictSequentialPriorityOrderAndNoOverlap() = runBlocking {
        val zt = ZeroTrust(app, db)
        val fake = FakeEngine()
        val qe = makeEngine(zt, fake)
        qe.pauseQueue()
        qe.startLoop()
        // Enqueue with distinct priorities: lower number executes first (20 then 5 then 10 order expected: 5, 10, 20)
        val ids = mutableListOf<String>()
        for ((p, label) in listOf(20 to "low-prio", 5 to "high-prio", 10 to "mid-prio")) {
            val id = UUID.randomUUID().toString()
            ids.add(id)
            db.queueDao().insertIgnore(QueueTaskEntity(id = id, idempotencyKey = "k-$label", type = "AI_PROMPT", prompt = "$label-unique", priority = p))
        }
        qe.resumeQueue()
        awaitTasks(db, ids) { list -> list.size == 3 && list.all { it.status == "COMPLETED" } }
        qe.stopLoop()
        assertEquals(1, fake.maxActive.get())
        assertEquals(listOf("high-prio-unique", "mid-prio-unique", "low-prio-unique"), fake.prompts.map { it.trim() })
        assertTrue(db.queueDao().getById(ids[1])!!.result!!.startsWith("reply:"))
    }

    @Test fun approvalGateNeverCallsBotBeforeApprovalAndRejectsCleanly() = runBlocking {
        val zt = ZeroTrust(app, db)
        val fake = FakeEngine()
        val qe = makeEngine(zt, fake)
        qe.startLoop()
        val task = QueueTaskEntity(
            id = "out1", idempotencyKey = "yt-c-1", type = "YOUTUBE_REPLY", platform = "YOUTUBE",
            prompt = "Where can I buy this?", priority = 20, requireApproval = true, targetExternalId = "comment123"
        )
        qe.enqueueIncoming(task)
        awaitTasks(db, listOf("out1")) { it.firstOrNull()?.status == "WAITING_APPROVAL" }
        val waiting = db.queueDao().getById("out1")!!
        assertTrue(!waiting.result.isNullOrBlank())
        // Duplicate idempotency key must not enqueue second row
        qe.enqueueIncoming(task.copy(id = "out2"))
        assertEquals(1, db.queueDao().listByStatus("WAITING_APPROVAL", 50).size)

        qe.rejectTask("out1")
        assertEquals("CANCELLED", db.queueDao().getById("out1")!!.status)
        qe.stopLoop()
    }

    @Test fun retryLimitMarksPersistentFailureFailed() = runBlocking {
        val zt = ZeroTrust(app, db)
        val failingEngine = object : AIModelEngine {
            override val state: StateFlow<EngineState> = MutableStateFlow(EngineState())
            override suspend fun loadModel(model: ModelEntity) = Result.success(Unit)
            override suspend fun unloadModel() = Result.success(Unit)
            override fun cancelGeneration() {}
            override fun generate(prompt: String, systemPrompt: String, config: InferenceConfig): Flow<String> = flow {
                throw IllegalStateException("Simulated GPU/CPU inference failure")
            }
        }
        val qe = makeEngine(zt, failingEngine)
        val id = qe.enqueueAiPrompt("trigger failure", priority = 1).getOrThrow()
        awaitTasks(db, listOf(id)) { it.firstOrNull()?.status == "FAILED" }
        val t = db.queueDao().getById(id)!!
        assertTrue(t.error!!.contains("Simulated GPU/CPU inference failure"))
        assertTrue(t.retryCount >= t.maxRetries)
        qe.stopLoop()
    }

    @Test fun viewerCannotEnqueueAiPrompt() = runBlocking {
        val zt = ZeroTrust(app, db)
        zt.initialize()
        val qe = makeEngine(zt, FakeEngine())
        zt.setPin("987654")
        zt.lockSession() // OPERATOR after PIN configured
        assertEquals(com.aether.controlcenter.security.Role.OPERATOR, zt.role.value)
        assertTrue(zt.unlock("987654")) // ADMIN
        zt.setSessionRole(com.aether.controlcenter.security.Role.VIEWER) // explicit RBAC VIEWER role
        assertEquals(com.aether.controlcenter.security.Role.VIEWER, zt.role.value)
        val r = qe.enqueueAiPrompt("should be denied")
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is ZeroTrustException)
        assertEquals(0, db.queueDao().counts().sumOf { it.count })
        qe.stopLoop()
    }

}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ButtonContractManifestTest {
    @Test fun allButtonContractsAreValidAndUnique() {
        val all = ButtonCatalog.all
        assertTrue(all.size >= 100)
        assertEquals(all.size, all.map { it.id }.distinct().size)
        val errors = ActionBus.verifyManifest(all, BC.KNOWN_SERVICES)
        assertTrue("Manifest errors: $errors", errors.isEmpty())
        val validRoutes = NavDest.all.map { it.route }.toSet() + "*"
        all.forEach { c ->
            assertTrue("${c.id} invalid route ${c.route}", c.route in validRoutes)
            assertTrue(c.loadingState.isNotBlank() && c.successState.isNotBlank() && c.errorState.isNotBlank())
            assertTrue(c.disabledWhen.isNotBlank())
        }
        for (d in NavDest.all) {
            assertEquals(d.route, ButtonCatalog.drawerFor(d.route).route)
        }
    }

    @Test fun allRoutesRegisteredAndUnique() {
        assertTrue(NavDest.all.size >= 15)
        assertEquals(NavDest.all.size, NavDest.all.map { it.route }.distinct().size)
    }
}
