package com.dylan.remotepad.core.live.engine.scene

/**
 * 點陣圖圖層的快取（docs/28 §8.1 第 3 點：不變的東西不重畫、不重傳紋理）。純邏輯，值的型別是泛型，
 * JVM 測試用假值就能跑。
 *
 * - **slot**：一個圖層位置的穩定名字，同時拿來當 `BitmapLayer.id`。名字裡帶畫布尺寸，
 *   雙格式兩張畫布輪流 compose 時各用各的 slot，不會互相把對方的版本洗掉。
 * - **key**：決定內容的所有輸入（文字、像素尺寸、檔案路徑與修改時間、語言）。跟上次一樣就沿用
 *   同一個值與 [Entry.version]；不一樣就重畫並拿一個新的 version。
 * - 畫失敗（圖片解碼不了）也記下來（`value == null`），同一個 key 不會每次 compose 都再解一次。
 *
 * 記憶體：超過 [budgetBytes] 時，從最久沒用到的 slot 開始丟，這一輪 compose 用到的不丟。
 * 丟掉的值**不 recycle**：合成器可能還在用上一份場景（`setScene` 是非同步的），交給 GC 收。
 *
 * 單執行緒使用（引擎執行緒），不做同步。
 */
internal class SlotCache<V : Any>(
    private val budgetBytes: Long,
    private val sizeOf: (V) -> Long,
) {

    class Entry<V : Any>(val key: Any, val value: V?, val version: Long, internal var lastPass: Long)

    private val entries = LinkedHashMap<String, Entry<V>>()
    private var nextVersion = 1L
    private var pass = 0L

    /** 每次 compose 開頭呼叫一次。 */
    fun beginPass() {
        pass++
    }

    /**
     * 取 [slot] 的內容；[key] 跟上次不同（或第一次）才呼叫 [render]。
     * [render] 丟例外時當作畫失敗，不往外丟——場景組不起來比少一層嚴重。
     */
    fun get(slot: String, key: Any, render: () -> V?): Entry<V> {
        val existing = entries[slot]
        if (existing != null && existing.key == key) {
            existing.lastPass = pass
            return existing
        }
        val value = try {
            render()
        } catch (t: Throwable) {
            if (t is VirtualMachineError) throw t
            null
        }
        val entry = Entry(key, value, nextVersion++, pass)
        entries[slot] = entry
        trim()
        return entry
    }

    val totalBytes: Long
        get() = entries.values.sumOf { e -> e.value?.let(sizeOf) ?: 0L }

    val size: Int get() = entries.size

    fun contains(slot: String): Boolean = entries.containsKey(slot)

    fun clear() {
        entries.clear()
    }

    private fun trim() {
        var total = totalBytes
        if (total <= budgetBytes) return
        val victims = entries.entries
            .filter { it.value.lastPass < pass }
            .sortedBy { it.value.lastPass }
        for (victim in victims) {
            if (total <= budgetBytes) break
            total -= victim.value.value?.let(sizeOf) ?: 0L
            entries.remove(victim.key)
        }
    }
}
