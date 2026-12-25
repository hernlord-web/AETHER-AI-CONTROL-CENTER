package com.aether.controlcenter.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_docs ORDER BY updatedAt DESC LIMIT :limit")
    fun observeDocs(limit: Int = 200): Flow<List<KnowledgeDocEntity>>

    @Query("SELECT * FROM knowledge_docs WHERE scope = :scope ORDER BY updatedAt DESC")
    suspend fun docsByScope(scope: String): List<KnowledgeDocEntity>

    @Query("SELECT * FROM knowledge_docs WHERE url = :url AND scope = :scope LIMIT 1")
    suspend fun findByUrl(url: String, scope: String): KnowledgeDocEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDoc(doc: KnowledgeDocEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<KnowledgeChunkEntity>)

    @Query("DELETE FROM knowledge_chunks WHERE docId = :docId")
    suspend fun deleteChunksForDoc(docId: String)

    @Delete
    suspend fun deleteDoc(doc: KnowledgeDocEntity)

    @Query("SELECT * FROM knowledge_chunks WHERE (scope = :scope AND (ownerId IS NULL OR ownerId = :ownerId OR :ownerId = '')) OR (scope = :globalScope) LIMIT 3000")
    suspend fun candidateChunks(scope: String, ownerId: String?, globalScope: String = "LONG_TERM"): List<KnowledgeChunkEntity>

    @Query("SELECT * FROM knowledge_chunks WHERE scope = 'ADMIN' LIMIT 3000")
    suspend fun adminChunks(): List<KnowledgeChunkEntity>

    @Query("SELECT * FROM knowledge_chunks WHERE scope = 'PERSONA' AND ownerId = :personaId LIMIT 1500")
    suspend fun personaChunks(personaId: String): List<KnowledgeChunkEntity>

    @Query("SELECT * FROM knowledge_chunks WHERE scope = 'BOT' AND ownerId = :botId LIMIT 1500")
    suspend fun botChunks(botId: String): List<KnowledgeChunkEntity>

    @Query("DELETE FROM knowledge_chunks WHERE expiresAt IS NOT NULL AND expiresAt < :now")
    suspend fun deleteExpiredChunks(now: Long): Int

    @Query("DELETE FROM knowledge_docs WHERE expiresAt IS NOT NULL AND expiresAt < :now")
    suspend fun deleteExpiredDocs(now: Long): Int
}

@Dao
interface MonitorDao {
    @Query("SELECT * FROM monitor_sites ORDER BY createdAt DESC")
    fun observeSites(): Flow<List<MonitorSiteEntity>>

    @Query("SELECT * FROM monitor_sites ORDER BY createdAt DESC")
    suspend fun listSites(): List<MonitorSiteEntity>

    @Query("SELECT * FROM monitor_sites WHERE active = 1")
    suspend fun activeSites(): List<MonitorSiteEntity>

    @Query("SELECT * FROM monitor_sites WHERE id = :id")
    suspend fun getSite(id: String): MonitorSiteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSite(site: MonitorSiteEntity)

    @Delete
    suspend fun deleteSite(site: MonitorSiteEntity)

    @Query("SELECT * FROM monitor_targets WHERE siteId = :siteId ORDER BY createdAt ASC")
    fun observeTargets(siteId: String): Flow<List<MonitorTargetEntity>>

    @Query("SELECT * FROM monitor_targets WHERE siteId = :siteId ORDER BY createdAt ASC")
    suspend fun targetsForSite(siteId: String): List<MonitorTargetEntity>

