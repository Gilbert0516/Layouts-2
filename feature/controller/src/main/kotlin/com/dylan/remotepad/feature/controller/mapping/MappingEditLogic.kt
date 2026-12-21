package com.dylan.remotepad.feature.controller.mapping

import com.dylan.remotepad.core.input.gamepad.AndroidInput
import com.dylan.remotepad.core.input.gamepad.AxisTarget
import com.dylan.remotepad.core.input.gamepad.GamepadMapping
import com.dylan.remotepad.core.input.gamepad.PadAction

/** 映射編輯的純邏輯（01 §4.2 按鍵映射），可單測。 */
object MappingEditLogic {

    /** 可綁定的動作，依手柄面板順序排列（不含 NONE）。 */
    val bindableActions: List<PadAction> = listOf(
        PadAction.CROSS, PadAction.MOON, PadAction.BOX, PadAction.PYRAMID,
        PadAction.DPAD_UP, PadAction.DPAD_DOWN, PadAction.DPAD_LEFT, PadAction.DPAD_RIGHT,
        PadAction.L1, PadAction.R1, PadAction.L2, PadAction.R2, PadAction.L3, PadAction.R3,
        PadAction.OPTIONS, PadAction.SHARE, PadAction.PS, PadAction.TOUCHPAD, PadAction.MIC,
    )

    /** 把 keyCode 綁到 action：同一個 action 原本的鍵解除，同一顆鍵原本的動作被覆蓋。 */
    fun bind(mapping: GamepadMapping, action: PadAction, keyCode: Int): GamepadMapping {
        val keys = mapping.keys.filterValues { it != action }.toMutableMap()
        keys[keyCode] = action
        return mapping.copy(keys = keys)
    }

    fun unbind(mapping: GamepadMapping, action: PadAction): GamepadMapping =
        mapping.copy(keys = mapping.keys.filterValues { it != action })

    fun keysFor(mapping: GamepadMapping, action: PadAction): List<Int> =
        mapping.keys.filterValues { it == action }.keys.sorted()

    fun toggleInvert(mapping: GamepadMapping, target: AxisTarget): GamepadMapping =
        mapping.copy(
            axes = mapping.axes.mapValues { (_, binding) ->
                if (binding.target == target) binding.copy(invert = !binding.invert) else binding
            },
        )

    fun isInverted(mapping: GamepadMapping, target: AxisTarget): Boolean =
        mapping.axes.values.any { it.target == target && it.invert }

    /** Android keycode → 顯示名稱（按鍵名不翻譯）。 */
    fun keyName(keyCode: Int): String = when (keyCode) {
        AndroidInput.KEYCODE_BUTTON_A -> "A"
        AndroidInput.KEYCODE_BUTTON_B -> "B"
        AndroidInput.KEYCODE_BUTTON_C -> "C"
        AndroidInput.KEYCODE_BUTTON_X -> "X"
        AndroidInput.KEYCODE_BUTTON_Y -> "Y"
        AndroidInput.KEYCODE_BUTTON_Z -> "Z"
        AndroidInput.KEYCODE_BUTTON_L1 -> "L1"
        AndroidInput.KEYCODE_BUTTON_R1 -> "R1"
        AndroidInput.KEYCODE_BUTTON_L2 -> "L2"
        AndroidInput.KEYCODE_BUTTON_R2 -> "R2"
        AndroidInput.KEYCODE_BUTTON_THUMBL -> "L3"
        AndroidInput.KEYCODE_BUTTON_THUMBR -> "R3"
        AndroidInput.KEYCODE_BUTTON_START -> "START"
        AndroidInput.KEYCODE_BUTTON_SELECT -> "SELECT"
        AndroidInput.KEYCODE_BUTTON_MODE -> "MODE"
        AndroidInput.KEYCODE_DPAD_UP -> "D-UP"
        AndroidInput.KEYCODE_DPAD_DOWN -> "D-DOWN"
        AndroidInput.KEYCODE_DPAD_LEFT -> "D-LEFT"
        AndroidInput.KEYCODE_DPAD_RIGHT -> "D-RIGHT"
        AndroidInput.KEYCODE_BACK -> "BACK"
        else -> "KEY $keyCode"
    }

    /** 動作的顯示名稱（主機手柄鍵名，不翻譯）。 */
    fun actionName(action: PadAction): String = when (action) {
        PadAction.CROSS -> "Cross"
        PadAction.MOON -> "Circle"
        PadAction.BOX -> "Square"
        PadAction.PYRAMID -> "Triangle"
        PadAction.DPAD_UP -> "D-Pad Up"
        PadAction.DPAD_DOWN -> "D-Pad Down"
        PadAction.DPAD_LEFT -> "D-Pad Left"
        PadAction.DPAD_RIGHT -> "D-Pad Right"
        PadAction.L1 -> "L1"
        PadAction.R1 -> "R1"
        PadAction.L2 -> "L2"
        PadAction.R2 -> "R2"
        PadAction.L3 -> "L3"
        PadAction.R3 -> "R3"
        PadAction.OPTIONS -> "Options"
        PadAction.SHARE -> "Share"
        PadAction.PS -> "PS"
        PadAction.TOUCHPAD -> "Touchpad"
        PadAction.MIC -> "Mic"
        PadAction.NONE -> ""
    }
}
