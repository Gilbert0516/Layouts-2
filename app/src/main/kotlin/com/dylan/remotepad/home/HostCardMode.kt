package com.dylan.remotepad.home

import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.HostState

/**
 * 主機卡上的三種玩法（16 §6.3）：串流、遠端、手柄三段平起平坐，一顆主按鈕照選中的那段走。
 *
 * 取代原本的「一顆 Play＋左下『僅當手柄』＋齒輪彈窗」：Play 走哪條路看不出來，要遠端的人只好
 * 開彈窗，手柄又同時出現在三個地方。
 */
enum class HostCardMode(val storageKey: String) {
    /** 區網串流：畫面在這支手機上。 */
    STREAM("stream"),

    /** 遠端遊玩：走 PSN（Pro）。在家且開著「在家自動改走區網」時仍會改走本地。 */
    REMOTE("remote"),

    /** 僅當手柄：畫面看電視，手機只送輸入。 */
    CONTROLLER("controller"),
    ;

    companion object {
        fun fromStorageKey(key: String?): HostCardMode? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * 卡片沒被使用者手動切過時，預設選哪一段。
 *
 * 規則依序：
 * 1. 這台上次用的是手柄 → 手柄。手柄是另一種產品形態（人要的是當手把），不因網路狀況自動換掉。
 * 2. 這一輪探到它（開機或待機）→ 串流；只有上次選遠端、而且關掉了「在家自動改走區網」才留在遠端——
 *    那是明講過在家也要走 PSN 的人。
 * 3. 探索還在跑 → 先照上次的（沒有就串流），等這一輪有結論再決定；不在這幾秒內來回跳。
 * 4. 沒探到：遠端開著、而且這台連過或已對好 PSN → 遠端；否則照上次的，沒有就串流。
 *
 * @param remembered 這台主機上次從卡片實際啟動的玩法；null＝沒紀錄。
 * @param liveState 這一輪探索看到的狀態；null＝沒探到。
 */
internal fun autoCardMode(
    remembered: HostCardMode?,
    liveState: HostState?,
    discovering: Boolean,
    host: StoredHostSummary,
    remoteEnabled: Boolean,
    preferLocal: Boolean,
): HostCardMode {
    if (remembered == HostCardMode.CONTROLLER) return HostCardMode.CONTROLLER
    if (liveState == HostState.READY || liveState == HostState.STANDBY) {
        return if (remembered == HostCardMode.REMOTE && !preferLocal) HostCardMode.REMOTE else HostCardMode.STREAM
    }
    if (discovering) return remembered ?: HostCardMode.STREAM
    val remoteLikely = host.lastConnectedAt != null || host.psnDeviceUid != null
    if (remoteEnabled && remoteLikely) return HostCardMode.REMOTE
    return remembered ?: HostCardMode.STREAM
}

/**
 * 沒有卡片紀錄的主機，從舊的全域「上次模式」推一個起點。
 *
 * 只繼承手柄：原本頁頂那顆「繼續（手柄）」就是靠這兩個值出現的，拿掉它之後這群人打開首頁
 * 應該直接看到卡片停在手柄。串流與遠端不繼承——規則 2、4 會照網路狀況選得比舊紀錄準。
 */
internal fun legacyCardMode(hostId: String, lastHostId: String?, lastMode: AppMode): HostCardMode? =
    HostCardMode.CONTROLLER.takeIf { lastMode == AppMode.CONTROLLER && lastHostId == hostId }

/** 主按鈕下方那一行說明；每一種只對應一句字串。 */
enum class CardHint {
    STREAM_READY,
    STANDBY_WAKE,
    STREAM_AWAY,
    REMOTE_DISABLED,
    REMOTE_FALLBACK,
    REMOTE_LOCAL_AUTO,
    REMOTE_NEEDS_MATCH,
    REMOTE_HOST_OFF,
    REMOTE_LOCAL_HINT,
    REMOTE_READY,
    PAD_READY,
    PAD_AWAY,
}

/**
 * 決定說明行。null＝不顯示（探索還在跑、狀態列已經寫著「找找看」，這裡不重複）。
 *
 * 遠端那幾句沿用原本齒輪彈窗的副標順序（10 §2 P1-11、P1-13）：功能被後台關掉最優先；
 * 主機就在區網上而且會自動改路時，對應與主機端開關都不相干，先講「會改走區網」。
 *
 * @param fellBackToRemote 剛按了串流卻找不到主機、卡片被切到遠端（16 §6.3 決策：切過去但不自動連）。
 */
internal fun cardHint(
    mode: HostCardMode,
    liveState: HostState?,
    discovering: Boolean,
    host: StoredHostSummary,
    remoteEnabled: Boolean,
    preferLocal: Boolean,
    fellBackToRemote: Boolean,
): CardHint? {
    val onLocal = liveState == HostState.READY || liveState == HostState.STANDBY
    return when (mode) {
        HostCardMode.STREAM -> when {
            liveState == HostState.READY -> CardHint.STREAM_READY
            liveState == HostState.STANDBY -> CardHint.STANDBY_WAKE
            discovering -> null
            else -> CardHint.STREAM_AWAY
        }
        HostCardMode.REMOTE -> when {
            !remoteEnabled -> CardHint.REMOTE_DISABLED
            onLocal && preferLocal -> CardHint.REMOTE_LOCAL_AUTO
            fellBackToRemote -> CardHint.REMOTE_FALLBACK
            host.psnDeviceUid == null -> CardHint.REMOTE_NEEDS_MATCH
            host.remotePlayEnabled == false -> CardHint.REMOTE_HOST_OFF
            onLocal -> CardHint.REMOTE_LOCAL_HINT
            else -> CardHint.REMOTE_READY
        }
        HostCardMode.CONTROLLER -> when {
            liveState == HostState.READY -> CardHint.PAD_READY
            liveState == HostState.STANDBY -> CardHint.STANDBY_WAKE
            discovering -> null
            else -> CardHint.PAD_AWAY
        }
    }
}
