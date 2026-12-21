package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformEntry

/** 面板與導播台打開設定流程時的落點（[PlanRules.resumeStep]）。 */
enum class ResumeStep {
    /** 照舊從平台清單開始。 */
    PLATFORM,

    /** 主平台每場換金鑰：落在第 2 步貼這一場的，其餘帶好。 */
    KEY,

    /** 全部可以直接用：落在第 3 步。 */
    CHECK,
}

/**
 * 一次開播要推去哪的判斷（docs/28 §4.2 第三步、§5.3 同播與雙格式、§6.4 同播規則）。純函式，
 * 精靈第 3 步、首頁一鍵確認框、導播台三處講同一套話。
 */
object PlanRules {

    const val TWITCH = "twitch"
    const val KICK = "kick"

    /** 有分類可以選的平台（YouTube 沒有遊戲分類這回事，docs/28 §6.2）。 */
    private val CATEGORY_PLATFORMS = setOf(TWITCH)

    fun supportsCategory(platformId: String): Boolean = platformId in CATEGORY_PLATFORMS

    /**
     * 這個目的地現在能不能直接開播（「已設定」）。
     *
     * 一鍵目的地看帳號還在不在（`DestinationStore.hasKey` 對它一律是 false，金鑰每次開播前才向平台要）；
     * 帳號被登出或解不開時要重新登入。其餘看本機有沒有存金鑰。
     */
    fun isReady(destination: LiveDestination, hasKey: Boolean, accountIds: Set<String>): Boolean {
        val account = destination.accountId
        return if (account != null) account in accountIds else hasKey
    }

    /** 一鍵目的地的帳號不見了：點它要先重新登入。 */
    fun needsLogin(destination: LiveDestination, accountIds: Set<String>): Boolean {
        val account = destination.accountId ?: return false
        return account !in accountIds
    }

    /** 每場換金鑰的平台、又是貼金鑰的目的地：上次的金鑰這一場已經不能用，開播前要先貼這一場的。 */
    fun needsFreshKey(destination: LiveDestination, platform: PlatformEntry?): Boolean =
        destination.accountId == null && platform?.keyChangesEachStream == true

    /**
     * 「照上次的開播」能不能用這個目的地：已設定好，或是每場換金鑰的平台（開播前補貼這一場的）。
     * 首頁確認框與面板、導播台的落點（[resumeStep]）講同一套（docs/33 §4.1）。
     */
    fun usableAgain(destination: LiveDestination, ready: Boolean, platform: PlatformEntry?): Boolean =
        ready || needsFreshKey(destination, platform)

    /**
     * 面板與導播台打開設定流程時落在哪一步（docs/33 §4.1）。
     *
     * 上次的目的地（[lastIds]）要全部都還在（[found] 是查得到的那些，同順序），而且每一個都 [usableAgain]，
     * 才接上次的：主平台每場換金鑰時落在第 2 步貼這一場的，其餘落在第 3 步（第二路要貼的在第 3 步貼）。
     * 少了任何一個、或有一鍵目的地被登出、或沒存金鑰，就照舊從平台清單開始。
     */
    fun resumeStep(
        lastIds: List<String>,
        found: List<LiveDestination>,
        ready: (LiveDestination) -> Boolean,
        platform: (LiveDestination) -> PlatformEntry?,
    ): ResumeStep {
        if (lastIds.isEmpty() || found.map { it.id } != lastIds) return ResumeStep.PLATFORM
        if (!found.all { usableAgain(it, ready(it), platform(it)) }) return ResumeStep.PLATFORM
        val primary = found.first()
        return if (needsFreshKey(primary, platform(primary))) ResumeStep.KEY else ResumeStep.CHECK
    }

    /**
     * 點平台格子時要沿用的已存目的地（docs/33 §4.1）：這個平台貼金鑰存的目的地裡最近建立的那一筆；
     * 沒有就是 null（開一筆新的）。一鍵目的地不算：一鍵登入用帳號去重，有自己的路。
     *
     * @param exclude 已經在這一場計劃裡的（「再加一個平台」時不能選到主平台自己）
     */
    fun pastedDestinationFor(platformId: String, saved: List<LiveDestination>, exclude: Set<String> = emptySet()): LiveDestination? =
        saved.filter { it.platformId == platformId && it.accountId == null && it.id !in exclude }
            .maxByOrNull { it.createdAtMs }

    /** 平台格子上要標「已設定」的平台（[pastedDestinationFor] 會有結果的那些）。 */
    fun pastedPlatformIds(saved: List<LiveDestination>, exclude: Set<String> = emptySet()): Set<String> =
        saved.filter { it.accountId == null && it.id !in exclude }.map { it.platformId }.toSet()

