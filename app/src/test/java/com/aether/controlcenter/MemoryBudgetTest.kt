package com.aether.controlcenter

import com.aether.controlcenter.util.CacheEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryBudgetTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun memoryTierIsBoundedByBytesAndDropsToDisk() {
        val cache = CacheEngine(tmp.newFolder("cache"), maxMemEntries = 256)
        val big = "x".repeat(512 * 1024)
        // 16 x 512 KB = 8 MB: the 4 MB RAM budget must evict the oldest entries, but they stay readable from disk.
        for (i in 0 until 16) cache.put("ns", "k$i", "$i:$big", ttlMs = 60_000)
        assert(cache.memoryBytes() <= 4L * 1024 * 1024) { "memory tier exceeded budget: ${cache.memoryBytes()}" }
        assert(cache.memoryEntries() in 1..8) { "unexpected RAM entries: ${cache.memoryEntries()}" }
        assert(cache.memoryEntries() < 16)
        // Evicted from RAM, still served from disk.
        val first = cache.get("ns", "k0")
        assert(first != null && first.startsWith("0:"))
        assert(cache.get("ns", "k15")!!.startsWith("15:"))
    }

    @Test
    fun trimMemoryDropsRamButKeepsDiskEntries() {
        val cache = CacheEngine(tmp.newFolder("cache2"))
        cache.put("ns", "a", "value-a", ttlMs = 60_000)
        assertEquals(1, cache.memoryEntries())
        cache.trimMemory()
        assertEquals(0, cache.memoryEntries())
        assertEquals(0L, cache.memoryBytes())
        assertEquals("value-a", cache.get("ns", "a"))
        assertNull(cache.get("ns", "missing"))
    }
}
