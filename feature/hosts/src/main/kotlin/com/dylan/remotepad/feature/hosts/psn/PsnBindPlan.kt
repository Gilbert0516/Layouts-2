package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.PsnConsoleDevice

/** 一筆「依 PSN 識別碼回寫遠端遊玩開關」的動作（10 §2 P1-9）。 */
data class RemotePlayWriteback(
    /** PSN 主機識別碼，32 bytes。 */
    val uid: ByteArray,
    /** PSN 這次回報的開關值。 */
    val enabled: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RemotePlayWriteback) return false
        return enabled == other.enabled && uid.contentEquals(other.uid)
    }

    override fun hashCode(): Int = 31 * uid.contentHashCode() + enabled.hashCode()

    override fun toString(): String = "RemotePlayWriteback(uid=${uid.toHexKey()}, enabled=$enabled)"
}

/** 挑選清單裡的一列：這台本地主機現在能不能拿、拿了會從誰手上搶過來（10 §2 P1-10）。 */
data class PsnMatchCandidate(
    val host: StoredHostSummary,
    /** 已經綁在「正在挑的這台」PSN 主機上，點它等於沒動作。 */
    val isCurrent: Boolean,
    /**
     * 這台本地主機已經被「另一台」PSN 主機佔走時，那台的名稱；沒被佔走就是 null。
     *
     * 佔用它的 PSN 主機不在這次的清單裡（例如換了帳號）時也是 null——講不出是哪一台
     * 的話，寫一句沒有主詞的警告只會讓人更困惑。
     */
    val occupiedByName: String?,
) {
    /** 被別台 PSN 主機佔走（不論叫不叫得出名字）。 */
    val occupied: Boolean get() = !isCurrent && host.psnDeviceUid != null
}

/**
 * 「誰綁誰」的純規則（10 §2 P1-9、P1-10）。
 *
 * 抽成純函式的理由：真正落地的兩個動作都在資料庫那一側（[com.dylan.remotepad.core.data.db.HostDao]
 * 的 `updateRemotePlayEnabledByDevice` 與 `linkPsnDeviceExclusively`），而
 * `PsnDeviceRepository` 要真的跑起來得有 Room、JNI 與 PSN 伺服器，JVM 單測碰不到。
 * 把「要寫哪些值」「誰會被清掉」留在這裡，規則本身就能釘死。
 */
object PsnBindPlan {

    /**
     * 這次 `load()` 要回寫的遠端遊玩開關。
     *
     * 對清單裡**每一台**都回寫，而不是只對這次新配對上的那幾台：綁定是一次性的，
     * 但「主機端有沒有開遠端遊玩」是會變的——使用者在主機設定裡關掉之後，本地存的
     * 還是綁定當下那個 true，07 §10 的「主機沒開遠端遊玩」那條歸因就永遠不會命中。
     *
     * 同一顆 uid 只回寫一次：PS4 與 PS5 兩次查詢有可能帶回同一台主機。
     */
    fun remotePlayWriteback(devices: List<PsnConsoleDevice>): List<RemotePlayWriteback> {
        val seen = mutableSetOf<String>()
        val plan = mutableListOf<RemotePlayWriteback>()
        for (device in devices) {
            if (!seen.add(device.uid.toHexKey())) continue
            plan += RemotePlayWriteback(uid = device.uid, enabled = device.remotePlayEnabled)
        }
        return plan
    }

    /** 目前持有 [uid] 的本地主機；正常只會有一台，P1-10 之前可能有好幾台。 */
    fun holdersOf(uid: ByteArray, hosts: List<StoredHostSummary>): List<String> =
        hosts.filter { it.psnDeviceUid?.contentEquals(uid) == true }.map { it.hostId }

    /**
     * 把 [uid] 綁到 [keepHostId] 時，會被清掉綁定的其他本地主機。
     *
     * 這是 `HostDao.unlinkPsnDeviceExcept` 那句 SQL 的規格：同一顆 uid 掛在兩台本地
     * 主機上時，首頁會出現兩個看起來不同、實際連到同一台主機的遠端入口。
     */
    fun hostsLosingDevice(
        uid: ByteArray,
        keepHostId: String,
        hosts: List<StoredHostSummary>,
    ): List<String> = holdersOf(uid, hosts).filter { it != keepHostId }

    /**
     * 為 [target] 這台 PSN 主機算出挑選清單。
     *
     * @param devices 這次列出的所有 PSN 主機，用來把「佔用者」翻成看得懂的名字。
     */
    fun candidates(
        target: PsnConsoleDevice,
        devices: List<PsnConsoleDevice>,
        hosts: List<StoredHostSummary>,
    ): List<PsnMatchCandidate> {
        val holders = holdersOf(target.uid, hosts).toSet()
        return hosts.map { host ->
            val isCurrent = host.hostId in holders
            val occupier = host.psnDeviceUid
                ?.takeIf { !isCurrent }
                ?.let { uid -> devices.firstOrNull { it.uid.contentEquals(uid) } }
            PsnMatchCandidate(
                host = host,
                isCurrent = isCurrent,
                occupiedByName = occupier?.name,
            )
        }
    }
}
