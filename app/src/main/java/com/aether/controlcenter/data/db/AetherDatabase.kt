package com.aether.controlcenter.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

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
        NetworkEventEntity::class
    ],
    version = 1,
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

    companion object {
        const val NAME = "aether_control_center.db"

        fun build(context: Context): AetherDatabase =
            Room.databaseBuilder(context.applicationContext, AetherDatabase::class.java, NAME)
                .setJournalMode(RoomDatabase.JournalMode.AUTOMATIC)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}
