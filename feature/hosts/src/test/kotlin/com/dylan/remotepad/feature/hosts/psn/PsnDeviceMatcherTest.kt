package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.PsnConsoleDevice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 暱稱自動對應（07 §3.5）。
 *
 * 這個對應是**猜的**，猜錯的後果是「遠端連線連到另一台主機」（使用者家裡真的有兩台時）
 * 或「明明配對過卻說沒對應」。兩種都不容易在真機上重現，所以規則用單測固定下來。
 */
class PsnDeviceMatcherTest {

    @Test
    fun `same nickname and generation matches`() {
        val device = device("Living room", HolepunchConsoleType.PS5, uid = 0x11)
        val host = host("host-1", "Living room", isPs5 = true)

        val matches = PsnDeviceMatcher.autoMatch(listOf(device), listOf(host))

        assertEquals(1, matches.size)
        assertEquals("host-1", matches.first().hostId)
        assertEquals(device, matches.first().device)
    }

    @Test
    fun `generation mismatch does not match`() {
        val device = device("Living room", HolepunchConsoleType.PS4, uid = 0x11)
        val host = host("host-1", "Living room", isPs5 = true)
        assertTrue(PsnDeviceMatcher.autoMatch(listOf(device), listOf(host)).isEmpty())
    }

    @Test
    fun `nickname comparison ignores case and surrounding spaces`() {
        val device = device("Living Room", HolepunchConsoleType.PS5, uid = 0x11)
        val host = host("host-1", "  living room ", isPs5 = true)
        assertEquals(1, PsnDeviceMatcher.autoMatch(listOf(device), listOf(host)).size)
    }

    @Test
    fun `partial nickname is not a match`() {
        // 「PlayStation 5」不該配到「PlayStation 5 Pro」：錯配的後果是連到別人家裡的主機
        val device = device("PlayStation 5", HolepunchConsoleType.PS5, uid = 0x11)
        val host = host("host-1", "PlayStation 5 Pro", isPs5 = true)
        assertTrue(PsnDeviceMatcher.autoMatch(listOf(device), listOf(host)).isEmpty())
    }

    @Test
    fun `an already bound host is left alone`() {
        val device = device("Living room", HolepunchConsoleType.PS5, uid = 0x11)
        val host = host("host-1", "Living room", isPs5 = true, uid = 0x99)
        // 使用者手動指定過的結果優先，不再自動覆蓋
        assertTrue(PsnDeviceMatcher.autoMatch(listOf(device), listOf(host)).isEmpty())
    }

    @Test
    fun `two consoles with the same nickname go to different hosts`() {
        val first = device("Console", HolepunchConsoleType.PS5, uid = 0x11)
        val second = device("Console", HolepunchConsoleType.PS5, uid = 0x22)
        val hostA = host("host-1", "Console", isPs5 = true)
        val hostB = host("host-2", "Console", isPs5 = true)

        val matches = PsnDeviceMatcher.autoMatch(listOf(first, second), listOf(hostA, hostB))

        assertEquals(2, matches.size)
        assertEquals(setOf("host-1", "host-2"), matches.map { it.hostId }.toSet())
        // 一台 PSN 主機只配一次
        assertEquals(2, matches.map { it.device.uid.toList() }.toSet().size)
    }

    @Test
    fun `the same console is not matched twice`() {
        val device = device("Console", HolepunchConsoleType.PS5, uid = 0x11)
        val hostA = host("host-1", "Console", isPs5 = true)
        val hostB = host("host-2", "Console", isPs5 = true)

        val matches = PsnDeviceMatcher.autoMatch(listOf(device, device), listOf(hostA, hostB))

        assertEquals(1, matches.size)
    }

    private fun device(name: String, type: HolepunchConsoleType, uid: Int) = PsnConsoleDevice(
        type = type,
        name = name,
        uid = ByteArray(32) { uid.toByte() },
        remotePlayEnabled = true,
    )

    /** [uid] 是 0..255 的位元組值；給 null 代表這台本地主機還沒綁過 PSN 主機。 */
    private fun host(
        hostId: String,
        nickname: String,
        isPs5: Boolean,
        uid: Int? = null,
    ) = StoredHostSummary(
        hostId = hostId,
        nickname = nickname,
        target = if (isPs5) 1_000_100 else 1_000,
        isPs5 = isPs5,
        lastAddress = "192.168.1.20",
        systemVersion = "08000000",
        accountId = "acc",
        psnDeviceUid = uid?.let { ByteArray(32) { _ -> it.toByte() } },
        remotePlayEnabled = null,
        pairedAt = 0L,
        lastConnectedAt = null,
        lastRunningAppName = null,
    )
}