    @Query("SELECT t.* FROM monitor_targets t INNER JOIN monitor_sites s ON s.id = t.siteId WHERE s.active = 1")
    suspend fun targetsForActiveSites(): List<MonitorTargetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTarget(target: MonitorTargetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTargets(targets: List<MonitorTargetEntity>)

    @Delete
    suspend fun deleteTarget(target: MonitorTargetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshot(snapshot: SnapshotEntity)

    @Query("SELECT * FROM snapshots WHERE targetId = :targetId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun snapshotsFor(targetId: String, limit: Int = 50): List<SnapshotEntity>

    @Query("SELECT * FROM snapshots WHERE targetId = :targetId ORDER BY createdAt DESC LIMIT 1")
    suspend fun latestSnapshot(targetId: String): SnapshotEntity?

    @Query("SELECT * FROM snapshots WHERE targetId = :targetId ORDER BY createdAt DESC LIMIT 1 OFFSET 1")
    suspend fun previousSnapshot(targetId: String): SnapshotEntity?

    @Query("SELECT * FROM change_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeChanges(limit: Int = 150): Flow<List<ChangeEventEntity>>

    @Query("SELECT * FROM change_events ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentChanges(limit: Int = 100): List<ChangeEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChange(event: ChangeEventEntity)

    @Query("DELETE FROM monitor_targets WHERE siteId = :siteId")
    suspend fun deleteTargetsForSite(siteId: String)

    @Query("DELETE FROM snapshots WHERE createdAt < :before")
    suspend fun pruneSnapshots(before: Long)

    @Query("DELETE FROM change_events WHERE createdAt < :before")
    suspend fun pruneChanges(before: Long)
}

@Dao
interface NetworkDao {
    @Query("SELECT * FROM subscriptions ORDER BY createdAt DESC")
    fun observeSubscriptions(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions ORDER BY createdAt DESC")
    suspend fun listSubscriptions(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE enabled = 1 AND autoUpdate = 1")
    suspend fun autoUpdateSubscriptions(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE id = :id")
    suspend fun getSubscription(id: String): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSubscription(sub: SubscriptionEntity)

    @Delete
    suspend fun deleteSubscription(sub: SubscriptionEntity)

    @Query("SELECT * FROM proxy_servers ORDER BY favorite DESC, name ASC")
    fun observeServers(): Flow<List<ProxyServerEntity>>

    @Query("SELECT * FROM proxy_servers ORDER BY favorite DESC, name ASC")
    suspend fun listServers(): List<ProxyServerEntity>

    @Query("SELECT * FROM proxy_servers WHERE subscriptionId = :subId")
    suspend fun serversForSubscription(subId: String): List<ProxyServerEntity>

    @Query("SELECT * FROM proxy_servers WHERE id = :id")
    suspend fun getServer(id: String): ProxyServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertServers(servers: List<ProxyServerEntity>)

    @Delete
    suspend fun deleteServer(server: ProxyServerEntity)

    @Query("DELETE FROM proxy_servers WHERE subscriptionId = :subId")
    suspend fun deleteServersForSubscription(subId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNetworkEvent(event: NetworkEventEntity)

    @Query("SELECT * FROM network_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeNetworkEvents(limit: Int = 100): Flow<List<NetworkEventEntity>>
}

@Dao
interface SystemDao {
    @Query("SELECT * FROM notifications ORDER BY createdAt DESC LIMIT :limit")
    fun observeNotifications(limit: Int = 200): Flow<List<NotificationEntity>>

    @Query("SELECT COUNT(*) FROM notifications WHERE isRead = 0")
    fun observeUnreadCount(): Flow<Int>

    @Query("SELECT * FROM notifications WHERE dedupKey = :key AND createdAt > :after LIMIT 1")
    suspend fun findRecentByDedupKey(key: String, after: Long): NotificationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(notification: NotificationEntity)

    @Query("UPDATE notifications SET isRead = 1 WHERE id = :id")
    suspend fun markRead(id: String)

    @Query("UPDATE notifications SET isRead = 1")
    suspend fun markAllRead()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAudit(entry: AuditLogEntity)

    @Query("SELECT * FROM audit_logs ORDER BY createdAt DESC LIMIT :limit")
    fun observeAuditLogs(limit: Int = 200): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY createdAt DESC LIMIT :limit")
    suspend fun listAuditLogs(limit: Int = 200): List<AuditLogEntity>
}
