package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.platform.KeyAccess
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier

/** 「金鑰在哪拿」那一行要講哪一句（docs/33 §4.2）。 */
enum class KeyAccessNote {
    /** 平台自己的 app 裡就有。 */
    APP,

    /** 要用瀏覽器開網頁；手機上版面不對就切電腦版網站。 */
    BROWSER,

    /** 金鑰頁是給電腦用的：在電腦上拿、掃 QR 傳過來。 */
    COMPUTER,

    /** 同上，但這台裝置沒有掃描器：在電腦上拿，再貼進來。 */
    COMPUTER_NO_SCAN,
}

/** 「金鑰多久有效」那一行要講哪一句（docs/33 §4.2）。 */
sealed interface KeyLifeNote {
    /** 長期有效，存一次以後都不用再貼。 */
    data object LongLived : KeyLifeNote

    /**
     * 每場都要重新拿，拿到後 [amount] 分鐘（[inHours] 時是小時）內要開始推。
     * 整除 60 而且至少一小時才用小時講（視頻號的 120 分鐘講成 2 小時）。
     */
    data class Window(val amount: Int, val inHours: Boolean) : KeyLifeNote

    /** 平台預設每場換、但有固定金鑰開關，目錄也標成每場換（我們每場都會請使用者貼）。 */
    data object OptInEachStream : KeyLifeNote

    /**
     * 平台預設每場換、但有固定金鑰開關，目錄沒標成每場換（Facebook、Rumble）：我們會沿用存下來的金鑰，
     * 所以要請使用者去平台把固定金鑰打開，不然下一場這把會被拒。
     */
    data object OptInDefault : KeyLifeNote

    /** 每次開播都要重新拿金鑰，沒有已知的時限。 */
    data object EachStream : KeyLifeNote
}

/** 畫質上限那一行（目錄的上限欄位）。 */
data class QualityCapNote(val shortSide: Int, val fps: Int, val maxBitrateKbps: Int) {
    /** `1080p60`：規格寫法，各語言一樣。 */
    val label: String get() = "${shortSide}p$fps"
}

/**
 * 第 2 步上方「開播前要知道」那一塊（docs/33 §4.2），最多四行。每一項 null 就不顯示那一行。
 *
 * @param requirementKey 帳號門檻的字串資源名（目錄的 `requirementKey`）
 */
data class KeyNotes(
    val requirementKey: String?,
    val access: KeyAccessNote?,
    val life: KeyLifeNote?,
    val cap: QualityCapNote?,
) {
    val isEmpty: Boolean get() = requirementKey == null && access == null && life == null && cap == null
}

/** 「開播前要知道」選哪幾句。純函式，畫面只管把句子印出來。 */
object KeyNoteRules {

    /**
     * @param includeKeyRows false 時不講金鑰的兩行（一鍵登入的畫面：不用找金鑰）
     * @param scanAvailable 這台裝置叫得出掃描器（沒有就不叫人「用下面的掃描 QR」）
     */
    fun of(platform: PlatformEntry, includeKeyRows: Boolean = true, scanAvailable: Boolean = true): KeyNotes {
        // 自訂伺服器：金鑰多久有效、上限多少都是使用者的伺服器說了算，目錄裡的值只是預設，不拿來講
        val custom = platform.tier == PlatformTier.CUSTOM
        return KeyNotes(
            requirementKey = platform.requirementKey?.takeIf { it.isNotBlank() },
            access = if (includeKeyRows) access(platform.keyAccess, scanAvailable) else null,
            life = if (includeKeyRows && !custom) life(platform) else null,
            cap = if (custom) null else QualityCapNote(platform.maxShortSide, platform.maxFps, platform.maxBitrateKbps),
        )
    }

    fun access(access: KeyAccess, scanAvailable: Boolean = true): KeyAccessNote? = when (access) {
        // 沒核實過的平台不亂猜（docs/33 §4.2）
        KeyAccess.UNKNOWN -> null
        KeyAccess.APP -> KeyAccessNote.APP
        KeyAccess.BROWSER -> KeyAccessNote.BROWSER
        KeyAccess.COMPUTER -> if (scanAvailable) KeyAccessNote.COMPUTER else KeyAccessNote.COMPUTER_NO_SCAN
    }

    fun life(platform: PlatformEntry): KeyLifeNote {
        val minutes = platform.keyValidMinutes
        return when {
            !platform.keyChangesEachStream && platform.persistentKeyOptIn -> KeyLifeNote.OptInDefault
            !platform.keyChangesEachStream -> KeyLifeNote.LongLived
            minutes != null && minutes > 0 -> window(minutes)
            platform.persistentKeyOptIn -> KeyLifeNote.OptInEachStream
            else -> KeyLifeNote.EachStream
        }
    }

    fun window(minutes: Int): KeyLifeNote.Window =
        if (minutes >= MINUTES_PER_HOUR && minutes % MINUTES_PER_HOUR == 0) {
            KeyLifeNote.Window(minutes / MINUTES_PER_HOUR, inHours = true)
        } else {
            KeyLifeNote.Window(minutes, inHours = false)
        }

    /**
     * 貼好金鑰後主按鈕旁的提醒「N 分鐘內要開播」：只有每場換金鑰、而且有已知時限的平台才有。
     */
    fun goLiveWindow(platform: PlatformEntry): KeyLifeNote.Window? {
        val minutes = platform.keyValidMinutes ?: return null
        if (!platform.keyChangesEachStream || minutes <= 0) return null
        return window(minutes)
    }

    private const val MINUTES_PER_HOUR = 60
}
