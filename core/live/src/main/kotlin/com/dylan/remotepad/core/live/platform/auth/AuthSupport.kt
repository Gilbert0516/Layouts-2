package com.dylan.remotepad.core.live.platform.auth

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

/**
 * 以帳號為 key 的短效快取。觀看人數、直播資訊這類畫面會反覆問的東西用它擋一下：
 * YouTube 整個專案每天只有 10,000 單位配額（docs/28 §10），膠囊每幾秒問一次會在幾百人用的時候燒光。
 */
internal class TtlCache<V : Any>(private val ttlMs: Long, private val clock: () -> Long) {
    private class Entry<V>(val value: V?, val atMs: Long)

    private val map = ConcurrentHashMap<String, Entry<V>>()

    /** 命中回 [Hit]（值可能是 null：「沒在直播」也要快取，不然沒開播時每次都打 API）；沒命中回 null。 */
    fun get(key: String): Hit<V>? {
        val e = map[key] ?: return null
        if (clock() - e.atMs >= ttlMs) return null
        return Hit(e.value)
    }

    fun put(key: String, value: V?) {
        map[key] = Entry(value, clock())
    }

    fun invalidate(key: String) {
        map.remove(key)
    }

    class Hit<V>(val value: V?)
}

/** 每個帳號一把鎖：token refresh 必須排隊（Twitch 的 refresh token 用一次就失效，同時 refresh 兩次會把自己登出）。 */
internal class AccountLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()
    fun of(id: String): Mutex = locks.getOrPut(id) { Mutex() }
}

/** client id 從 Remote Config 讀（brief：不寫死在程式碼裡，之後要能換）。讀不到當作沒設定。 */
internal fun AppRemoteConfig.clientId(key: String): String = try {
    string(key, "").trim()
} catch (_: Exception) {
    ""
}
