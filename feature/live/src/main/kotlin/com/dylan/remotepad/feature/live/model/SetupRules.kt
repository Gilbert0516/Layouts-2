package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.platform.PlatformEntry

/** 開播設定流程的步驟（docs/28 §4.2）。 */
enum class SetupStep {
    /** 第 0 步：在手機上玩，還是看電視玩（純淨模式）。只有從首頁進來才有。 */
    MODE,

    /** 第 1 步：選平台（或已存的目的地、或只錄影）。 */
    PLATFORM,

    /** 第 2 步：位址與金鑰。 */
    KEY,

    /** 第 3 步：開播前檢查。 */
    CHECK,
}

/** 設定流程從哪裡打開；決定有沒有第 0 步，以及完成時外層要做什麼。 */
enum class SetupEntry {
    /** 首頁全頁：完成時 arm 後導去串流頁。 */
    HOME,

    /** 串流頁的直播面板：完成時直接開播。 */
    PANEL,

    /** 純淨模式的導播台：同面板。 */
    CONSOLE,

    /**
     * 「直播目的地」頁的「新增目的地」（docs/33 §4.7）：只有選平台、貼金鑰兩步，存好就結束，
     * 不進第 3 步、不 arm、不開播。
     */
    MANAGE,
    ;

    /** 只管目的地、不開播。 */
    val manageOnly: Boolean get() = this == MANAGE

    /**
     * 打開時要不要接上次的目的地（docs/33 §4.1）。首頁有自己的確認框（`LiveQuickStartDialog`），
     * 「新增目的地」本來就是要加新的。
     */
    val resumesLast: Boolean
        get() = when (this) {
            HOME, MANAGE -> false
            PANEL, CONSOLE -> true
        }
}

/** 第 2 步存好之後往哪走（docs/33 §4.5、§4.7）。 */
enum class AfterSave {
    /** 「新增目的地」：存好就結束流程。 */
    FINISH,

    /** 從第 3 步連線測試按「修正」進來的：回到原本的第 3 步，計劃不動。 */
    BACK_TO_CHECK,

    /** 第 3 步「再加一個平台」：掛到那一路，回到第 3 步。 */
    ATTACH_EXTRA,

    /** 一般情況：這個目的地當主平台，進第 3 步。 */
    CHECK,
}

object SetupRules {

    fun afterSave(entry: SetupEntry, adding: Boolean, fixing: Boolean): AfterSave = when {
        entry.manageOnly -> AfterSave.FINISH
        fixing -> AfterSave.BACK_TO_CHECK
        adding -> AfterSave.ATTACH_EXTRA
        else -> AfterSave.CHECK
    }
}

/**
 * 步驟的前進與返回。用一個堆疊記走過的路：選了已存的目的地或「只錄影」會從第 1 步直接跳到第 3 步，
 * 這時候按返回要回第 1 步，不是回一個沒走過的第 2 步。
 */
class SetupNavigator(entry: SetupEntry) {

    private val stack = ArrayDeque<SetupStep>().apply {
        add(if (entry == SetupEntry.HOME) SetupStep.MODE else SetupStep.PLATFORM)
    }

    /** 這個入口總共有幾步（給步驟指示用）。 */
    val totalSteps: Int = when (entry) {
        SetupEntry.HOME -> 4
        SetupEntry.PANEL, SetupEntry.CONSOLE -> 3
        SetupEntry.MANAGE -> 2
    }

    private val firstStepOrdinal: Int = if (entry == SetupEntry.HOME) 0 else 1

    val current: SetupStep get() = stack.last()

    /** 步驟指示的第幾格（從 1 起算）。跳過的步也算走過，指示條才不會倒退。 */
    val indicatorStep: Int get() = current.ordinal - firstStepOrdinal + 1

    val canGoBack: Boolean get() = stack.size > 1

    fun goTo(step: SetupStep) {
        if (stack.last() != step) stack.addLast(step)
    }

    /** @return 回得去就 true；已經在第一步時回 false，交給外層關掉流程。 */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeLast()
        return true
    }

    /** 回到第一步（面板重新打開時用）。 */
    fun reset() {
        while (stack.size > 1) stack.removeLast()
    }

    /**
     * 從第一步直接跳到 [step]，堆疊排成「第一步 → [step]」（docs/33 §4.1：面板與導播台照上次的開播，
     * 一打開就在第 3 步，按返回回到平台清單）。
     */
    fun startAt(step: SetupStep) {
        reset()
        goTo(step)
    }

    /**
     * 退回堆疊裡最近一次的 [step]（第 3 步「再加一個平台」走完第 1、2 步後回到原本的第 3 步）。
     * 這樣之後按返回是回到加平台之前的路，不是回到剛剛那個平台的填金鑰頁。
     * 堆疊裡沒有 [step] 時當作 [goTo]。
     */
    fun returnTo(step: SetupStep) {
        if (step !in stack) {
            goTo(step)
            return
        }
        while (stack.last() != step) stack.removeLast()
    }
}

/** 位址欄的問題。 */
enum class UrlProblem { EMPTY, NOT_RTMP, NEEDS_RTMPS, HAS_SPACES }

object StreamUrlRules {

    /** 推流位址檢查：只收 rtmp:// 與 rtmps://（docs/28 §15.2：SRT 不做）。 */
    fun check(url: String, tlsOnly: Boolean): UrlProblem? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return UrlProblem.EMPTY
        if (trimmed.any { it.isWhitespace() }) return UrlProblem.HAS_SPACES
        val lower = trimmed.lowercase()
        val isRtmps = lower.startsWith("rtmps://")
        val isRtmp = lower.startsWith("rtmp://")
        if (!isRtmp && !isRtmps) return UrlProblem.NOT_RTMP
        // 只剩 scheme 沒有主機名稱
        if (trimmed.substringAfter("://").isBlank()) return UrlProblem.NOT_RTMP
        if (tlsOnly && !isRtmps) return UrlProblem.NEEDS_RTMPS
        return null
    }

    /** 金鑰檢查：非空、沒有空白（從網頁複製常帶到換行）。 */
    fun keyOk(key: String): Boolean {
        val trimmed = key.trim()
        return trimmed.isNotEmpty() && trimmed.none { it.isWhitespace() }
    }

    /**
     * 貼上的位址能不能蓋掉現有的位址：預填而且不讓改的（每個人都一樣的 ingest）不蓋，只取金鑰。
     * 第 2 步、首頁確認框、修正對話框講同一套。
     */
    fun urlEditable(platform: PlatformEntry?): Boolean =
        platform == null || platform.ingestEditable || platform.ingestUrl == null

    /** 顯示用：只留 scheme 與主機名稱，路徑可能藏著帳號代號。 */
    fun displayHost(url: String): String {
        val afterScheme = url.substringAfter("://", url)
        return afterScheme.substringBefore('/').substringBefore('?')
    }
}

object QualityRules {

    /**
     * 這個平台收得下的檔位（docs/28 §6.3：上限照目錄）。沒有平台（只錄影）時全部可選。
     * 檔位不收費（docs/28 §9.2，2026-11-16 起），收得下就能選。
     */
    fun allowedFor(platform: PlatformEntry?): List<LiveQuality> = LiveQuality.entries.filter { q ->
        platform == null || (q.shortSide <= platform.maxShortSide && q.fps <= platform.maxFps)
    }
}
