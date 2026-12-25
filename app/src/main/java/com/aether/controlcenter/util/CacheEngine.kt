package com.aether.controlcenter.util

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded two-tier (RAM LRU + disk TTL) cache engine used by web search, IP intel, subscription hunter
 * and reference fetchers. Atomic temp-file writes prevent torn cache entries after process kill.
 */
class CacheEngine(private val rootDir: File, private val maxDiskBytes: Long = 64L * 1024 * 1024, private val maxMemEntries: Int = 256) {
    constructor(context: Context) : this(File(context.cacheDir, "aether_engine_cache"))

    data class Entry(val value: String, val expiresAt: Long, val etag: String = "", val lastModified: String = "")

    private data class MemItem(val value: String, val expiresAt: Long, val size: Long, val etag: String, val lastModified: String)

    private val mem = object : LinkedHashMap<String, MemItem>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MemItem>?): Boolean = size > maxMemEntries
    }
    private val hits = AtomicLong(0)
    private val misses = AtomicLong(0)

    private fun keyOf(namespace: String, key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$namespace|$key".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun diskFile(keyHash: String) = File(rootDir, "$keyHash.cache")

    fun get(namespace: String, key: String): String? = synchronized(mem) {
        val h = keyHash(namespace, key)
        val now = System.currentTimeMillis()
        val m = mem[h]
        if (m != null) {
            if (m.expiresAt > now) { hits.incrementAndGet(); return m.value }
            mem.remove(h)
        }
        val f = diskFile(h)
        if (!f.exists()) { misses.incrementAndGet(); return null }
        return runCatching {
            val bytes = f.readBytes()
            val bb = ByteBuffer.wrap(bytes)
            val metaLen = bb.int
            if (metaLen <= 0 || metaLen > 4096 || metaLen + 4 > bytes.size) throw IllegalStateException("bad header")
            val metaBytes = ByteArray(metaLen)
            bb.get(metaBytes)
            val meta = String(metaBytes, Charsets.UTF_8).split("\n")
            val exp = meta.getOrNull(0)?.toLongOrNull() ?: 0L
            val etag = meta.getOrElse(1) { "" }
            val lm = meta.getOrElse(2) { "" }
            val bodyBytes = ByteArray(bytes.size - 4 - metaLen)
            bb.get(bodyBytes)
            if (exp <= now) { f.delete(); misses.incrementAndGet(); return null }
            val text = String(bodyBytes, Charsets.UTF_8)
            mem[h] = MemItem(text, exp, bytes.size.toLong(), etag, lm)
            hits.incrementAndGet()
            text
        }.getOrElse {
            f.delete()
            misses.incrementAndGet()
            null
        }
    }

    fun put(namespace: String, key: String, value: String, ttlMs: Long, etag: String = "", lastModified: String = "") {
        if (value.isBlank() || ttlMs <= 0) return
        val exp = System.currentTimeMillis() + ttlMs
        val h = keyHash(namespace, key)
        val body = value.toByteArray(Charsets.UTF_8)
        val meta = "$exp\n${etag.take(200).replace("\n", "")}\n${lastModified.take(200).replace("\n", "")}".toByteArray(Charsets.UTF_8)
        synchronized(mem) {
            mem[h] = MemItem(value, exp, (4 + meta.size + body.size).toLong(), etag, lastModified)
        }
        runCatching {
            rootDir.mkdirs()
            val f = diskFile(h)
            val tmp = File(rootDir, "$h.cache.tmp")
            tmp.writeBytes(ByteBuffer.allocate(4).putInt(meta.size).array() + meta + body)
            if (!tmp.renameTo(f)) {
                f.writeBytes(ByteBuffer.allocate(4).putInt(meta.size).array() + meta + body)
                tmp.delete()
            }
        }
    }

    private fun keyHash(namespace: String, key: String) = keyOf(namespace, key)

    fun clearAll(): Long {
        synchronized(mem) { mem.clear() }
        var freed = 0L
        rootDir.listFiles()?.forEach { if (it.isFile && it.delete()) freed += it.length() }
        runCatching { (rootDir.parentFile?.let { File(it, "aether_engine_cache") }) }
        return freed
    }

    fun stats(): CacheStats = synchronized(mem) {
        var diskBytes = 0L
        var files = 0
        rootDir.listFiles()?.forEach { if (it.isFile) { diskBytes += it.length(); files++ } }
        CacheStats(mem.size, files, diskBytes, hits.get(), misses.get(), maxDiskBytes)
    }

    /** Trim expired and oldest files if over budget. */
    fun prune() {
        val now = System.currentTimeMillis()
        val files = rootDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxDiskBytes && now - f.lastModified() < 48 * 3600_000L) break
            total -= f.length()
            f.delete()
        }
    }

    data class CacheStats(val memEntries: Int, val diskFiles: Int, val diskBytes: Long, val hits: Long, val misses: Long, val budgetBytes: Long)
}
