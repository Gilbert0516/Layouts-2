package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.PsnConsoleDevice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 合併主機清單（16 §5.2）。
 *
 * 每一條規則一個案例。合併錯掉的兩種後果都很貴：該合的沒合，使用者看到兩台一模一樣的主機、
 * 不知道要點哪一個；不該合的合了，免 PIN 註冊會送到別人家裡的主機。
 */
class HostCandidatesTest {

    // ---- 規則 1：探索結果與已存主機以 host-id／MAC 對上 ----

    @Test
    fun `discovery and a stored host merge on the host id`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room")),
            psnDevices = emptyList(),
            stored = listOf(stored("host-1", "Den")),
        )

        assertEquals(1, merged.size)
        val row = merged.single()
        assertEquals("host-1", row.key)
        // 已存的暱稱優先：使用者在 app 裡改過名字的話，清單上要是他自己取的那個
        assertEquals("Den", row.name)
        assertTrue(row.paired)
        assertEquals(HostPresence.LAN, row.presence)
    }

    @Test
    fun `host id comparison ignores case because it can be a mac in hex`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("AABBCCDDEEFF", "Living room")),
            psnDevices = emptyList(),
            stored = listOf(stored("aabbccddeeff", "Living room")),
        )
        assertTrue(merged.single().paired)
    }

    @Test
    fun `a different host id stays a separate row`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room")),
            psnDevices = emptyList(),
            stored = listOf(stored("host-2", "Bedroom")),
        )
        assertEquals(1, merged.size)
        assertNull(merged.single().stored)
    }

    // ---- 規則 2：世代相同 ＋ 暱稱 trim ignoreCase 相等 ----

    @Test
    fun `psn console merges with a discovered one of the same name and generation`() {
        val device = device("  living ROOM ", HolepunchConsoleType.PS5)
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room", isPs5 = true)),
            psnDevices = listOf(device),
            stored = emptyList(),
        )

        assertEquals(1, merged.size)
        assertEquals(HostPresence.BOTH, merged.single().presence)
        assertSame(device, merged.single().psn)
        assertTrue(merged.single().canRegisterViaPsn)
    }

    @Test
    fun `generation mismatch keeps them apart`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room", isPs5 = true)),
            psnDevices = listOf(device("Living room", HolepunchConsoleType.PS4)),
            stored = emptyList(),
        )
        assertEquals(2, merged.size)
        assertEquals(listOf(HostPresence.LAN, HostPresence.PSN_ONLY), merged.map { it.presence })
    }

    @Test
    fun `a uid already bound locally beats the nickname guess`() {
        val uid = uid(0x42)
        val device = PsnConsoleDevice(HolepunchConsoleType.PS5, "Renamed on PSN", uid, true)
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room", isPs5 = true)),
            psnDevices = listOf(device),
            stored = listOf(stored("host-1", "Living room", psnUid = uid)),
        )
        // 名字對不上，但 uid 是使用者（或上一輪自動配對）指定過的，那份指定優先
        assertEquals(1, merged.size)
        assertEquals(HostPresence.BOTH, merged.single().presence)
    }

    // ---- 規則 3：同名同世代不自動對 ----

    @Test
    fun `two consoles with the same name are not linked automatically`() {
        val merged = HostCandidates.merge(
            discovered = listOf(
                discovered("host-1", "PS5", isPs5 = true, address = "192.168.1.10"),
                discovered("host-2", "PS5", isPs5 = true, address = "192.168.1.11"),
            ),
            psnDevices = listOf(device("PS5", HolepunchConsoleType.PS5)),
            stored = emptyList(),
        )

        assertEquals(3, merged.size)
        assertTrue(merged.all { it.ambiguousName })
        assertTrue(merged.none { it.presence == HostPresence.BOTH })
    }

    @Test
    fun `two psn consoles with one local console of the same name are not linked either`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "PS5", isPs5 = true)),
            psnDevices = listOf(
                device("PS5", HolepunchConsoleType.PS5, uid = 0x01),
                device("PS5", HolepunchConsoleType.PS5, uid = 0x02),
            ),
            stored = emptyList(),
        )
        assertEquals(3, merged.size)
        assertTrue(merged.all { it.ambiguousName })
    }

    @Test
    fun `same name twins link to the local console when only one has remote play on`() {
        // 實機回饋：帳號下兩台 PS5-101，一台 Remote Play 關閉，區網只看得到一台
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "PS5", isPs5 = true)),
            psnDevices = listOf(
                device("PS5", HolepunchConsoleType.PS5, uid = 0x01),
                device("PS5", HolepunchConsoleType.PS5, uid = 0x02, remotePlayEnabled = false),
            ),
            stored = emptyList(),
        )
        assertEquals(2, merged.size)
        val linked = merged.single { it.presence == HostPresence.BOTH }
        assertEquals(0x01.toByte(), linked.psn!!.uid[0])
        assertTrue(merged.none { it.ambiguousName })
    }

    @Test
    fun `a psn console with no local twin is just its own row, not an ambiguity`() {
        val merged = HostCandidates.merge(
            discovered = emptyList(),
            psnDevices = listOf(device("Bedroom", HolepunchConsoleType.PS5)),
            stored = emptyList(),
        )
        assertEquals(1, merged.size)
        assertFalse(merged.single().ambiguousName)
        assertEquals(HostPresence.PSN_ONLY, merged.single().presence)
    }

    @Test
    fun `blank names never match each other`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "", isPs5 = true, address = "192.168.1.10")),
            psnDevices = listOf(device("", HolepunchConsoleType.PS5)),
            stored = emptyList(),
        )
        assertEquals(2, merged.size)
    }

    // ---- key、排序、能不能用 ----

    @Test
    fun `key falls back from host id to psn uid`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room")),
            psnDevices = listOf(device("Bedroom", HolepunchConsoleType.PS5, uid = 0x07)),
            stored = emptyList(),
        )
        assertEquals("host-1", merged.first { it.discovered != null }.key)
        assertTrue(merged.first { it.discovered == null }.key.startsWith("07"))
    }

    @Test
    fun `order is both then lan then psn only, with paired ones last`() {
        val merged = HostCandidates.merge(
            discovered = listOf(
                discovered("host-lan", "Bedroom", isPs5 = true, address = "192.168.1.11"),
                discovered("host-both", "Living room", isPs5 = true, address = "192.168.1.10"),
                discovered("host-old", "Attic", isPs5 = true, address = "192.168.1.12"),
            ),
            psnDevices = listOf(
                device("Living room", HolepunchConsoleType.PS5, uid = 0x01),
                device("Study", HolepunchConsoleType.PS5, uid = 0x02),
            ),
            stored = listOf(stored("host-old", "Attic")),
        )

        assertEquals(
            listOf("host-both", "host-lan", "host-old", "0200000000000000000000000000000000000000000000000000000000000000"),
            merged.map { it.key },
        )
    }

    @Test
    fun `remote play turned off blocks the psn path but keeps the row`() {
        val merged = HostCandidates.merge(
            discovered = listOf(discovered("host-1", "Living room", isPs5 = true)),
            psnDevices = listOf(device("Living room", HolepunchConsoleType.PS5, remotePlayEnabled = false)),
            stored = emptyList(),
        )
        assertEquals(HostPresence.BOTH, merged.single().presence)
        assertFalse(merged.single().canRegisterViaPsn)
        // 位址還在，PIN 那條路走得通
        assertEquals("192.168.1.24", merged.single().address)
    }

    private fun discovered(
        hostId: String,
        name: String,
        isPs5: Boolean = true,
        address: String = "192.168.1.24",
    ) = DiscoveredHost(
        state = HostState.READY,
        address = address,
        name = name,
        hostId = hostId,
        hostType = null,
        systemVersion = if (isPs5) "10000000" else "7000000",
        isPs5 = isPs5,
        runningAppTitleId = null,
        runningAppName = null,
        requestPort = 9295,
    )

    private fun device(
        name: String,
        type: HolepunchConsoleType,
        uid: Int = 0x11,
        remotePlayEnabled: Boolean = true,
    ) = PsnConsoleDevice(type, name, uid(uid), remotePlayEnabled)

    private fun uid(first: Int) = ByteArray(32).also { it[0] = first.toByte() }

    private fun stored(
        hostId: String,
        nickname: String,
        isPs5: Boolean = true,
        psnUid: ByteArray? = null,
    ) = StoredHostSummary(
        hostId = hostId,
        nickname = nickname,
        target = 0,
        isPs5 = isPs5,
        lastAddress = "192.168.1.24",
        systemVersion = "",
        accountId = null,
        psnDeviceUid = psnUid,
        remotePlayEnabled = null,
        pairedAt = 0L,
        lastConnectedAt = null,
        lastRunningAppName = null,
    )
}
