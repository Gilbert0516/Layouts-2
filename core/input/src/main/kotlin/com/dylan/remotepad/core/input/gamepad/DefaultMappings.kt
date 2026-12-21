package com.dylan.remotepad.core.input.gamepad

import com.dylan.remotepad.core.input.gamepad.AndroidInput as K

/**
 * 各廠牌的預設映射（01 §4.2）。以 vendorId 判斷手感差異，找不到就用 Android 標準佈局。
 * 沒有實體觸控板與 PS 鍵的手柄以組合鍵補：Select+Start = PS、Select+L3 = 觸控板點擊。
 */
object DefaultMappings {

    /** USB vendor id。 */
    const val VENDOR_SONY = 0x054c
    const val VENDOR_MICROSOFT = 0x045e
    const val VENDOR_NINTENDO = 0x057e
    const val VENDOR_8BITDO = 0x2dc8
    const val VENDOR_RAZER = 0x1532
    const val VENDOR_BACKBONE = 0x358a

    private val standardKeys: Map<Int, PadAction> = mapOf(
        K.KEYCODE_BUTTON_A to PadAction.CROSS,
        K.KEYCODE_BUTTON_B to PadAction.MOON,
        K.KEYCODE_BUTTON_X to PadAction.BOX,
        K.KEYCODE_BUTTON_Y to PadAction.PYRAMID,
        K.KEYCODE_BUTTON_L1 to PadAction.L1,
        K.KEYCODE_BUTTON_R1 to PadAction.R1,
        K.KEYCODE_BUTTON_L2 to PadAction.L2,
        K.KEYCODE_BUTTON_R2 to PadAction.R2,
        K.KEYCODE_BUTTON_THUMBL to PadAction.L3,
        K.KEYCODE_BUTTON_THUMBR to PadAction.R3,
        K.KEYCODE_BUTTON_START to PadAction.OPTIONS,
        K.KEYCODE_BUTTON_SELECT to PadAction.SHARE,
        K.KEYCODE_BUTTON_MODE to PadAction.PS,
        K.KEYCODE_DPAD_UP to PadAction.DPAD_UP,
        K.KEYCODE_DPAD_DOWN to PadAction.DPAD_DOWN,
        K.KEYCODE_DPAD_LEFT to PadAction.DPAD_LEFT,
        K.KEYCODE_DPAD_RIGHT to PadAction.DPAD_RIGHT,
    )

    private val standardAxes: Map<Int, AxisBinding> = mapOf(
        K.AXIS_X to AxisBinding(AxisTarget.LEFT_X),
        K.AXIS_Y to AxisBinding(AxisTarget.LEFT_Y),
        K.AXIS_Z to AxisBinding(AxisTarget.RIGHT_X),
        K.AXIS_RZ to AxisBinding(AxisTarget.RIGHT_Y),
        K.AXIS_LTRIGGER to AxisBinding(AxisTarget.L2, deadZone = 0f),
        K.AXIS_RTRIGGER to AxisBinding(AxisTarget.R2, deadZone = 0f),
        K.AXIS_BRAKE to AxisBinding(AxisTarget.L2, deadZone = 0f),
        K.AXIS_GAS to AxisBinding(AxisTarget.R2, deadZone = 0f),
        K.AXIS_HAT_X to AxisBinding(AxisTarget.DPAD_X, deadZone = 0f),
        K.AXIS_HAT_Y to AxisBinding(AxisTarget.DPAD_Y, deadZone = 0f),
    )

    private val standardCombos: List<KeyCombo> = listOf(
        KeyCombo(listOf(K.KEYCODE_BUTTON_SELECT, K.KEYCODE_BUTTON_START), PadAction.PS),
        KeyCombo(listOf(K.KEYCODE_BUTTON_SELECT, K.KEYCODE_BUTTON_THUMBL), PadAction.TOUCHPAD),
    )

    /** Android 標準佈局：Xbox、8BitDo（X-input 模式）、Backbone、Kishi 都是這套。 */
    val standard: GamepadMapping = GamepadMapping(
        name = "Standard",
        keys = standardKeys,
        axes = standardAxes,
        combos = standardCombos,
    )

    /**
     * Nintendo 佈局：實體 A 在右、B 在下，與主機手柄的 ○／✕ 位置相同，
     * 但 Android 把 Switch Pro 的 A 報成 BUTTON_A，所以要對調 A／B 與 X／Y 才符合位置。
     */
    val nintendo: GamepadMapping = standard.copy(
        name = "Nintendo",
        keys = standardKeys + mapOf(
            K.KEYCODE_BUTTON_A to PadAction.MOON,
            K.KEYCODE_BUTTON_B to PadAction.CROSS,
            K.KEYCODE_BUTTON_X to PadAction.PYRAMID,
            K.KEYCODE_BUTTON_Y to PadAction.BOX,
        ),
    )

    /** 原廠手柄：Android 12 以上有原生映射，觸控板點擊多半報成 BUTTON_MODE 以外的鍵，這裡補 KEYCODE_BACK 當 SHARE。 */
    val sony: GamepadMapping = standard.copy(
        name = "Official",
        keys = standardKeys + mapOf(K.KEYCODE_BACK to PadAction.SHARE),
        combos = listOf(KeyCombo(listOf(K.KEYCODE_BUTTON_SELECT, K.KEYCODE_BUTTON_THUMBL), PadAction.TOUCHPAD)),
    )

    fun forDevice(vendorId: Int, productId: Int): GamepadMapping = when (vendorId) {
        VENDOR_NINTENDO -> nintendo
        VENDOR_SONY -> sony
        else -> standard
    }.let { if (productId == 0 && vendorId == 0) it.copy(name = "Generic") else it }
}
