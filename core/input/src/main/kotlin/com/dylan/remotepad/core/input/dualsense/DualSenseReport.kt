package com.dylan.remotepad.core.input.dualsense

/**
 * DualSense 的 USB 輸出封包（01 §4.3、02 §6）。
 *
 * 佈局照 chiaki-ng 桌面版用的那一份（`gui/src/controllermanager.cpp` 的 `DS5EffectsState_t`，
 * 它自己又取自 SDL2 的 `testgamecontroller.c`，zlib 授權）。SDL 那一份是經過實機驗證的，
 * 所以我們照抄欄位偏移而不是自己猜：這種東西錯一個 byte 的症狀是「什麼都沒發生」，
 * 沒有真機根本查不出來。
 *
 * 封包是 **1 byte report id（`0x02`）+ 47 bytes 內容 = 48 bytes**，與 USB 上的 HID 輸出報告
 * 長度一致。第一個 byte 一定要是 report id：USB HID 的輸出報告就是這樣帶的。
 */
class DualSenseReport {

    private val bytes = ByteArray(REPORT_SIZE).also { it[0] = REPORT_ID }

    /** 把某一格的第 [bit] 個位元打開（enable bit 都是這樣累加的）。 */
    private fun enable(index: Int, bit: Int) {
        bytes[index] = (bytes[index].toInt() or bit).toByte()
    }

    /**
     * 震動（02 §6）。
     *
     * 兩代韌體走不同的欄位：0x0224 之前用舊的 enable bit 而且強度要右移一位，之後用新的
     * `ucEnableBits3` 並吃完整 0..255。猜錯的症狀是「震動變得很弱」或「完全不震」。
     */
    fun rumble(left: Int, right: Int, legacyFirmware: Boolean = false) {
        if (legacyFirmware) {
            enable(IDX_ENABLE_BITS_1, ENABLE_RUMBLE_LEGACY)
            bytes[IDX_RUMBLE_LEFT] = (left.coerceIn(0, 255) shr 1).toByte()
            bytes[IDX_RUMBLE_RIGHT] = (right.coerceIn(0, 255) shr 1).toByte()
        } else {
            enable(IDX_ENABLE_BITS_3, ENABLE_RUMBLE)
            bytes[IDX_RUMBLE_LEFT] = left.coerceIn(0, 255).toByte()
            bytes[IDX_RUMBLE_RIGHT] = right.coerceIn(0, 255).toByte()
        }
    }

    /**
     * 自適應扳機（02 §6）。
     *
     * 主機送來的 [left] / [right] 各 10 bytes 是效果參數，第 0 格放效果類型。強度
     * （[intensity]）借 `rgucUnknown1[4]` 這一格——桌面版就是這樣送的。
     */
    fun triggerEffects(
        typeLeft: Int,
        left: ByteArray,
        typeRight: Int,
        right: ByteArray,
        intensity: Int,
    ) {
        enable(IDX_ENABLE_BITS_1, ENABLE_TRIGGER_LEFT or ENABLE_TRIGGER_RIGHT)
        bytes[IDX_INTENSITY] = intensity.coerceIn(0, 255).toByte()
        enable(IDX_ENABLE_BITS_2, ENABLE_INTENSITY)

        bytes[IDX_LEFT_TRIGGER] = typeLeft.toByte()
        left.copyInto(bytes, IDX_LEFT_TRIGGER + 1, 0, minOf(left.size, TRIGGER_DATA_SIZE))
        bytes[IDX_RIGHT_TRIGGER] = typeRight.toByte()
        right.copyInto(bytes, IDX_RIGHT_TRIGGER + 1, 0, minOf(right.size, TRIGGER_DATA_SIZE))
    }

