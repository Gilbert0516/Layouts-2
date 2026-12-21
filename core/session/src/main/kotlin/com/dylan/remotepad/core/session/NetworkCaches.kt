package com.dylan.remotepad.core.session

/**
 * 「這個網路之前確認過沒有 UPnP」的負面快取（每個網路一份，24 小時）。
 *
 * 為什麼值得快取：打洞前的 UPnP 探索在沒有 IGD 的網路上會卡滿上游的 7 秒逾時
 * （`holepunch.c:816` 寫死），而大部分家用光貓、公司網路、公共 Wi-Fi 都是這種。
 * 路由器的 UPnP 設定幾乎不會一天之內改變，所以同一個網路第二次起直接跳過。
 *
 * 只記「沒找到」：找到的網路每次都要探索，因為原生端要靠那一次探索拿到閘道資訊去開埠映射。
 *
 * 兩個會讓記錄失效的情況：
 * - 打洞失敗（[invalidate]）：可能是路由器剛好在那時候沒回應，跳過 UPnP 等於少了一條路，
 *   重試與下一次連線都該重新探索；
 * - 時鐘倒退（記錄時間晚於現在）：當作過期，寧可多探索一次也不要永久跳過。
 *
 * 用牆上時鐘而不是開機時間：記錄要跨重開機存活，`elapsedRealtime` 重開就歸零。
 */
class UpnpAbsenceCache(
    private val store: NetworkMemoStore,
    private val clock: () -> Long,
    private val ttlMs: Long = TTL_MS,
) {

    /** 這個網路要不要跳過 UPnP 探索。認不出網路（key 為 null）一律不跳過。 */
    fun shouldSkip(networkKey: String?): Boolean {
        val name = nameOf(networkKey) ?: return false
        val recordedAt = store.read(name) ?: return false
        val age = clock() - recordedAt
        if (age < 0 || age >= ttlMs) {
            store.remove(name)
            return false
        }
        return true
    }

    /** 記下一次實際探索的結果；[UpnpDiscovery.UNKNOWN] 不動記錄。 */
    fun record(networkKey: String?, result: UpnpDiscovery) {
        val name = nameOf(networkKey) ?: return
        when (result) {
            UpnpDiscovery.NOT_FOUND -> store.write(name, clock())
            UpnpDiscovery.FOUND -> store.remove(name)
            UpnpDiscovery.UNKNOWN -> Unit
        }
    }

    /** 打洞失敗後呼叫：下一次（含緊接著的重試）重新探索。 */
    fun invalidate(networkKey: String?) {
        val name = nameOf(networkKey) ?: return
        store.remove(name)
    }

    private fun nameOf(networkKey: String?): String? =
        networkKey?.takeIf { it.isNotBlank() }?.let { "upnp_absent_$it" }

    companion object {
        const val TTL_MS: Long = 24L * 60 * 60 * 1000
    }
}

/**
 * 連線前 NAT 探測結果的短期快取（每個網路一份，10 分鐘，只在記憶體）。
 *
 * NAT 類型在同一個網路上短時間內不會變，但探測要花 1 到 2.5 秒。常見的連續動作
 * （免 PIN 註冊完馬上遠端連線、失敗後按重試）沒必要每次重量。不持久化：過了十分鐘
 * 或換了網路，NAT 行為就不保證一樣，而量錯的代價是第一次打洞用錯埠猜測設定。
 *
 * 時鐘用開機時間（`elapsedRealtime`），不受使用者改系統時間影響。
 */
class NatHintCache(
    private val clock: () -> Long,
    private val ttlMs: Long = TTL_MS,
) {
    private val lock = Any()
    private val entries = HashMap<String, Pair<Long, NatHint>>()

    fun get(networkKey: String?): NatHint? {
        val key = networkKey?.takeIf { it.isNotBlank() } ?: return null
        synchronized(lock) {
            val (storedAt, hint) = entries[key] ?: return null
            val age = clock() - storedAt
            if (age < 0 || age >= ttlMs) {
                entries.remove(key)
                return null
            }
            return hint
        }
    }

    fun put(networkKey: String?, hint: NatHint) {
        val key = networkKey?.takeIf { it.isNotBlank() } ?: return
        synchronized(lock) { entries[key] = clock() to hint }
    }

    companion object {
        const val TTL_MS: Long = 10L * 60 * 1000
    }
}
