package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkCachesTest {

    private class MemoryStore : NetworkMemoStore {
        val values = HashMap<String, Long>()
        override fun read(name: String): Long? = values[name]
        override fun write(name: String, value: Long) {
            values[name] = value
        }
        override fun remove(name: String) {
            values.remove(name)
        }
    }

    private var now = 1_000_000L
    private val clock = { now }

    // ---- UpnpAbsenceCache ----

    @Test
    fun `a network with no gateway is skipped until the ttl runs out`() {
        val cache = UpnpAbsenceCache(MemoryStore(), clock)
        assertFalse(cache.shouldSkip("home"))
        cache.record("home", UpnpDiscovery.NOT_FOUND)
        assertTrue(cache.shouldSkip("home"))

        now += UpnpAbsenceCache.TTL_MS - 1
        assertTrue(cache.shouldSkip("home"))
        now += 1
        assertFalse(cache.shouldSkip("home"))
    }

    @Test
    fun `the record is per network`() {
        val cache = UpnpAbsenceCache(MemoryStore(), clock)
        cache.record("home", UpnpDiscovery.NOT_FOUND)
        assertFalse(cache.shouldSkip("office"))
    }

    @Test
    fun `found and unknown results never cause a skip`() {
        val store = MemoryStore()
        val cache = UpnpAbsenceCache(store, clock)
        cache.record("home", UpnpDiscovery.UNKNOWN)
        assertFalse(cache.shouldSkip("home"))
        cache.record("home", UpnpDiscovery.NOT_FOUND)
        // 之後路由器開了 UPnP：找到就把舊記錄清掉
        cache.record("home", UpnpDiscovery.FOUND)
        assertFalse(cache.shouldSkip("home"))
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun `unknown stays out of the way of an existing record`() {
        val cache = UpnpAbsenceCache(MemoryStore(), clock)
        cache.record("home", UpnpDiscovery.NOT_FOUND)
        cache.record("home", UpnpDiscovery.UNKNOWN)
        assertTrue(cache.shouldSkip("home"))
    }

    @Test
    fun `a punch failure invalidates the record so the retry searches again`() {
        val cache = UpnpAbsenceCache(MemoryStore(), clock)
        cache.record("home", UpnpDiscovery.NOT_FOUND)
        cache.invalidate("home")
        assertFalse(cache.shouldSkip("home"))
    }

    @Test
    fun `an unidentified network is never cached`() {
        val store = MemoryStore()
        val cache = UpnpAbsenceCache(store, clock)
        cache.record(null, UpnpDiscovery.NOT_FOUND)
        cache.record("", UpnpDiscovery.NOT_FOUND)
        assertFalse(cache.shouldSkip(null))
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun `a clock that went backwards expires the record`() {
        val cache = UpnpAbsenceCache(MemoryStore(), clock)
        cache.record("home", UpnpDiscovery.NOT_FOUND)
        now -= 60_000
        assertFalse(cache.shouldSkip("home"))
    }

    @Test
    fun `the record survives a new cache instance over the same store`() {
        // 模擬行程重啟：記錄在 store 裡，不在記憶體
        val store = MemoryStore()
        UpnpAbsenceCache(store, clock).record("home", UpnpDiscovery.NOT_FOUND)
        assertTrue(UpnpAbsenceCache(store, clock).shouldSkip("home"))
    }

    // ---- NatHintCache ----

    private val hint = NatHint(symmetric = false, cgnat = false, needsPortGuessing = false, publicIpv4 = "113.87.1.2")

    @Test
    fun `a nat hint is reused within ten minutes on the same network`() {
        val cache = NatHintCache(clock)
        cache.put("home", hint)
        now += NatHintCache.TTL_MS - 1
        assertEquals(hint, cache.get("home"))
        assertNull(cache.get("office"))
        now += 1
        assertNull(cache.get("home"))
    }

    @Test
    fun `nat hints are not cached without a network key`() {
        val cache = NatHintCache(clock)
        cache.put(null, hint)
        assertNull(cache.get(null))
    }
}
