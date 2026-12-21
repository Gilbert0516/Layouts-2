package com.dylan.remotepad.home

import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostState

/**
 * `lan_console` 事件（27 B2）的純規則：首頁一輪區網探索結束時，報這支手機所在的網路上有沒有主機。
 *
 * 為什麼要有：漏斗的分母裡混著有主機和沒主機的人，問卷答案又不可靠（27 §1.6）。
 * 每次安裝只報一次；報過 `none`／`no_wifi` 的安裝，之後第一次看到主機時補報一次世代，然後永不再報。
 * 不帶主機名稱、位址、數量（02 §8）——值只有下面四種。
 *
 * 純函式、不碰 Android，JVM 單測見 LanConsoleReportTest。
 */
internal object LanConsoleReport {

    const val VALUE_PS5 = "ps5"
    const val VALUE_PS4 = "ps4"
    const val VALUE_NONE = "none"
    const val VALUE_NO_WIFI = "no_wifi"

    /** 這次安裝報到哪一步了；存在 app 的 SharedPreferences，上線後不改值。 */
    enum class Stage(val storageKey: String) {
        /** 還沒報過。 */
        NEVER("never"),

        /** 報過 `none` 或 `no_wifi`，等第一次看到主機補報世代。 */
        PROVISIONAL("provisional"),

        /** 報過世代，永不再報。 */
        DONE("done"),
        ;

        companion object {
            fun fromStorageKey(value: String?): Stage = entries.firstOrNull { it.storageKey == value } ?: NEVER
        }
    }

    /** 一輪探索看到了哪幾代主機；只記世代，不留名稱與位址。 */
    data class Seen(val ps5: Boolean = false, val ps4: Boolean = false) {
        val any: Boolean get() = ps5 || ps4

        /** 把一次探索回報併進來；`UNKNOWN` 不算看到（卡片那邊也不認它）。 */
        fun plus(found: List<DiscoveredHost>): Seen {
            val alive = found.filter { it.state != HostState.UNKNOWN }
            return Seen(
                ps5 = ps5 || alive.any { it.isPs5 },
                ps4 = ps4 || alive.any { !it.isPs5 },
            )
        }
    }

    /** 這一輪要報什麼、報完之後進到哪一步。 */
    data class Decision(val value: String, val next: Stage)

    /**
     * 這一輪的網路能不能下「沒有主機」的結論：要在 Wi‑Fi（或有線）上，而且沒開 VPN。
     *
     * 「在不在 Wi‑Fi 上」沿用 [NetworkStatus.isLocal]（首頁卡片、遠端自動改路同一個判斷）。
     * VPN 另外排除：開著 VPN 時探索廣播出不去（19 A4），一輪看不到主機不代表家裡沒有，
     * 報 `none` 會把有主機的人算進沒主機的那一邊。查不到網路（null）也當不能下結論。
     */
    fun canConcludeNone(network: NetworkStatus?): Boolean =
        network != null && network.isLocal && !network.isVpn

    /**
     * 一輪探索結束時該不該報、報什麼。回 null＝這一輪不報。
     *
     * - 看到主機是確定的結論，不管這一輪有沒有跑滿、網路是什麼：報世代（兩種都有報 `ps5`）。
     *   還沒報過或報過 `none`／`no_wifi` 都報這一次，之後 [Stage.DONE]。
     * - 沒看到主機只在**還沒報過**、而且這一輪**跑滿**時才報：能下結論報 `none`，不能報 `no_wifi`。
     *   中途被打斷（離開首頁、按了主按鈕）的一輪什麼都不算，等下一輪。
     * - [Stage.DONE] 一律不報。
     *
     * @param completed 這一輪是不是跑滿了時限（首頁那一輪的 5 秒）
     * @param network 這一輪結束時的網路；null＝查不到
     */
    fun decide(stage: Stage, seen: Seen, completed: Boolean, network: NetworkStatus?): Decision? {
        if (stage == Stage.DONE) return null
        if (seen.any) return Decision(if (seen.ps5) VALUE_PS5 else VALUE_PS4, Stage.DONE)
        if (stage != Stage.NEVER || !completed) return null
        val value = if (canConcludeNone(network)) VALUE_NONE else VALUE_NO_WIFI
        return Decision(value, Stage.PROVISIONAL)
    }
}
