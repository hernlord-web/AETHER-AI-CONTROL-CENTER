package com.aether.controlcenter.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey val id: String,
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    val quantization: String,
    val architecture: String,
    val parameterLabel: String,
    val tensorCount: Long,
    val contextSize: Int,
    val threads: Int,
    @ColumnInfo(defaultValue = "512") val maxTokens: Int = 512,
    @ColumnInfo(defaultValue = "0.7") val temperature: Float = 0.7f,
    @ColumnInfo(defaultValue = "0.95") val topP: Float = 0.95f,
    @ColumnInfo(defaultValue = "40") val topK: Int = 40,
    @ColumnInfo(defaultValue = "1.1") val repeatPenalty: Float = 1.1f,
    val status: String = "IMPORTED",
    val lastError: String? = null,
    val importedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "bots")
data class BotEntity(
    @PrimaryKey val id: String,
    val platform: String, // TELEGRAM, DISCORD, YOUTUBE
    val name: String,
    val secretCipher: String, // AES-GCM encrypted token / OAuth refresh+access bundle
    val clientId: String? = null, // YouTube OAuth client id (not secret)
    val defaultTargetId: String? = null, // Telegram chat id / Discord channel id / YouTube channel id
    val guildId: String? = null, // Discord guild id
    val personaId: String? = null,
    val autoReply: Boolean = false,
    val requireApproval: Boolean = true,
    val active: Boolean = false,
    val allowedChats: String = "",
    val blockedUsers: String = "",
    val notificationsEnabled: Boolean = true,
    val status: String = "DISCONNECTED",
    val lastError: String? = null,
    val lastUpdateId: Long = 0L,
    val lastSyncAt: Long? = null,
    @ColumnInfo(defaultValue = "3") val pollIntervalMinutes: Int = 3,
    @ColumnInfo(defaultValue = "''") val apiBaseUrl: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "personas")
data class PersonaEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val systemPrompt: String,
    val traits: String = "",
    val tone: String = "Clear and professional",
    val language: String = "English",
    val responseStyle: String = "Concise",
    val behaviorRules: String = "",
    val modelId: String? = null,
    val allowKnowledge: Boolean = true,
    val allowAdminKnowledge: Boolean = false,
    val isActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "conversations",
    indices = [Index(value = ["botId", "externalChatId"], unique = true)]
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val botId: String,
    val platform: String,
    val externalChatId: String,
    val externalUserId: String = "",
    val title: String = "",
    val personaId: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "messages", indices = [Index(value = ["conversationId", "createdAt"])])
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val externalMessageId: String = "",
    val role: String, // USER, ASSISTANT, SYSTEM
    val text: String,
    val platform: String,
    val status: String = "RECEIVED", // RECEIVED, QUEUED, SENT, DRAFT, APPROVED, FAILED
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "queue_tasks",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["status", "priority", "createdAt"])
    ]
)
data class QueueTaskEntity(
    @PrimaryKey val id: String,
    val idempotencyKey: String,
    val type: String, // AI_PROMPT, TELEGRAM_REPLY, DISCORD_REPLY, YOUTUBE_REPLY, LINK_SUMMARY
    val platform: String? = null,
    val botId: String? = null,
    val conversationId: String? = null,
    val personaId: String? = null,
    val targetExternalId: String? = null,
    val prompt: String,
    val systemPrompt: String = "",
    val status: String = "PENDING",
    val priority: Int = 10,
    val requireApproval: Boolean = false,
    val extraJson: String = "{}",
    val result: String? = null,
    val error: String? = null,
    val retryCount: Int = 0,
    val maxRetries: Int = 2,
    val timeoutMs: Long = 180_000L,
    val createdAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val nextAttemptAt: Long = 0L
)

@Entity(tableName = "knowledge_docs", indices = [Index(value = ["scope", "scopeOwnerId"])])
data class KnowledgeDocEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourceType: String, // PDF, TXT, DOCX, MARKDOWN, NOTE, URL
    val sourceUri: String = "",
    val scope: String, // SHORT_TERM, LONG_TERM, CONVERSATION, PERSONA, BOT, ADMIN, TASK_CONTEXT
    val scopeOwnerId: String? = null,
    val url: String? = null,
    val charCount: Int = 0,
    val chunkCount: Int = 0,
    val expiresAt: Long? = null,
    val contentHash: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "knowledge_chunks",
    indices = [Index(value = ["docId"]), Index(value = ["scope", "ownerId"]), Index(value = ["expiresAt"])]
)
data class KnowledgeChunkEntity(
    @PrimaryKey val id: String,
    val docId: String,
    val docTitle: String,
    val scope: String,
    val ownerId: String? = null,
    val ordinal: Int,
    val text: String,
    val sourceLabel: String,
    val expiresAt: Long? = null,
    val vectorB64: String
)

@Entity(tableName = "monitor_sites", indices = [Index(value = ["url"])])
data class MonitorSiteEntity(
    @PrimaryKey val id: String,
    val url: String,
    val name: String,
    val active: Boolean = true,
    val intervalMinutes: Int = 30,
    val lastCheckAt: Long? = null,
    val lastStatus: String = "IDLE",
    val lastError: String? = null,
    val notifyOnChange: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "monitor_targets", indices = [Index(value = ["siteId"])])
