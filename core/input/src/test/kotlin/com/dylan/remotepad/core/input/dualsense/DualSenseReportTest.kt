package com.dylan.remotepad.core.input.dualsense

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * DualSense 的 USB 輸出封包（02 §6）。
 *
 * 位元組佈局是照 chiaki-ng 桌面版（它取自 SDL2）逐欄抄的。這種東西錯一個 byte 的症狀是
 * **什麼都沒發生**——沒有例外、沒有 log，只有「自適應扳機怎麼沒反應」。而且我們沒有真機，
 * 所以欄位偏移只能靠這條測試釘住，並且在註解裡寫清楚每一格對應哪個欄位。
 *
 * 索引慣例：`payload(n)` = 內容第 n 格 = 實際位元組 `n + 1`（第 0 個 byte 是 report id）。
 */
class DualSenseReportTest {

    private fun payload(index: Int): Int = index + 1

    @Test
    fun `report is 48 bytes with the usb report id first`() {
        val bytes = DualSenseReport().toByteArray()
        assertEquals(48, bytes.size)
        assertEquals(DualSenseReport.REPORT_SIZE, bytes.size)
        assertEquals(0x02.toByte(), bytes[0])
        // 沒設任何東西時其餘全為 0：不該有任何 enable bit 被預先打開
        assertTrue(bytes.drop(1).all { it == 0.toByte() })
    }

    @Test
    fun `modern firmware rumble uses enable bits 3`() {
        val bytes = DualSenseReport().apply { rumble(left = 200, right = 100) }.toByteArray()
        // payload 38 = ucEnableBits3
        assertEquals(0x04, bytes[payload(38)].toInt() and 0xFF)
        // payload 3 = ucRumbleLeft、payload 2 = ucRumbleRight（SDL 的順序是右在前）
        assertEquals(200.toByte(), bytes[payload(3)])
        assertEquals(100.toByte(), bytes[payload(2)])
        // 舊版欄位不該被打開
        assertEquals(0, bytes[payload(0)].toInt() and 0x01)
    }

    @Test
    fun `legacy firmware rumble halves the values and uses enable bits 1`() {
        val bytes = DualSenseReport().apply { rumble(left = 200, right = 100, legacyFirmware = true) }
            .toByteArray()
        assertEquals(0x01, bytes[payload(0)].toInt() and 0xFF)
        assertEquals(100.toByte(), bytes[payload(3)])
        assertEquals(50.toByte(), bytes[payload(2)])
    }

    @Test
    fun `rumble values are clamped`() {
        val bytes = DualSenseReport().apply { rumble(left = 999, right = -5) }.toByteArray()
        assertEquals(255.toByte(), bytes[payload(3)])
        assertEquals(0.toByte(), bytes[payload(2)])
    }

    @Test
    fun `trigger effects fill both blocks and the intensity slot`() {
        val leftData = ByteArray(10) { (it + 1).toByte() }
        val rightData = ByteArray(10) { (it + 11).toByte() }
        val bytes = DualSenseReport().apply {
            triggerEffects(typeLeft = 0x21, left = leftData, typeRight = 0x05, right = rightData, intensity = 7)
        }.toByteArray()

        // payload 0 = ucEnableBits1：左扳機 0x04 + 右扳機 0x08
        assertEquals(0x0C, bytes[payload(0)].toInt() and 0xFF)
        // payload 21 = rgucLeftTriggerEffect[0]（類型），後面 10 bytes 是參數
        assertEquals(0x21.toByte(), bytes[payload(21)])
        assertEquals(1.toByte(), bytes[payload(22)])
        assertEquals(10.toByte(), bytes[payload(31)])
        // payload 10 = rgucRightTriggerEffect[0]
        assertEquals(0x05.toByte(), bytes[payload(10)])
        assertEquals(11.toByte(), bytes[payload(11)])
        assertEquals(20.toByte(), bytes[payload(20)])
        // payload 36 = rgucUnknown1[4]，桌面版拿這一格當強度
        assertEquals(7.toByte(), bytes[payload(36)])
        // payload 1 = ucEnableBits2：強度欄位有效
        assertEquals(0x40, bytes[payload(1)].toInt() and 0xFF)
    }

    @Test
    fun `short trigger payloads do not overflow into the next block`() {
        // 主機理論上一定給 10 bytes，但短封包不能寫過界把另一邊的扳機蓋掉
        val bytes = DualSenseReport().apply {
            triggerEffects(typeLeft = 1, left = ByteArray(3) { 9 }, typeRight = 2, right = ByteArray(10), intensity = 0)
        }.toByteArray()
        // 左邊只寫了 3 bytes（payload 22..24），之後要保持 0，不能蓋到右邊那一段
        assertEquals(9.toByte(), bytes[payload(24)])
        assertEquals(0.toByte(), bytes[payload(25)])
        assertEquals(0.toByte(), bytes[payload(31)])
    }

    @Test
    fun `led sets colour and brightness`() {
        val bytes = DualSenseReport().apply { led(red = 10, green = 20, blue = 30) }.toByteArray()
        // payload 1 = ucEnableBits2 的燈條 bit
        assertEquals(0x04, bytes[payload(1)].toInt() and 0xFF)
        // payload 42 = ucLedBrightness、44/45/46 = R/G/B
        assertEquals(0.toByte(), bytes[payload(42)])
        assertEquals(10.toByte(), bytes[payload(44)])
        assertEquals(20.toByte(), bytes[payload(45)])
        assertEquals(30.toByte(), bytes[payload(46)])
    }

    @Test
    fun `microphone mute drives the mic light`() {
        val muted = DualSenseReport().apply { microphoneMuted(muted = true, lightOn = true) }.toByteArray()
        assertEquals(0x03, muted[payload(1)].toInt() and 0xFF)
        // payload 8 = ucMicLightMode、9 = ucAudioMuteBits
        assertEquals(0x01.toByte(), muted[payload(8)])
        assertEquals(0x08.toByte(), muted[payload(9)])

        val live = DualSenseReport().apply { microphoneMuted(muted = false, lightOn = false) }.toByteArray()
        assertEquals(0x00.toByte(), live[payload(8)])
        assertEquals(0x00.toByte(), live[payload(9)])
    }

    @Test
    fun `effects accumulate in one report`() {
        // 主機可能在同一幀內先後送震動、扳機與燈號；三件事要能疊在同一份封包裡，
        // 而不是後面蓋掉前面
        val bytes = DualSenseReport().apply {
            rumble(128, 128)
            triggerEffects(1, ByteArray(10) { 1 }, 2, ByteArray(10) { 2 }, 3)
            led(1, 2, 3)
        }.toByteArray()
        assertEquals(0x0C, bytes[payload(0)].toInt() and 0xFF)
        assertEquals(0x44, bytes[payload(1)].toInt() and 0xFF)
        assertEquals(0x04, bytes[payload(38)].toInt() and 0xFF)
        assertEquals(128.toByte(), bytes[payload(3)])
    }
}
