package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.ConsoleTarget
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.PsnConsoleDevice

/** 這台候選主機現在「看得到的地方」（16 §5.2）。 */
enum class HostPresence {
    /** 區網探索到，同時也在 PSN 帳號的主機清單裡。 */
    BOTH,

    /** 只在區網看得到（沒登入、或這台沒在帳號清單上）。 */
    LAN,

    /** 只在 PSN 帳號清單裡（人不在家）。 */
    PSN_ONLY,
}

/**
 * 精靈「選主機」步上的一列（16 §5.2）。
 *
 * 一列可能同時來自三個來源：區網探索、PSN 帳號的主機清單、本機已配對過的紀錄。
 * 合併規則在 [HostCandidates.merge]；這個型別只描述「合併後的一台主機長什麼樣」。
 *
 * @param key 畫面與狀態的穩定鍵。取用順序：探索 host-id ＞ 已存 hostId ＞ PSN uid hex ＞ 手動 IP。
 *   三個來源的識別碼各自獨立，沒有這一層的話同一台主機在兩次合併之間會換 key，
 *   選中的那一列就會跳掉。
 * @param ambiguousName 同世代同名的主機不只一台，所以這一列**沒有**自動和 PSN 那邊對上
 *   （16 §5.2 規則 3）。註冊回來有 MAC，那時會自己對上。
 */
data class HostCandidate(
    val key: String,
    val name: String,
    val isPs5: Boolean,
    val discovered: DiscoveredHost?,
    val psn: PsnConsoleDevice?,
    val stored: StoredHostSummary?,
    val ambiguousName: Boolean = false,
) {

    /**
     * 能不能走免 PIN 註冊。
     *
     * `remotePlayEnabled == false` 是主機端明確關掉了遠端遊玩，打洞一定逾時；null 是
     * 「還不知道」，不擋（07 §10 的歸因也是這樣分的）。
     */
    val canRegisterViaPsn: Boolean get() = psn != null && psn.remotePlayEnabled != false

    val presence: HostPresence
        get() = when {
            discovered != null && psn != null -> HostPresence.BOTH
            discovered != null -> HostPresence.LAN
            else -> HostPresence.PSN_ONLY
        }

    /** PIN 配對要用的位址；PSN_ONLY 且沒配對過時為 null，那條路就走不了。 */
    val address: String? get() = discovered?.address ?: stored?.lastAddress

    /** 已經配對過，這一次是重配。 */
    val paired: Boolean get() = stored != null

    /**
     * PIN 配對要用的協定 target。
     *
     * 探索回應帶了 system_version，最準；只在 PSN 清單上的主機只知道世代，
     * 第五代可以用 [ConsoleTarget.PS5_UNKNOWN]，第四代的韌體區間猜不出來（會影響
     * 能不能用 Online ID），交給手動輸入那條分支去問。
     */
    val target: ConsoleTarget?
        get() = discovered?.target
            ?: stored?.let { ConsoleTarget.fromNative(it.target) }
            ?: ConsoleTarget.PS5_UNKNOWN.takeIf { isPs5 }
}

/**
 * 三個來源合併成一份候選主機清單（16 §5.2）。
 *
 * 純函式，不碰 Android 也不碰 Room：合併規則錯掉的後果是「連到別人家裡的主機」，
 * 這種事不能只靠真機跑一次來驗（同一台主機要湊出同名的第二台才重現得了）。
 *
 * 只有**區網探索**與 **PSN 清單**會產生新的一列；已存主機只用來替那兩者補上
 * 「已配對」的資訊。理由：一台既不在區網、又不在帳號清單上的已存主機，在這一步
 * 什麼都做不了（沒有位址可以 PIN，也沒有 uid 可以免 PIN），列出來只會讓人點了沒反應。
 * 重新配對那條路徑不經過清單，是直接帶著那台主機進 REGISTER 步的。
 */
object HostCandidates {