data class MonitorTargetEntity(
    @PrimaryKey val id: String,
    val siteId: String,
    val label: String,
    val cssSelector: String,
    val xpath: String = "",
    val domPath: String = "",
    val elementId: String? = null,
    val classes: String = "",
    val attributesJson: String = "{}",
    val textFingerprint: String = "",
    val tagName: String = "",
    val parentTag: String = "",
    val childCount: Int = 0,
    val isExcluded: Boolean = false,
    val kind: String = "TEXT", // TEXT, HTML, PRICE, IMAGE, ATTR
    val attrName: String? = null,
    val currentValue: String = "",
    val currentHash: String = "",
    val lastConfidence: Float = 1f,
    val conditionJson: String = "",
    val intervalMinutes: Int = 0,
    val lastFound: Boolean = true,
    val lastCheckedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "snapshots", indices = [Index(value = ["targetId", "createdAt"])])
data class SnapshotEntity(
    @PrimaryKey val id: String,
    val targetId: String,
    val siteId: String,
    val valueText: String,
    val valueHtml: String = "",
    val valueHash: String,
    val status: String, // BASELINE, OK, CHANGED, NOT_FOUND, ERROR
    val diffJson: String = "{}",
    val confidence: Float = 1f,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "change_events", indices = [Index(value = ["siteId", "createdAt"])])
data class ChangeEventEntity(
    @PrimaryKey val id: String,
    val targetId: String,
    val siteId: String,
    val summary: String,
    val previousValue: String,
    val newValue: String,
    val diffJson: String = "{}",
    val triggeredRules: Boolean = false,
    val notified: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val urlCipher: String,
    val urlHash: String,
    val enabled: Boolean = true,
    val autoUpdate: Boolean = true,
    val intervalHours: Int = 24,
    val lastUpdateAt: Long? = null,
    val status: String = "NEW",
    val lastError: String? = null,
    val serverCount: Int = 0,
    val userInfo: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "proxy_servers", indices = [Index(value = ["subscriptionId"]), Index(value = ["protocol", "address", "port"], unique = false)])
data class ProxyServerEntity(
    @PrimaryKey val id: String,
    val subscriptionId: String? = null,
    val name: String,
    val protocol: String, // vmess, vless, trojan, ss, socks, http
    val address: String,
    val port: Int,
    val uuidEnc: String = "",
    val passwordEnc: String = "",
    val alterId: Int = 0,
    val security: String = "",
    val network: String = "tcp",
    val headerType: String = "none",
    val path: String = "",
    val host: String = "",
    val sni: String = "",
    val tls: Boolean = false,
    val favorite: Boolean = false,
    val latencyMs: Int? = null,
    val latencyTestedAt: Long? = null,
    val connected: Boolean = false,
    val extraJson: String = "{}",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "notifications", indices = [Index(value = ["dedupKey"]), Index(value = ["createdAt"])])
data class NotificationEntity(
    @PrimaryKey val id: String,
    val category: String,
    val title: String,
    val body: String,
    val priority: Int = 0,
    val isRead: Boolean = false,
    val delivered: Boolean = false,
    val dedupKey: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "audit_logs", indices = [Index(value = ["createdAt"])])
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val actorRole: String,
    val action: String,
    val targetType: String = "",
    val targetId: String = "",
    val success: Boolean = true,
    val detail: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "network_events", indices = [Index(value = ["createdAt"])])
data class NetworkEventEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val action: String,
    val mode: String,
    val detail: String = "",
    val success: Boolean = true,
    val uploadBytes: Long = 0,
    val downloadBytes: Long = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "reference_sources")
data class ReferenceSourceEntity(
    @PrimaryKey val id: String,
    val handle: String,
    @ColumnInfo(defaultValue = "''") val label: String = "",
    @ColumnInfo(defaultValue = "''") val feedUrl: String = "",
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(defaultValue = "60") val intervalMinutes: Int = 60,
    @ColumnInfo(defaultValue = "3") val maxItemsPerRun: Int = 3,
    @ColumnInfo(defaultValue = "0") val autoPostEnabled: Boolean = false,
    val targetBotId: String? = null,
    @ColumnInfo(defaultValue = "''") val targetChannelId: String = "",
    @ColumnInfo(defaultValue = "1") val llmRewrite: Boolean = true,
    val personaId: String? = null,
    @ColumnInfo(defaultValue = "'[]'") val seenIdsJson: String = "[]",
    val lastSyncAt: Long? = null,
    @ColumnInfo(defaultValue = "'IDLE'") val lastStatus: String = "IDLE",
    val lastError: String? = null,
    @ColumnInfo(defaultValue = "0") val postsCollected: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "proactive_rules")
data class ProactiveRuleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val actionType: String, // X_POST, TELEGRAM_POST, DISCORD_POST
    val botId: String,
    @ColumnInfo(defaultValue = "''") val targetId: String = "",
    val topic: String,
    @ColumnInfo(defaultValue = "''") val referenceHandles: String = "",
    val personaId: String? = null,
    @ColumnInfo(defaultValue = "60") val intervalMinutes: Int = 60,
    @ColumnInfo(defaultValue = "0") val requireApproval: Boolean = false,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    val lastRunAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val nextRunAt: Long = 0L,
    @ColumnInfo(defaultValue = "'IDLE'") val lastStatus: String = "IDLE",
    val lastResult: String? = null,
    val lastError: String? = null,
    @ColumnInfo(defaultValue = "0") val runsCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)


@Entity(tableName = "api_profiles")
data class ApiProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(defaultValue = "'OPENAI'") val provider: String = "OPENAI", // OPENAI, OLLAMA
    val baseUrl: String,
    @ColumnInfo(defaultValue = "''") val apiKeyCipher: String = "",
    val model: String,
    @ColumnInfo(defaultValue = "1024") val maxTokens: Int = 1024,
    @ColumnInfo(defaultValue = "0.7") val temperature: Float = 0.7f,
    @ColumnInfo(defaultValue = "0") val isActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)
