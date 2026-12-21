package com.dylan.remotepad.core.input.haptics

/** 觸覺回饋（01 §4.2）：主機 rumble 轉手機震動，以及按鍵回饋。 */
interface PadHaptics {
    /** 主機 rumble 事件，left 低頻、right 高頻，各 0..255。 */
    fun rumble(left: Int, right: Int)

    /** 按鍵回饋，strength 0（關）到 3（強）。 */
    fun buttonTap(strength: Int)

    fun stop()

    /** 沒有震動器時的空實作。 */
    object None : PadHaptics {
        override fun rumble(left: Int, right: Int) = Unit
        override fun buttonTap(strength: Int) = Unit
        override fun stop() = Unit
    }
}

/** 一次震動的振幅與時長。 */
data class RumblePulse(val amplitude: Int, val durationMs: Long) {
    val isSilent: Boolean get() = amplitude <= 0 || durationMs <= 0L
}

/**
 * rumble 與按鍵回饋的純函式映射，可單測。
 *
 * 主機的 rumble 是「持續狀態」（收到 0 才停），手機只有一顆馬達，
 * 所以每次事件排一段固定長度的脈衝，下一個事件到來時覆蓋；[rumble] 為 0 時回靜音。
 */
object RumbleMapper {
    const val RUMBLE_PULSE_MS: Long = 80L
    const val MIN_AMPLITUDE: Int = 24

    fun rumble(left: Int, right: Int): RumblePulse {
        val raw = maxOf(left.coerceIn(0, 255), right.coerceIn(0, 255))
        if (raw == 0) return RumblePulse(0, 0L)
        // 低頻馬達手感較重，權重略高
        val weighted = maxOf(left.coerceIn(0, 255), (right.coerceIn(0, 255) * 0.8f).toInt())
        return RumblePulse(weighted.coerceIn(MIN_AMPLITUDE, 255), RUMBLE_PULSE_MS)
    }

    fun buttonTap(strength: Int): RumblePulse = when (strength.coerceIn(0, 3)) {
        0 -> RumblePulse(0, 0L)
        1 -> RumblePulse(60, 10L)
        2 -> RumblePulse(120, 15L)
        else -> RumblePulse(200, 20L)
    }
}