    /**
     * 燈條（02 §6）。
     *
     * enable bit 與亮度欄位取自 SDL 的 PS5 驅動；**這一段沒有在真機上驗證過**，
     * 若燈條不動，先確認 `ucLedBrightness` 的語意（SDL 用 0 代表最亮）。
     */
    fun led(red: Int, green: Int, blue: Int, brightness: Int = LED_BRIGHTNESS_HIGH) {
        enable(IDX_ENABLE_BITS_2, ENABLE_LIGHTBAR)
        bytes[IDX_LED_BRIGHTNESS] = brightness.toByte()
        bytes[IDX_LED_RED] = red.coerceIn(0, 255).toByte()
        bytes[IDX_LED_GREEN] = green.coerceIn(0, 255).toByte()
        bytes[IDX_LED_BLUE] = blue.coerceIn(0, 255).toByte()
    }

    /** 麥克風靜音燈（02 §6：主機上的麥克風狀態）。 */
    fun microphoneMuted(muted: Boolean, lightOn: Boolean) {
        enable(IDX_ENABLE_BITS_2, ENABLE_MIC_LIGHT or ENABLE_MIC)
        bytes[IDX_MIC_LIGHT_MODE] = if (lightOn) 0x01 else 0x00
        bytes[IDX_AUDIO_MUTE_BITS] = if (muted) 0x08 else 0x00
    }

    /** 送給裝置的位元組；呼叫端不該改它。 */
    fun toByteArray(): ByteArray = bytes

    companion object {
        /** USB 輸出報告的 report id。 */
        const val REPORT_ID: Byte = 0x02

        /** 內容長度（不含 report id）。 */
        const val PAYLOAD_SIZE: Int = 47

        /** 實際送出的長度。 */
        const val REPORT_SIZE: Int = PAYLOAD_SIZE + 1

        /** 扳機效果參數的長度。 */
        private const val TRIGGER_DATA_SIZE = 10

        // 相對「內容」的偏移；實際位元組位置要 +1（前面是 report id）

        /** `ucEnableBits1`：舊版震動、左右扳機。 */
        private const val IDX_ENABLE_BITS_1 = 1
        private const val IDX_ENABLE_BITS_2 = 2
        private const val IDX_RUMBLE_RIGHT = 3
        private const val IDX_RUMBLE_LEFT = 4
        private const val IDX_MIC_LIGHT_MODE = 9
        private const val IDX_AUDIO_MUTE_BITS = 10

        /** 右扳機效果 11 bytes（類型 + 10 bytes 參數）。 */
        private const val IDX_RIGHT_TRIGGER = 11

        /** 左扳機效果 11 bytes。 */
        private const val IDX_LEFT_TRIGGER = 22

        /** 強度借用 `rgucUnknown1[4]`。 */
        private const val IDX_INTENSITY = 33 + 4
        private const val IDX_ENABLE_BITS_3 = 39
        private const val IDX_LED_BRIGHTNESS = 43
        private const val IDX_LED_RED = 45
        private const val IDX_LED_GREEN = 46
        private const val IDX_LED_BLUE = 47

        /** `ucEnableBits1`：舊版韌體的震動。 */
        private const val ENABLE_RUMBLE_LEGACY = 0x01

        /** `ucEnableBits1`：左扳機。 */
        private const val ENABLE_TRIGGER_LEFT = 0x04

        /** `ucEnableBits1`：右扳機。 */
        private const val ENABLE_TRIGGER_RIGHT = 0x08

        /** `ucEnableBits2`：麥克風燈。 */
        private const val ENABLE_MIC_LIGHT = 0x01

        /** `ucEnableBits2`：麥克風靜音。 */
        private const val ENABLE_MIC = 0x02

        /** `ucEnableBits2`：燈條。 */
        private const val ENABLE_LIGHTBAR = 0x04

        /** `ucEnableBits2`：強度欄位有效。 */
        private const val ENABLE_INTENSITY = 0x40

        /** `ucEnableBits3`：新版韌體的震動。 */
        private const val ENABLE_RUMBLE = 0x04

        /** 燈條亮度：SDL 的 PS5 驅動用 0 代表最亮。 */
        const val LED_BRIGHTNESS_HIGH: Int = 0
    }
}
