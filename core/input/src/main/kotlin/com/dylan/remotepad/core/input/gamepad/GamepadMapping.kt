package com.dylan.remotepad.core.input.gamepad

import com.dylan.remotepad.core.session.ControllerButton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Android 手柄按鍵與軸的常數（鏡射 `KeyEvent` / `MotionEvent`，這裡不 import Android 類別，讓純 Kotlin 可測）。
 */
object AndroidInput {
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_BUTTON_A = 96
    const val KEYCODE_BUTTON_B = 97
    const val KEYCODE_BUTTON_C = 98
    const val KEYCODE_BUTTON_X = 99
    const val KEYCODE_BUTTON_Y = 100
    const val KEYCODE_BUTTON_Z = 101
    const val KEYCODE_BUTTON_L1 = 102
    const val KEYCODE_BUTTON_R1 = 103
    const val KEYCODE_BUTTON_L2 = 104
    const val KEYCODE_BUTTON_R2 = 105
    const val KEYCODE_BUTTON_THUMBL = 106
    const val KEYCODE_BUTTON_THUMBR = 107
    const val KEYCODE_BUTTON_START = 108
    const val KEYCODE_BUTTON_SELECT = 109
    const val KEYCODE_BUTTON_MODE = 110
    const val KEYCODE_BACK = 4

    const val AXIS_X = 0
    const val AXIS_Y = 1
    const val AXIS_Z = 11
    const val AXIS_RZ = 14
    const val AXIS_HAT_X = 15
    const val AXIS_HAT_Y = 16
    const val AXIS_LTRIGGER = 17
    const val AXIS_RTRIGGER = 18
    const val AXIS_GAS = 22
    const val AXIS_BRAKE = 23
    const val AXIS_RX = 12
    const val AXIS_RY = 13

    const val SOURCE_GAMEPAD = 0x00000401
    const val SOURCE_JOYSTICK = 0x01000010
    const val SOURCE_DPAD = 0x00000201

    fun isGamepadSource(source: Int): Boolean =
        (source and SOURCE_GAMEPAD) == SOURCE_GAMEPAD ||
            (source and SOURCE_JOYSTICK) == SOURCE_JOYSTICK ||
            (source and SOURCE_DPAD) == SOURCE_DPAD
}

/** 手柄動作：對應主機手柄的一顆鍵。 */
@Serializable
enum class PadAction {
    NONE,
    CROSS, MOON, BOX, PYRAMID,
    DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT,
    L1, R1,
    /** 數位扳機：按下即滿值。 */
    L2, R2,
    L3, R3,
    OPTIONS, SHARE, PS, TOUCHPAD, MIC,
    ;

    val buttonMask: Int
        get() = when (this) {
            CROSS -> ControllerButton.CROSS
            MOON -> ControllerButton.MOON
            BOX -> ControllerButton.BOX
            PYRAMID -> ControllerButton.PYRAMID
            DPAD_UP -> ControllerButton.DPAD_UP
            DPAD_DOWN -> ControllerButton.DPAD_DOWN
            DPAD_LEFT -> ControllerButton.DPAD_LEFT
            DPAD_RIGHT -> ControllerButton.DPAD_RIGHT
            L1 -> ControllerButton.L1
            R1 -> ControllerButton.R1
            L3 -> ControllerButton.L3
            R3 -> ControllerButton.R3
            OPTIONS -> ControllerButton.OPTIONS
            SHARE -> ControllerButton.SHARE
            PS -> ControllerButton.PS
            TOUCHPAD -> ControllerButton.TOUCHPAD
            else -> 0
        }
}

/** 軸的目標。 */
@Serializable
enum class AxisTarget { LEFT_X, LEFT_Y, RIGHT_X, RIGHT_Y, L2, R2, DPAD_X, DPAD_Y }

@Serializable
data class AxisBinding(
    val target: AxisTarget,
    val invert: Boolean = false,
    /** 搖桿死區（0..0.5）；扳機與十字帽不用。 */
    val deadZone: Float = 0.1f,
)

/** 兩鍵組合補缺鍵（01 §4.2：預設 Select+Start = PS）。 */
@Serializable
data class KeyCombo(val keys: List<Int>, val action: PadAction)

/**
 * 一支實體手柄的映射表（02 §6，按 `vendorId:productId` 儲存）。
 * key 為 Android keycode，axis 為 MotionEvent 軸編號。
 */
@Serializable
data class GamepadMapping(
    val name: String,
    val keys: Map<Int, PadAction>,
    val axes: Map<Int, AxisBinding>,
    val combos: List<KeyCombo> = emptyList(),
    val version: Int = CURRENT_VERSION,
) {
    companion object {
        const val CURRENT_VERSION: Int = 1
    }
}

/** 映射表的 JSON（存進 core-data 的 `mappingJson`）。 */
object GamepadMappingJson {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(mapping: GamepadMapping): String = json.encodeToString(GamepadMapping.serializer(), mapping)

    fun decode(text: String): Result<GamepadMapping> = runCatching {
        val mapping = json.decodeFromString(GamepadMapping.serializer(), text)
        require(mapping.version == GamepadMapping.CURRENT_VERSION) { "unsupported mapping version" }
        mapping
    }
}
