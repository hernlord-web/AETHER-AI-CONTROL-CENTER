package com.aether.controlcenter.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ModelEntity::class,
        BotEntity::class,
        PersonaEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        QueueTaskEntity::class,
        KnowledgeDocEntity::class,
        KnowledgeChunkEntity::class,
        MonitorSiteEntity::class,
        MonitorTargetEntity::class,
        SnapshotEntity::class,
        ChangeEventEntity::class,
        SubscriptionEntity::class,
        ProxyServerEntity::class,
        NotificationEntity::class,
        AuditLogEntity::class,
        NetworkEventEntity::class,
        ReferenceSourceEntity::class,
        ProactiveRuleEntity::class,
        ApiProfileEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class AetherDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun botDao(): BotDao
    abstract fun personaDao(): PersonaDao
    abstract fun queueDao(): QueueDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun monitorDao(): MonitorDao
    abstract fun networkDao(): NetworkDao
    abstract fun systemDao(): SystemDao
    abstract fun referenceSourceDao(): ReferenceSourceDao
    abstract fun proactiveRuleDao(): ProactiveRuleDao
    abstract fun apiProfileDao(): ApiProfileDao

    companion object {
        const val NAME = "aether_control_center.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE models ADD COLUMN maxTokens INTEGER NOT NULL DEFAULT 512")
                db.execSQL("ALTER TABLE models ADD COLUMN temperature REAL NOT NULL DEFAULT 0.7")
                db.execSQL("ALTER TABLE models ADD COLUMN topP REAL NOT NULL DEFAULT 0.95")
                db.execSQL("ALTER TABLE models ADD COLUMN topK INTEGER NOT NULL DEFAULT 40")
                db.execSQL("ALTER TABLE models ADD COLUMN repeatPenalty REAL NOT NULL DEFAULT 1.1")

                db.execSQL("ALTER TABLE bots ADD COLUMN pollIntervalMinutes INTEGER NOT NULL DEFAULT 3")
                db.execSQL("ALTER TABLE bots ADD COLUMN apiBaseUrl TEXT NOT NULL DEFAULT ''")

                db.execSQL(ReferenceSourcesCreateSql)
                db.execSQL(ProactiveRulesCreateSql)
                db.execSQL(ApiProfilesCreateSql)
            }
        }

        private const val ReferenceSourcesCreateSql = """
CREATE TABLE IF NOT EXISTS `reference_sources` (`id` TEXT NOT NULL, `handle` TEXT NOT NULL, `label` TEXT NOT NULL DEFAULT '', `feedUrl` TEXT NOT NULL DEFAULT '', `enabled` INTEGER NOT NULL DEFAULT 1, `intervalMinutes` INTEGER NOT NULL DEFAULT 60, `maxItemsPerRun` INTEGER NOT NULL DEFAULT 3, `autoPostEnabled` INTEGER NOT NULL DEFAULT 0, `targetBotId` TEXT, `targetChannelId` TEXT NOT NULL DEFAULT '', `llmRewrite` INTEGER NOT NULL DEFAULT 1, `personaId` TEXT, `seenIdsJson` TEXT NOT NULL DEFAULT '[]', `lastSyncAt` INTEGER, `lastStatus` TEXT NOT NULL DEFAULT 'IDLE', `lastError` TEXT, `postsCollected` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))
"""

        private const val ProactiveRulesCreateSql = """
CREATE TABLE IF NOT EXISTS `proactive_rules` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `actionType` TEXT NOT NULL, `botId` TEXT NOT NULL, `targetId` TEXT NOT NULL DEFAULT '', `topic` TEXT NOT NULL, `referenceHandles` TEXT NOT NULL DEFAULT '', `personaId` TEXT, `intervalMinutes` INTEGER NOT NULL DEFAULT 60, `requireApproval` INTEGER NOT NULL DEFAULT 0, `enabled` INTEGER NOT NULL DEFAULT 1, `lastRunAt` INTEGER, `nextRunAt` INTEGER NOT NULL DEFAULT 0, `lastStatus` TEXT NOT NULL DEFAULT 'IDLE', `lastResult` TEXT, `lastError` TEXT, `runsCount` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))
"""

        const val ApiProfilesCreateSql = """
CREATE TABLE IF NOT EXISTS `api_profiles` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `provider` TEXT NOT NULL DEFAULT 'OPENAI', `baseUrl` TEXT NOT NULL, `apiKeyCipher` TEXT NOT NULL DEFAULT '', `model` TEXT NOT NULL, `maxTokens` INTEGER NOT NULL DEFAULT 1024, `temperature` REAL NOT NULL DEFAULT 0.7, `isActive` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))
"""

        fun build(context: Context): AetherDatabase {
            val app = context.applicationContext
            fun open(): AetherDatabase = Room.databaseBuilder(app, AetherDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2)
                .setJournalMode(RoomDatabase.JournalMode.AUTOMATIC)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
            val first = open()
            try {
                // Preflight open forces Room schema validation/migration right now so we can recover safely.
                first.openHelper.writableDatabase.version
                return first
            } catch (t: Throwable) {
                runCatching { first.close() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val dbFile = app.getDatabasePath(NAME)
                val backupDir = java.io.File(app.filesDir, "db_backups").apply { mkdirs() }
                listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                    val f = java.io.File(dbFile.absolutePath + suffix)
                    if (f.exists()) runCatching { f.renameTo(java.io.File(backupDir, NAME + suffix + ".backup-$stamp")) }
                }
                java.io.File(app.filesDir, "diagnostics").apply { mkdirs() }.resolve("db_recovery.txt")
                    .writeText("DB open/migration failed at $stamp: ${t.stackTraceToString()}\nOld DB files moved to ${backupDir.absolutePath}")
                return open().also { fresh -> runCatching { fresh.openHelper.writableDatabase } }
            }
        }
    }
}