    /**
     * 能拿來當第二個平台或雙格式那一路的目的地：已設定好的，或是每場換金鑰的平台（第 3 步會請使用者貼這一場的）。
     * 排除已經在計劃裡的。
     */
    fun extraCandidates(
        saved: List<LiveDestination>,
        exclude: Set<String>,
        ready: (LiveDestination) -> Boolean,
        platform: (String) -> PlatformEntry?,
    ): List<LiveDestination> = saved.filter { d ->
        d.id !in exclude && (ready(d) || platform(d.platformId)?.keyChangesEachStream == true)
    }

    /**
     * 切換第二個平台：同時只能有一個（同播上限是兩個平台，docs/28 §9.2）。
     * @return 新的第二個平台；關掉或選到主平台時為 null
     */
    fun toggleSecond(mainId: String?, current: String?, id: String, on: Boolean): String? = when {
        id == mainId -> current
        on -> id
        current == id -> null
        else -> current
    }

    /** 雙格式那一路不能跟主畫布的目的地重複（引擎也會擋，但畫面上要看得出來）。 */
    fun effectiveDual(dualId: String?, mainIds: Collection<String>): String? = dualId?.takeIf { it !in mainIds }

    /** 實際要推幾路（每一路都吃一份上行）。 */
    fun outputCount(mainIds: Collection<String>, dualId: String?): Int =
        mainIds.distinct().size + if (effectiveDual(dualId, mainIds) != null) 1 else 0

    /** Kick 的 Partner 同播分潤會減半（docs/28 §6.4）：計劃裡有 Kick 又不只一路時提醒。 */
    fun kickSimulcastWarning(platformIds: Collection<String>, outputs: Int): Boolean =
        outputs > 1 && KICK in platformIds

    /**
     * Twitch 的同播規範不讓畫面上出現其他平台的聊天（docs/28 §6.4）：計劃裡有 Twitch 又有別的平台時，
     * 畫進直播的聊天疊加只會是 Twitch 的。聊天室總管照這條在畫，這裡只決定要不要跟使用者講。
     */
    fun overlayTwitchOnly(platformIds: Collection<String>): Boolean {
        val distinct = platformIds.toSet()
        return TWITCH in distinct && distinct.size > 1
    }

    /**
     * 上行夠不夠推 [outputs] 路（docs/28 §5.3 同播與雙格式）。開播前檢查只看單一路的碼率，
     * 兩路時每一路都要一份，這裡補算：每路的影音碼率乘上同一個餘裕。量不到上行時不下結論。
     */
    fun uplinkShortForOutputs(uplinkKbps: Int?, perOutputKbps: Int, outputs: Int): Boolean {
        if (uplinkKbps == null || uplinkKbps <= 0 || outputs < 2) return false
        val need = (perOutputKbps + AUDIO_KBPS) * outputs * UPLINK_HEADROOM
        return uplinkKbps < need
    }

    /** 雙格式那一路的方向：主畫布的另一個方向。 */
    fun dualOrientation(main: LiveOrientation): LiveOrientation = when (main) {
        LiveOrientation.LANDSCAPE -> LiveOrientation.PORTRAIT
        LiveOrientation.PORTRAIT -> LiveOrientation.LANDSCAPE
    }

    /**
     * 手調碼率的上限：計劃裡每個平台的上限取最小（同一路編碼同時推兩家時，要兩家都收得下）。
     * 沒有平台（只錄影）時用最高檔位的預設值。
     */
    fun bitrateMax(platforms: List<PlatformEntry>): Int =
        platforms.minOfOrNull { it.maxBitrateKbps }?.coerceAtLeast(MIN_MANUAL_KBPS) ?: DEFAULT_MAX_KBPS

    /** 手打的碼率：數字、落在範圍內才收；否則回 null（畫面顯示範圍）。 */
    fun parseBitrate(text: String, max: Int): Int? {
        val value = text.trim().toIntOrNull() ?: return null
        return value.takeIf { it in MIN_MANUAL_KBPS..max }
    }

    /** 手調碼率的下限：再低畫面就糊到不能看，自適應碼率最低也只降到這附近。 */
    const val MIN_MANUAL_KBPS = 500
    private const val DEFAULT_MAX_KBPS = 8000

    /** 跟引擎的 AAC 碼率與上行餘裕同一組數字（core-live `QualityPlanner`）。 */
    private const val AUDIO_KBPS = 160
    private const val UPLINK_HEADROOM = 1.25f
}
