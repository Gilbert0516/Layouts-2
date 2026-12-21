package com.dylan.remotepad.core.live.chat

/**
 * Alert 的時間軸（docs/28 §5.1）：事件排隊、一次播一個，每個約 4 秒：淡入、停留、淡出。
 * 純邏輯：時間從外面給，JVM 測試直接推時間看每個時間點該顯示哪一階。
 *
 * 不透明度只分 [ALPHA_STEPS] 階（25%、50%、75%、100%）：每一階是一張事先畫好的點陣圖，
 * 淡入淡出各 3 步、每步 [STEP_MS]（約每秒 10 次更新），停留期間完全不更新。
 * 合成器每換一張圖就要重傳一次紋理，所以不做逐幀的平滑淡入。
 */
internal class AlertQueue<T>(
    private val maxPending: Int = MAX_PENDING,
) {

    /** 現在該顯示什麼。[alphaStep] 是 1..[ALPHA_STEPS]，[ALPHA_STEPS] 是完全不透明。 */
    data class Frame<T>(val item: T, val alphaStep: Int)

    private val pending = ArrayDeque<T>()
    private var current: T? = null
    private var startedAt = 0L

    /** 上一個播完的時間；兩個 alert 之間留 [GAP_MS]，不要接得太緊看起來像同一個。 */
    private var idleSince = Long.MIN_VALUE / 2

    /**
     * 排進一個。佇列滿了丟**最舊的**還沒播的：追蹤機器人洗版時，最新的那幾個比較可能是真人。
     * @return 被擠掉的那一個（測試用）
     */
    fun offer(item: T): T? {
        pending.addLast(item)
        return if (pending.size > maxPending) pending.removeFirst() else null
    }

    /** [now] 這一刻該顯示的畫面；null 表示現在沒有 alert。 */
    fun frameAt(now: Long): Frame<T>? {
        advance(now)
        val item = current ?: return null
        val step = stepAt(now - startedAt) ?: return null
        return Frame(item, step)
    }

    /** 下一次畫面會變的時間；沒有東西要播時回 null（呼叫端不用排計時器）。 */
    fun nextChangeAt(now: Long): Long? {
        advance(now)
        if (current != null) {
            val elapsed = now - startedAt
            val boundary = boundaries.firstOrNull { it > elapsed } ?: return now
            return startedAt + boundary
        }
        if (pending.isEmpty()) return null
        return maxOf(now, idleSince + GAP_MS)
    }

    fun clear() {
        pending.clear()
        current = null
    }

    val isIdle: Boolean get() = current == null && pending.isEmpty()

    private fun advance(now: Long) {
        val playing = current
        if (playing != null && now - startedAt >= TOTAL_MS) {
            current = null
            idleSince = startedAt + TOTAL_MS
        }
        if (current == null && pending.isNotEmpty() && now >= idleSince + GAP_MS) {
            current = pending.removeFirst()
            startedAt = now
        }
    }

    companion object {
        const val ALPHA_STEPS = 4
        const val STEP_MS = 100L
        const val FADE_STEPS = ALPHA_STEPS - 1
        const val FADE_MS = FADE_STEPS * STEP_MS
        const val TOTAL_MS = 4_000L
        const val HOLD_MS = TOTAL_MS - 2 * FADE_MS
        const val GAP_MS = 400L
        const val MAX_PENDING = 10

        /** 淡入 1→2→3 階、停在 4 階、淡出 3→2→1 階，之後結束。各階的開始時間。 */
        private val boundaries: List<Long> = buildList {
            for (i in 1..FADE_STEPS) add(i * STEP_MS)
            add(FADE_MS + HOLD_MS)
            for (i in 1 until FADE_STEPS) add(FADE_MS + HOLD_MS + i * STEP_MS)
            add(TOTAL_MS)
        }

        /** 播了 [elapsed] 毫秒時是第幾階；播完回 null。 */
        fun stepAt(elapsed: Long): Int? = when {
            elapsed < 0 -> null
            elapsed < FADE_MS -> (elapsed / STEP_MS).toInt() + 1
            elapsed < FADE_MS + HOLD_MS -> ALPHA_STEPS
            elapsed < TOTAL_MS -> FADE_STEPS - ((elapsed - FADE_MS - HOLD_MS) / STEP_MS).toInt()
            else -> null
        }

        /** 第 [step] 階的不透明度。 */
        fun alphaOf(step: Int): Float = step.coerceIn(1, ALPHA_STEPS).toFloat() / ALPHA_STEPS
    }
}
