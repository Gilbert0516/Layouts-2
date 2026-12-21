package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.PsnConsoleDevice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 「誰綁誰」與「遠端遊玩開關要回寫什麼」的規則（10 §2 P1-9、P1-10）。
 *
 * 真正落地的兩個動作都是 SQL（`HostDao.updateRemotePlayEnabledByDevice` 與
 * `linkPsnDeviceExclusively`），JVM 單測碰不到 Room 與 JNI，所以規則抽在 [PsnBindPlan] 裡測。
 * 這兩條規則錯掉的症狀都很難在真機上重現：一條是「主機上關掉遠端遊玩之後 app 還說可以連」，
 * 另一條是「首頁出現兩個入口指到同一台主機」。
 */
class PsnBindPlanTest {

    // ---- P1-9：remote_play_enabled 回寫 ----

    @Test
    fun `every listed console is written back, not just the newly matched ones`() {
        val on = device("On", uid = 0x11, remotePlayEnabled = true)
        val off = device("Off", uid = 0x22, remotePlayEnabled = false)

        val plan = PsnBindPlan.remotePlayWriteback(listOf(on, off))

        assertEquals(2, plan.size)
        assertEquals(RemotePlayWriteback(uidOf(0x11), enabled = true), plan[0])
        // 關鍵的一條：使用者在主機上關掉遠端遊玩，這次 load 就要把 false 寫回去，
        // 07 §10 的「主機沒開遠端遊玩」才講得出來
        assertEquals(RemotePlayWriteback(uidOf(0x22), enabled = false), plan[1])
    }

    @Test
    fun `the same console listed twice is written back once`() {
        // PS4 與 PS5 兩趟查詢有可能帶回同一台主機
        val plan = PsnBindPlan.remotePlayWriteback(
            listOf(device("Console", uid = 0x11), device("Console", uid = 0x11)),
        )
        assertEquals(1, plan.size)
    }

    @Test
    fun `an empty list writes nothing`() {
        assertTrue(PsnBindPlan.remotePlayWriteback(emptyList()).isEmpty())
    }

    // ---- P1-10：綁定唯一 ----

    @Test
    fun `binding a console to another host clears the previous one`() {
        val host1 = host("host-1", "Old", uid = 0x11)
        val host2 = host("host-2", "New")

        val losing = PsnBindPlan.hostsLosingDevice(uidOf(0x11), keepHostId = "host-2", listOf(host1, host2))

        assertEquals(listOf("host-1"), losing)
    }

    @Test
    fun `rebinding to the same host clears nothing`() {
        val host1 = host("host-1", "Same", uid = 0x11)
        assertTrue(PsnBindPlan.hostsLosingDevice(uidOf(0x11), keepHostId = "host-1", listOf(host1)).isEmpty())
    }

    @Test
    fun `hosts holding a different console are left alone`() {
        val other = host("host-1", "Other console", uid = 0x99)
        assertTrue(PsnBindPlan.hostsLosingDevice(uidOf(0x11), keepHostId = "host-2", listOf(other)).isEmpty())
    }

    @Test
    fun `every stale holder is cleared, not just the first`() {
        // P1-10 之前就綁成這樣的使用者，升級後第一次重綁要一次清乾淨
        val a = host("host-1", "A", uid = 0x11)
        val b = host("host-2", "B", uid = 0x11)
        val keep = host("host-3", "C")

        val losing = PsnBindPlan.hostsLosingDevice(uidOf(0x11), keepHostId = "host-3", listOf(a, b, keep))

        assertEquals(listOf("host-1", "host-2"), losing)
    }

    // ---- 挑選清單 ----

    @Test
    fun `the host already holding this console is marked current`() {
        val target = device("Living room", uid = 0x11)
        val bound = host("host-1", "Living room", uid = 0x11)

        val candidate = PsnBindPlan.candidates(target, listOf(target), listOf(bound)).single()

        assertTrue(candidate.isCurrent)
        assertFalse(candidate.occupied)
        assertNull(candidate.occupiedByName)
    }

    @Test
    fun `a host taken by another console names that console`() {
        val target = device("Bedroom", uid = 0x11)
        val other = device("Living room", uid = 0x22)
        val taken = host("host-1", "The only paired one", uid = 0x22)

        val candidate = PsnBindPlan.candidates(target, listOf(target, other), listOf(taken)).single()

        assertFalse(candidate.isCurrent)
        assertTrue(candidate.occupied)
        // 選它等於把綁定從「Living room」搬過來，畫面上要講得出是哪一台
        assertEquals("Living room", candidate.occupiedByName)
    }

    @Test
    fun `an occupier missing from this listing has no name`() {
        // 換了帳號時佔用它的那台主機不在這次清單裡，講不出名字就不硬掰
        val target = device("Bedroom", uid = 0x11)
        val taken = host("host-1", "Paired", uid = 0x99)

        val candidate = PsnBindPlan.candidates(target, listOf(target), listOf(taken)).single()

        assertTrue(candidate.occupied)
        assertNull(candidate.occupiedByName)
    }

    @Test
    fun `a free host is neither current nor occupied`() {
        val target = device("Bedroom", uid = 0x11)
        val free = host("host-1", "Paired")

        val candidate = PsnBindPlan.candidates(target, listOf(target), listOf(free)).single()

        assertFalse(candidate.isCurrent)
        assertFalse(candidate.occupied)
        assertNull(candidate.occupiedByName)
    }

    @Test
    fun `candidates keep the host order and list every host`() {
        val target = device("Bedroom", uid = 0x11)
        val hosts = listOf(host("host-1", "A"), host("host-2", "B", uid = 0x11))

        val candidates = PsnBindPlan.candidates(target, listOf(target), hosts)

        assertEquals(listOf("host-1", "host-2"), candidates.map { it.host.hostId })
    }

    private fun uidOf(value: Int) = ByteArray(32) { value.toByte() }

    private fun device(
        name: String,
        uid: Int,
        remotePlayEnabled: Boolean = true,
        type: HolepunchConsoleType = HolepunchConsoleType.PS5,
    ) = PsnConsoleDevice(
        type = type,
        name = name,
        uid = uidOf(uid),
        remotePlayEnabled = remotePlayEnabled,
    )

    /** [uid] 是 0..255 的位元組值；給 null 代表這台本地主機還沒綁過 PSN 主機。 */
    private fun host(
        hostId: String,
        nickname: String,
        uid: Int? = null,
        isPs5: Boolean = true,
    ) = StoredHostSummary(
        hostId = hostId,
        nickname = nickname,
        target = if (isPs5) 1_000_100 else 1_000,
        isPs5 = isPs5,
        lastAddress = "192.168.1.20",
        systemVersion = "08000000",
        accountId = "acc",
        psnDeviceUid = uid?.let { uidOf(it) },
        remotePlayEnabled = null,
        pairedAt = 0L,
        lastConnectedAt = null,
        lastRunningAppName = null,
    )
}
