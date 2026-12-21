package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.PsnConsoleDevice

/** 一條「本地主機 ↔ PSN 主機」的對應。 */
data class PsnMatch(
    val hostId: String,
    val device: PsnConsoleDevice,
)

/**
 * 本地主機與 PSN 主機的自動對應（07 §3.5）。
 *
 * **這是猜的，所以結果一定要落地。** PSN 那邊只給主機暱稱，本地的主鍵是區網探索回來的
 * host id，兩邊沒有共同識別碼。桌面版（`qmlbackend.cpp:779`）直接用暱稱字串比對而且不存，
 * 使用者在主機上改個名字、或兩台主機同名，對應就斷了。
 *
 * 我們的規則：
 * - 已在本地綁過 PSN 識別碼的主機不再參與（尊重使用者手動指定過的結果）
 * - 一台 PSN 主機只能配給一台本地主機，先到先得，避免兩台同名主機搶同一個 uid
 * - 世代要相符（PS5 不會配到 PS4 的紀錄）
 * - 暱稱比對忽略大小寫，但**不比對前後空白以外的差異**：主機名稱是使用者自己取的，
 *   過度寬鬆的比對（例如前綴、包含）會在「PlayStation 5」與「PlayStation 5 Pro」
 *   之間產生錯配，而錯配的後果是連到別人家裡的主機
 */
object PsnDeviceMatcher {

    fun autoMatch(
        devices: List<PsnConsoleDevice>,
        hosts: List<StoredHostSummary>,
    ): List<PsnMatch> {
        val matchedHostIds = mutableSetOf<String>()
        val usedDeviceKeys = mutableSetOf<String>()
        val matches = mutableListOf<PsnMatch>()

        for (device in devices) {
            val deviceKey = device.uid.toHexKey()
            if (!usedDeviceKeys.add(deviceKey)) continue

            val host = hosts.firstOrNull { candidate ->
                candidate.hostId !in matchedHostIds &&
                    candidate.psnDeviceUid == null &&
                    matches(isPs5 = candidate.isPs5, nickname = candidate.nickname, device = device)
            } ?: continue

            matchedHostIds += host.hostId
            matches += PsnMatch(hostId = host.hostId, device = device)
        }
        return matches
    }

    /**
     * 「這台本地主機和這台 PSN 主機是不是同一台」的唯一判準（16 §5.2 規則 2）。
     *
     * 這裡與 [HostCandidates.merge] 是同一套規則的兩個呼叫點：對應頁猜錯只是綁錯一個 uid，
     * 精靈那邊猜錯會直接把註冊送去別人的主機，兩處的寬嚴一旦不同就會出現
     * 「清單上合成一台、實際綁的是另一台」。
     */
    fun matches(isPs5: Boolean, nickname: String, device: PsnConsoleDevice): Boolean =
        isPs5 == (device.type == HolepunchConsoleType.PS5) &&
            nicknameKey(nickname) == nicknameKey(device.name) &&
            nicknameKey(nickname).isNotEmpty()

    /**
     * 暱稱的比對鍵：只去前後空白、只忽略大小寫。
     *
     * 刻意不做前綴或包含比對：主機名稱是使用者自己取的，「PlayStation 5」與
     * 「PlayStation 5 Pro」之間的錯配後果是連到別人家裡的主機。
     */
    fun nicknameKey(nickname: String): String = nickname.trim().lowercase()
}

/**
 * uid → hex，當作畫面、狀態與去重用的穩定鍵（`ByteArray` 的 equals 是參考比較，
 * 不能直接當 Map key 或放進 Set）。
 *
 * 只留這一份：P2-7 之前對應頁與這裡各寫一份，兩邊的大小寫或補零只要有一處不同，
 * 「同一台主機」就會被當成兩台（10 §3 P2-7）。
 */
internal fun ByteArray.toHexKey(): String = joinToString("") { byte ->
    val value = byte.toInt() and 0xFF
    HEX[value ushr 4].toString() + HEX[value and 0x0F]
}

private const val HEX = "0123456789abcdef"
