package com.aether.controlcenter.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY importedAt DESC")
    fun observeAll(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models ORDER BY importedAt DESC")
    suspend fun listAll(): List<ModelEntity>

    @Query("SELECT * FROM models WHERE id = :id")
    suspend fun getById(id: String): ModelEntity?

    @Query("SELECT * FROM models WHERE path = :path LIMIT 1")
    suspend fun getByPath(path: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: ModelEntity)

    @Query("UPDATE models SET status = :status, lastError = :error WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, error: String? = null)

    @Query("UPDATE models SET status = 'IMPORTED' WHERE status = 'LOADED'")
    suspend fun clearLoadedFlags()

    @Delete
    suspend fun delete(model: ModelEntity)
}

@Dao
interface BotDao {
    @Query("SELECT * FROM bots ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<BotEntity>>

    @Query("SELECT * FROM bots ORDER BY createdAt DESC")
    suspend fun listAll(): List<BotEntity>

    @Query("SELECT * FROM bots WHERE platform = :platform AND active = 1")
    suspend fun activeByPlatform(platform: String): List<BotEntity>

    @Query("SELECT * FROM bots WHERE id = :id")
    suspend fun getById(id: String): BotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bot: BotEntity)

    @Query("UPDATE bots SET active = :active, status = :status, lastError = :error WHERE id = :id")
    suspend fun updateRuntime(id: String, active: Boolean, status: String, error: String? = null)

    @Query("UPDATE bots SET lastUpdateId = :offset, lastSyncAt = :time WHERE id = :id")
    suspend fun updateSyncOffset(id: String, offset: Long, time: Long = System.currentTimeMillis())

    @Delete
    suspend fun delete(bot: BotEntity)

    @Query("SELECT * FROM conversations WHERE botId = :botId ORDER BY updatedAt DESC")
    suspend fun conversationsForBot(botId: String): List<ConversationEntity>

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC LIMIT :limit")
    fun observeConversations(limit: Int = 100): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getConversation(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE botId = :botId AND externalChatId = :chatId LIMIT 1")
    suspend fun findConversation(botId: String, chatId: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC LIMIT :limit")
    suspend fun messagesFor(conversationId: String, limit: Int = 100): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt DESC LIMIT :limit")
    fun observeMessages(conversationId: String, limit: Int = 200): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecentMessages(limit: Int = 200): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)
}

@Dao
interface PersonaDao {
    @Query("SELECT * FROM personas ORDER BY isActive DESC, name ASC")
    fun observeAll(): Flow<List<PersonaEntity>>

    @Query("SELECT * FROM personas ORDER BY isActive DESC, name ASC")
    suspend fun listAll(): List<PersonaEntity>

    @Query("SELECT * FROM personas WHERE id = :id")
    suspend fun getById(id: String): PersonaEntity?

    @Query("SELECT * FROM personas WHERE isActive = 1 LIMIT 1")
    suspend fun active(): PersonaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(persona: PersonaEntity)

    @Query("UPDATE personas SET isActive = 0 WHERE id != :exceptId")
    suspend fun clearActive(exceptId: String)

    @Delete
    suspend fun delete(persona: PersonaEntity)
}

@Dao
interface QueueDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(task: QueueTaskEntity): Long

    @Update
    suspend fun update(task: QueueTaskEntity)

    @Query("SELECT * FROM queue_tasks WHERE id = :id")
    suspend fun getById(id: String): QueueTaskEntity?

    @Query("SELECT * FROM queue_tasks WHERE id = :id")
    fun observeById(id: String): Flow<QueueTaskEntity?>

    @Query("SELECT * FROM queue_tasks WHERE status = 'PENDING' AND nextAttemptAt <= :now ORDER BY priority ASC, createdAt ASC LIMIT 1")
    suspend fun nextPending(now: Long = System.currentTimeMillis()): QueueTaskEntity?

    @Query("SELECT * FROM queue_tasks WHERE status = 'PROCESSING'")
    suspend fun processingTasks(): List<QueueTaskEntity>

    /** How many LLM-answer tasks are waiting (PENDING or already PROCESSING). */
    @Query("SELECT COUNT(*) FROM queue_tasks WHERE type = 'AI_PROMPT' AND status IN ('PENDING', 'PROCESSING', 'PAUSED')")
    suspend fun countPendingLlm(): Int

    /**
     * LLM answers first: shift every waiting non-LLM task behind any waiting LLM task.
     * Pushed tasks get priority >= [minDemotedPriority] so repeated calls never keep stacking +100.
     */
    @Query("UPDATE queue_tasks SET priority = priority + 100 WHERE status IN ('PENDING', 'PAUSED') AND type != 'AI_PROMPT' AND priority < :minDemotedPriority AND EXISTS (SELECT 1 FROM queue_tasks WHERE type = 'AI_PROMPT' AND status IN ('PENDING', 'PROCESSING', 'PAUSED'))")
    suspend fun demotePendingNonLlm(minDemotedPriority: Int = 100): Int

    @Query("SELECT * FROM queue_tasks WHERE status = :status ORDER BY CASE WHEN :status = 'PENDING' OR :status = 'WAITING_APPROVAL' THEN priority END ASC, createdAt DESC LIMIT :limit")
    suspend fun listByStatus(status: String, limit: Int = 200): List<QueueTaskEntity>

    @Query("SELECT * FROM queue_tasks ORDER BY CASE status WHEN 'PROCESSING' THEN 0 WHEN 'PENDING' THEN 1 WHEN 'WAITING_APPROVAL' THEN 2 ELSE 3 END, priority ASC, createdAt DESC LIMIT :limit")
    fun observeAll(limit: Int = 500): Flow<List<QueueTaskEntity>>

    @Query("SELECT status, COUNT(*) AS count FROM queue_tasks GROUP BY status")
    fun observeCounts(): Flow<List<StatusCount>>

    @Query("SELECT status, COUNT(*) AS count FROM queue_tasks GROUP BY status")
    suspend fun counts(): List<StatusCount>

    @Query("UPDATE queue_tasks SET status = 'PAUSED' WHERE status = 'PENDING'")
    suspend fun pausePending()

    @Query("UPDATE queue_tasks SET status = 'PENDING' WHERE status = 'PAUSED'")
    suspend fun resumePaused()

    @Query("UPDATE queue_tasks SET status = :status, finishedAt = :time, error = :error WHERE id = :id")
    suspend fun setStatus(id: String, status: String, time: Long? = System.currentTimeMillis(), error: String? = null)

    @Query("DELETE FROM queue_tasks WHERE status IN ('COMPLETED', 'CANCELLED') AND createdAt < :before")
    suspend fun pruneHistory(before: Long)

    @Query("SELECT * FROM queue_tasks WHERE idempotencyKey = :key LIMIT 1")
    suspend fun getByIdempotencyKey(key: String): QueueTaskEntity?

    @Query("UPDATE queue_tasks SET status = 'PROCESSING', startedAt = :time, retryCount = retryCount + 1 WHERE id = :id AND status IN ('PENDING', 'APPROVED')")
    suspend fun claim(id: String, time: Long = System.currentTimeMillis()): Int

    @Query("UPDATE queue_tasks SET status = 'PENDING', nextAttemptAt = 0 WHERE status = 'PROCESSING' AND retryCount < maxRetries")
    suspend fun recoverInterrupted(): Int

    @Query("UPDATE queue_tasks SET status = 'FAILED', error = 'Interrupted by process termination; retry limit reached', finishedAt = :now WHERE status = 'PROCESSING'")
    suspend fun failUnrecoverableInterrupted(now: Long = System.currentTimeMillis()): Int
}

data class StatusCount(val status: String, val count: Int)

@Dao
interface ReferenceSourceDao {
    @Query("SELECT * FROM reference_sources ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ReferenceSourceEntity>>

    @Query("SELECT * FROM reference_sources ORDER BY createdAt DESC")
    suspend fun listAll(): List<ReferenceSourceEntity>

    @Query("SELECT * FROM reference_sources WHERE enabled = 1")
    suspend fun listEnabled(): List<ReferenceSourceEntity>

    @Query("SELECT * FROM reference_sources WHERE id = :id")
    suspend fun getById(id: String): ReferenceSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(source: ReferenceSourceEntity)

    @Delete
    suspend fun delete(source: ReferenceSourceEntity)
}

@Dao
interface ProactiveRuleDao {
    @Query("SELECT * FROM proactive_rules ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ProactiveRuleEntity>>

    @Query("SELECT * FROM proactive_rules ORDER BY createdAt DESC")
    suspend fun listAll(): List<ProactiveRuleEntity>

    @Query("SELECT * FROM proactive_rules WHERE enabled = 1 AND nextRunAt <= :now")
    suspend fun dueRules(now: Long): List<ProactiveRuleEntity>

    @Query("SELECT * FROM proactive_rules WHERE id = :id")
    suspend fun getById(id: String): ProactiveRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: ProactiveRuleEntity)

    @Delete
    suspend fun delete(rule: ProactiveRuleEntity)
}


@Dao
interface ApiProfileDao {
    @Query("SELECT * FROM api_profiles ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ApiProfileEntity>>

    @Query("SELECT * FROM api_profiles ORDER BY createdAt DESC")
    suspend fun listAll(): List<ApiProfileEntity>

    @Query("SELECT * FROM api_profiles WHERE isActive = 1 LIMIT 1")
    suspend fun active(): ApiProfileEntity?

    @Query("SELECT * FROM api_profiles WHERE id = :id")
    suspend fun getById(id: String): ApiProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ApiProfileEntity)

    @Query("UPDATE api_profiles SET isActive = (id = :id)")
    suspend fun setActiveOnly(id: String)

    @Delete
    suspend fun delete(profile: ApiProfileEntity)
}
