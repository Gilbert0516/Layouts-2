package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 打不通之後回頭查遠端遊玩開關的規則（二-12 回歸）。
 *
 * 2026-09-17 實機：主機關掉「啟用遠端遊玩」後走遠端連線，失敗頁說「目前網路不允許直連」。
 * 這裡守兩件事：只在網路類失敗後查；只有清單明確說關著才改判，不確定一律不動原本的歸因。
 */
class RemotePlaySwitchCheckTest {

    private val uid = ByteArray(32) { it.toByte() }
    private val otherUid = ByteArray(32) { (it + 1).toByte() }

    private fun device(uid: ByteArray, enabled: Boolean) = PsnConsoleDevice(
        type = HolepunchConsoleType.PS5,
        name = "PS5",
        uid = uid,
        remotePlayEnabled = enabled,
    )

    @Test
    fun `only failures that look like the network are worth checking`() {
        val worth = RemoteFailure.entries.filter(RemotePlaySwitchCheck::worthChecking).toSet()
        assertEquals(
            setOf(
                RemoteFailure.HOST_OFFLINE,
                RemoteFailure.NAT_SYMMETRIC,
                RemoteFailure.CGNAT,
                RemoteFailure.PUNCH_FAILED,
                RemoteFailure.SIGNALING_TIMEOUT,
                RemoteFailure.HOST_NETWORK_STRICT,
            ),
            worth,
        )
    }

    @Test
    fun `switched off only when the list says so for this console`() {
        val result = PsnDeviceListResult.Devices(listOf(device(otherUid, true), device(uid, false)))
        assertTrue(RemotePlaySwitchCheck.isSwitchedOff(result, uid))
    }

    @Test
    fun `enabled console keeps the network attribution`() {
        val result = PsnDeviceListResult.Devices(listOf(device(uid, true)))
        assertFalse(RemotePlaySwitchCheck.isSwitchedOff(result, uid))
    }

    @Test
    fun `switch state is three-valued for the connection doctor`() {
        assertEquals(true, RemotePlaySwitchCheck.switchState(PsnDeviceListResult.Devices(listOf(device(uid, true))), uid))
        assertEquals(false, RemotePlaySwitchCheck.switchState(PsnDeviceListResult.Devices(listOf(device(uid, false))), uid))
        assertEquals(null, RemotePlaySwitchCheck.switchState(PsnDeviceListResult.Devices(emptyList()), uid))
        assertEquals(null, RemotePlaySwitchCheck.switchState(PsnDeviceListResult.Unreachable, uid))
    }

    @Test
    fun `anything inconclusive keeps the network attribution`() {
        // 清單裡沒有這台、查詢失敗、逾時（null）：都不能拿來叫使用者翻主機設定
        assertFalse(
            RemotePlaySwitchCheck.isSwitchedOff(
                PsnDeviceListResult.Devices(listOf(device(otherUid, false))),
                uid,
            ),
        )
        assertFalse(RemotePlaySwitchCheck.isSwitchedOff(PsnDeviceListResult.Unauthorized, uid))
        assertFalse(RemotePlaySwitchCheck.isSwitchedOff(PsnDeviceListResult.Unreachable, uid))
        assertFalse(RemotePlaySwitchCheck.isSwitchedOff(null, uid))
    }
}