    fun merge(
        discovered: List<DiscoveredHost>,
        psnDevices: List<PsnConsoleDevice>,
        stored: List<StoredHostSummary>,
    ): List<HostCandidate> {
        // ---- 規則 1：探索結果與已存主機以 host-id／MAC 對上 ----
        // 已存主機的 hostId 就是「探索 host-id，沒有才退成 MAC hex」（見 HostMapper），
        // 兩邊都可能是 MAC 的 hex，大小寫不保證一致，所以比對忽略大小寫。
        val takenHostIds = mutableSetOf<String>()
        val lanRows = discovered.map { host ->
            val match = host.hostId
                ?.takeIf { it.isNotBlank() }
                ?.let { id -> stored.firstOrNull { it.hostId.equals(id, ignoreCase = true) } }
                ?.also { takenHostIds += it.hostId }
            HostCandidate(
                key = host.hostId?.takeIf { it.isNotBlank() } ?: match?.hostId ?: host.address,
                name = match?.nickname?.takeIf { it.isNotBlank() } ?: host.name.ifBlank { host.address },
                isPs5 = host.isPs5,
                discovered = host,
                psn = null,
                stored = match,
            )
        }.toMutableList()

        // ---- 規則 2 前：uid 已經綁過的直接對上 ----
        // 使用者（或上一輪 autoMatch）指定過的對應優先於暱稱猜測，和 PsnDeviceMatcher 一致。
        val usedDevices = mutableSetOf<String>()
        val leftoverDevices = mutableListOf<PsnConsoleDevice>()
        for (device in psnDevices) {
            if (!usedDevices.add(device.uid.toHexKey())) continue
            val boundIndex = lanRows.indexOfFirst { row ->
                row.psn == null && row.stored?.psnDeviceUid?.contentEquals(device.uid) == true
            }
            if (boundIndex >= 0) {
                lanRows[boundIndex] = lanRows[boundIndex].copy(psn = device)
            } else {
                leftoverDevices += device
            }
        }

        // ---- 規則 2：世代相同 ＋ 暱稱 trim ignoreCase 相等 ----
        // ---- 規則 3：同名同世代不只一台時兩邊都不對，各自成一列並標記 ----
        val orphans = mutableListOf<HostCandidate>()
        for ((group, devices) in leftoverDevices.groupBy { NameKey.of(it) }) {
            // 沒有名字就沒有可比的東西：空字串對空字串不是「同一台」
            if (group.name.isEmpty()) {
                devices.mapTo(orphans) { psnRow(it, stored, takenHostIds, ambiguous = false) }
                continue
            }
            val rowIndexes = lanRows.indices.filter { index ->
                val row = lanRows[index]
                row.psn == null && row.stored?.psnDeviceUid == null && NameKey.of(row) == group
            }
            if (rowIndexes.size == 1 && devices.size == 1) {
                lanRows[rowIndexes[0]] = lanRows[rowIndexes[0]].copy(psn = devices[0])
                continue
            }
            // 同名的帳號主機不只一台、但區網只有一台時，Remote Play 明確關掉的那幾台排除後
            // 若只剩一台就對上（實機回饋：帳號下兩台 PS5-101，一台 Remote Play 關閉，同一台主機
            // 被拆成「區網」「僅帳號」兩列，點區網那列被說成帳號下找不到）。關掉 Remote Play 的
            // 主機連 PIN 都配不了，區網這台是它的機率可以忽略；萬一猜錯，免 PIN 註冊回來的
            // MAC 對不上探索的 host-id，WizardViewModel.saveRegistered 會拒絕把兩邊綁在一起。
            val usable = devices.filter { it.remotePlayEnabled != false }
            if (rowIndexes.size == 1 && devices.size > 1 && usable.size == 1) {
                lanRows[rowIndexes[0]] = lanRows[rowIndexes[0]].copy(psn = usable[0])
                (devices - usable.toSet()).mapTo(orphans) { psnRow(it, stored, takenHostIds, ambiguous = false) }
                continue
            }
            // 對不上（沒有同名的區網主機）就只是各自成一列，不是「同名有歧義」；
            // 兩邊都有東西才需要在副標上解釋為什麼沒自動合併。
            val ambiguous = rowIndexes.isNotEmpty()
            for (index in rowIndexes) {
                lanRows[index] = lanRows[index].copy(ambiguousName = true)
            }
            devices.mapTo(orphans) { device ->
                psnRow(device, stored, takenHostIds, ambiguous)
            }
        }

        return (lanRows + orphans).sortedWith(ORDER)
    }

    /** 只在 PSN 清單上的一台主機。已存主機若已經綁著這顆 uid，順手帶上「已配對」。 */
    private fun psnRow(
        device: PsnConsoleDevice,
        stored: List<StoredHostSummary>,
        takenHostIds: Set<String>,
        ambiguous: Boolean,
    ): HostCandidate {
        val bound = stored.firstOrNull {
            it.hostId !in takenHostIds && it.psnDeviceUid?.contentEquals(device.uid) == true
        }
        return HostCandidate(
            key = bound?.hostId ?: device.uid.toHexKey(),
            name = device.name.ifBlank { bound?.nickname.orEmpty() },
            isPs5 = device.type == HolepunchConsoleType.PS5,
            discovered = null,
            psn = device,
            stored = bound,
            ambiguousName = ambiguous,
        )
    }

    /**
     * 排序：BOTH → LAN → PSN_ONLY，同一組裡已配對的靠後。
     *
     * 已配對的沉底是因為這一步的用途是「加一台新主機」；已經配好的那幾台出現在最上面
     * 只會讓人以為要先把它們再配一次。
     */
    private val ORDER: Comparator<HostCandidate> =
        compareBy<HostCandidate> { it.presence.ordinal }.thenBy { if (it.paired) 1 else 0 }

    /** 暱稱比對用的鍵：世代 + trim 後轉小寫的暱稱（規則與 [PsnDeviceMatcher] 同一套）。 */
    private data class NameKey(val isPs5: Boolean, val name: String) {
        companion object {
            fun of(device: PsnConsoleDevice) = NameKey(
                isPs5 = device.type == HolepunchConsoleType.PS5,
                name = PsnDeviceMatcher.nicknameKey(device.name),
            )

            fun of(row: HostCandidate) = NameKey(
                isPs5 = row.isPs5,
                name = PsnDeviceMatcher.nicknameKey(row.name),
            )
        }
    }
}
