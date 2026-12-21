package com.dylan.remotepad.core.input.touch

import com.dylan.remotepad.core.session.ControllerState

/**
 * 上行節流（02 §6）：libchiaki 沒有下限節流，高刷觸控會把封包灌爆，
 * 所以對外發射不高於 [maxRateHz]，合併期間只保留最後狀態。純 Kotlin，時間由呼叫端傳入。
 *
 * 用法：每次引擎輸出呼叫 [offer]，回傳非 null 就立刻下送；回傳 null 表示暫存，
 * 之後以固定週期呼叫 [flush] 把暫存的最後狀態送出。
 */
class InputMerger(maxRateHz: Int = DEFAULT_MAX_RATE_HZ) {

    private val minIntervalMs: Long = (1000L / maxRateHz.coerceIn(1, 1000)).coerceAtLeast(1L)
    private var lastSentMs: Long? = null
    private var lastSent: ControllerState? = null
    private var pending: ControllerState? = null

    val hasPending: Boolean get() = pending != null

    fun offer(state: ControllerState, nowMs: Long): ControllerState? {
        if (state == lastSent && pending == null) return null
        if (intervalElapsed(nowMs)) {
            pending = null
            return send(state, nowMs)
        }
        pending = state
        return null
    }

    fun flush(nowMs: Long): ControllerState? {
        val state = pending ?: return null
        if (!intervalElapsed(nowMs)) return null
        pending = null
        if (state == lastSent) return null
        return send(state, nowMs)
    }

    fun reset() {
        lastSentMs = null
        lastSent = null
        pending = null
    }

    private fun intervalElapsed(nowMs: Long): Boolean {
        val last = lastSentMs ?: return true
        return nowMs - last >= minIntervalMs
    }

    private fun send(state: ControllerState, nowMs: Long): ControllerState {
        lastSent = state
        lastSentMs = nowMs
        return state
    }

    companion object {
        const val DEFAULT_MAX_RATE_HZ: Int = 250
    }
}
