package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.NativeButton

/** 按鍵位元遮罩。按鍵名稱不翻譯（01 §8）。 */
object ControllerButton {
    const val CROSS: Int = NativeButton.CROSS
    const val MOON: Int = NativeButton.MOON
    const val BOX: Int = NativeButton.BOX
    const val PYRAMID: Int = NativeButton.PYRAMID
    const val DPAD_LEFT: Int = NativeButton.DPAD_LEFT
    const val DPAD_RIGHT: Int = NativeButton.DPAD_RIGHT
    const val DPAD_UP: Int = NativeButton.DPAD_UP
    const val DPAD_DOWN: Int = NativeButton.DPAD_DOWN
    const val L1: Int = NativeButton.L1
    const val R1: Int = NativeButton.R1
    const val L3: Int = NativeButton.L3
    const val R3: Int = NativeButton.R3
    const val OPTIONS: Int = NativeButton.OPTIONS
    const val SHARE: Int = NativeButton.SHARE
    const val TOUCHPAD: Int = NativeButton.TOUCHPAD
    const val PS: Int = NativeButton.PS

    /**
     * 觸控板座標空間依主機世代不同（02 §6）：第四代手柄 1920×942，第五代手柄 1919×1079。
     * 把螢幕座標換算成觸點時要用 [touchpadWidth] / [touchpadHeight] 依 isPs5 取值。
     */
    const val TOUCHPAD_WIDTH: Int = NativeButton.TOUCHPAD_WIDTH
    const val TOUCHPAD_HEIGHT: Int = NativeButton.TOUCHPAD_HEIGHT
    const val TOUCHPAD_WIDTH_PS5: Int = 1919
    const val TOUCHPAD_HEIGHT_PS5: Int = 1079

    fun touchpadWidth(isPs5: Boolean): Int = if (isPs5) TOUCHPAD_WIDTH_PS5 else TOUCHPAD_WIDTH
    fun touchpadHeight(isPs5: Boolean): Int = if (isPs5) TOUCHPAD_HEIGHT_PS5 else TOUCHPAD_HEIGHT

    /** 兩代共用的座標上界（送往原生層前的保護性 clamp）。 */
    internal const val TOUCHPAD_MAX_X: Int = 1919
    internal const val TOUCHPAD_MAX_Y: Int = 1078

    /** 同時可上行的觸點數上限。 */
    const val TOUCHES_MAX: Int = NativeButton.TOUCHES_MAX
}

/** 觸控板上的一個觸點。座標空間依主機世代取 [ControllerButton.touchpadWidth] × [ControllerButton.touchpadHeight]。 */
data class Touch(val id: Int, val x: Int, val y: Int)

/** 陀螺儀、加速度與方向四元數。 */
data class Motion(
    val gyroX: Float,
    val gyroY: Float,
    val gyroZ: Float,
    val accelX: Float,
    val accelY: Float,
    val accelZ: Float,
    val orientX: Float,
    val orientY: Float,
    val orientZ: Float,
    val orientW: Float,
) {
    companion object {
        /** 沒有感測器時送的中性值。 */
        val Neutral: Motion = Motion(0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    }
}

/**
 * 不可變的完整手柄狀態。
 *
 * 搖桿範圍 -32768..32767（Y 軸向下為正），扳機 0..255。
 */
data class ControllerState(
    val buttons: Int = 0,
    val l2: Int = 0,
    val r2: Int = 0,
    val leftX: Int = 0,
    val leftY: Int = 0,
    val rightX: Int = 0,
    val rightY: Int = 0,
    val touches: List<Touch> = emptyList(),
    val motion: Motion? = null,
) {

    fun isPressed(button: Int): Boolean = buttons and button != 0

    /** 回傳把某個按鍵設為按下或放開後的新狀態。 */
    fun withButton(button: Int, pressed: Boolean): ControllerState {
        val next = if (pressed) buttons or button else buttons and button.inv()
        return if (next == buttons) this else copy(buttons = next)
    }

    /** 契約要的 touches 參數：[id0, x0, y0, id1, x1, y1]，沒有觸點的槽 id 為 -1。 */
    fun toNativeTouches(): IntArray {
        val out = IntArray(ControllerButton.TOUCHES_MAX * 3)
        for (slot in 0 until ControllerButton.TOUCHES_MAX) {
            val touch = touches.getOrNull(slot)
            val base = slot * 3
            if (touch == null) {
                out[base] = NO_TOUCH_ID
                out[base + 1] = 0
                out[base + 2] = 0
            } else {
                out[base] = touch.id
                out[base + 1] = touch.x.coerceIn(0, ControllerButton.TOUCHPAD_MAX_X)
                out[base + 2] = touch.y.coerceIn(0, ControllerButton.TOUCHPAD_MAX_Y)
            }
        }
        return out
    }

    /** 契約要的 motion 參數，長度 10。 */
    fun toNativeMotion(): FloatArray {
        val m = motion ?: Motion.Neutral
        return floatArrayOf(
            m.gyroX, m.gyroY, m.gyroZ,
            m.accelX, m.accelY, m.accelZ,
            m.orientX, m.orientY, m.orientZ, m.orientW,
        )
    }

    /** [toNativeTouches] 與 [toNativeMotion] 的組合，對應 sessionSetControllerState 的最後兩個參數。 */
    fun toNativeArgs(): Pair<IntArray, FloatArray> = toNativeTouches() to toNativeMotion()

    /** 夾到協定允許的範圍，並只保留前 [ControllerButton.TOUCHES_MAX] 個觸點。 */
    fun normalized(): ControllerState = copy(
        l2 = l2.coerceIn(0, 255),
        r2 = r2.coerceIn(0, 255),
        leftX = leftX.coerceIn(AXIS_MIN, AXIS_MAX),
        leftY = leftY.coerceIn(AXIS_MIN, AXIS_MAX),
        rightX = rightX.coerceIn(AXIS_MIN, AXIS_MAX),
        rightY = rightY.coerceIn(AXIS_MIN, AXIS_MAX),
        touches = if (touches.size > ControllerButton.TOUCHES_MAX) {
            touches.take(ControllerButton.TOUCHES_MAX)
        } else {
            touches
        },
    )

    companion object {
        const val AXIS_MIN: Int = -32768
        const val AXIS_MAX: Int = 32767
        const val NO_TOUCH_ID: Int = -1

        val Idle: ControllerState = ControllerState()
    }
}
