package com.dylan.remotepad.core.input.motion

import com.dylan.remotepad.core.session.Motion
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow

/** 陀螺儀、加速度與姿態來源；沒有感測器時 [available] 為 false，[motion] 不發射。 */
interface MotionSource {
    val available: Boolean
    val motion: Flow<Motion>
}

/**
 * 陀螺儀映射為右搖桿（01 §4.2）：以角速度（rad/s）乘靈敏度當作搖桿偏移。
 * 純函式，可單測。
 */
class MotionToStick(
    private val sensitivity: Float = DEFAULT_SENSITIVITY,
    private val deadZoneRadPerSec: Float = DEFAULT_DEAD_ZONE,
) {
    /** @return 右搖桿偏移（x, y），各 -1..1；Y 向下為正，所以往前傾（gyroX 正）對應向上。 */
    fun map(motion: Motion): Pair<Float, Float> {
        val yaw = strip(motion.gyroY)
        val pitch = strip(motion.gyroX)
        val x = (-yaw * sensitivity).coerceIn(-1f, 1f).noNegativeZero()
        val y = (-pitch * sensitivity).coerceIn(-1f, 1f).noNegativeZero()
        return Pair(x, y)
    }

    private fun strip(value: Float): Float = if (abs(value) < deadZoneRadPerSec) 0f else value

    private fun Float.noNegativeZero(): Float = if (this == 0f) 0f else this

    companion object {
        const val DEFAULT_SENSITIVITY: Float = 0.5f
        const val DEFAULT_DEAD_ZONE: Float = 0.05f
    }
}
