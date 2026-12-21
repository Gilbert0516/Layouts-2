package com.dylan.remotepad.core.input.gamepad

import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 把 Android 手柄事件依 [GamepadMapping] 轉成 [ControllerState]（02 §6）。純 Kotlin，可單測。
 *
 * 組合鍵規則：組合裡的鍵全部按下時觸發組合動作，並暫時抑制這些鍵各自的動作；
 * 放開任一鍵後恢復。這樣 Select+Start 當 PS 時不會同時送出 Share 與 Options。
 */
class GamepadTranslator(mapping: GamepadMapping) {

    var mapping: GamepadMapping = mapping
        set(value) {
            field = value
            recompute()
        }

    private val pressedKeys = LinkedHashSet<Int>()
    private val axisValues = HashMap<Int, Float>()

    private val _state = MutableStateFlow(ControllerState.Idle)
    val state: StateFlow<ControllerState> = _state.asStateFlow()

    /** @return 這個 keycode 是否有映射（有就該吃掉事件）。 */
    fun onKey(keyCode: Int, down: Boolean): Boolean {
        val known = mapping.keys.containsKey(keyCode) || mapping.combos.any { keyCode in it.keys }
        if (!known) return false
        if (down) pressedKeys += keyCode else pressedKeys -= keyCode
        recompute()
        return true
    }

    /** 一次帶入整批軸值（呼叫端從 MotionEvent 取 mapping.axes 的每個軸）。 */
    fun onAxes(values: Map<Int, Float>) {
        var changed = false
        for ((axis, value) in values) {
            if (!mapping.axes.containsKey(axis)) continue
            if (axisValues[axis] != value) {
                axisValues[axis] = value
                changed = true
            }
        }
        if (changed) recompute()
    }

    fun reset() {
        pressedKeys.clear()
        axisValues.clear()
        recompute()
    }

    private fun recompute() {
        var buttons = 0
        var l2 = 0
        var r2 = 0
        var leftX = 0f
        var leftY = 0f
        var rightX = 0f
        var rightY = 0f

        val active = mapping.combos.filter { combo -> combo.keys.isNotEmpty() && combo.keys.all { it in pressedKeys } }
        val suppressed = active.flatMap { it.keys }.toSet()
        for (combo in active) {
            buttons = buttons or combo.action.buttonMask
            if (combo.action == PadAction.L2) l2 = TRIGGER_MAX
            if (combo.action == PadAction.R2) r2 = TRIGGER_MAX
        }
        for (key in pressedKeys) {
            if (key in suppressed) continue
            val action = mapping.keys[key] ?: continue
            buttons = buttons or action.buttonMask
            if (action == PadAction.L2) l2 = TRIGGER_MAX
            if (action == PadAction.R2) r2 = TRIGGER_MAX
        }

        for ((axis, binding) in mapping.axes) {
            val raw = axisValues[axis] ?: continue
            val value = (if (binding.invert) -raw else raw).coerceIn(-1f, 1f)
            when (binding.target) {
                AxisTarget.LEFT_X -> leftX = deadZone(value, binding.deadZone)
                AxisTarget.LEFT_Y -> leftY = deadZone(value, binding.deadZone)
                AxisTarget.RIGHT_X -> rightX = deadZone(value, binding.deadZone)
                AxisTarget.RIGHT_Y -> rightY = deadZone(value, binding.deadZone)
                AxisTarget.L2 -> l2 = maxOf(l2, trigger(value))
                AxisTarget.R2 -> r2 = maxOf(r2, trigger(value))
                AxisTarget.DPAD_X -> {
                    if (value <= -HAT_THRESHOLD) buttons = buttons or ControllerButton.DPAD_LEFT
                    if (value >= HAT_THRESHOLD) buttons = buttons or ControllerButton.DPAD_RIGHT
                }
                AxisTarget.DPAD_Y -> {
                    if (value <= -HAT_THRESHOLD) buttons = buttons or ControllerButton.DPAD_UP
                    if (value >= HAT_THRESHOLD) buttons = buttons or ControllerButton.DPAD_DOWN
                }
            }
        }

        _state.value = ControllerState(
            buttons = buttons,
            l2 = l2,
            r2 = r2,
            leftX = toAxis(leftX),
            leftY = toAxis(leftY),
            rightX = toAxis(rightX),
            rightY = toAxis(rightY),
        )
    }

    private companion object {
        const val TRIGGER_MAX = 255
        const val HAT_THRESHOLD = 0.5f

        fun deadZone(value: Float, deadZone: Float): Float {
            val magnitude = abs(value)
            if (magnitude <= deadZone) return 0f
            val scaled = (magnitude - deadZone) / (1f - deadZone)
            return if (value < 0f) -scaled else scaled
        }

        /** 扳機軸 0..1（部分手柄給 -1..1，先歸一）。 */
        fun trigger(value: Float): Int {
            val normalized = if (value < 0f) (value + 1f) / 2f else value
            return (normalized.coerceIn(0f, 1f) * TRIGGER_MAX).roundToInt()
        }

        fun toAxis(value: Float): Int =
            (value * ControllerState.AXIS_MAX).roundToInt().coerceIn(ControllerState.AXIS_MIN, ControllerState.AXIS_MAX)
    }
}
