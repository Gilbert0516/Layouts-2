package com.dylan.remotepad.core.data.review

/**
 * 好評引導判定所需的全部事實（01 §4.9）。由 [com.dylan.remotepad.core.data.prefs.ReviewPreferences] 落盤。
 *
 * @property controllerSessions 上一次請求評分之後，控制器會話成功建立了幾次。請求過就歸零：
 *   第二次要「在第一次之後再用出心得」才問，拿第一次之前累積的次數再問一遍等於沒隔開。
 * @property eligibleProcess 條件是在哪一個行程裡達成的（行程代號）；空字串代表目前沒有達成。
 *   記行程而不是布林值，是為了讓評分卡天然落在**下一次冷啟動**：剛玩完、正在興頭上或剛斷線
 *   心情不好的那一次都不打擾。
 * @property eligibleSource 達成的是哪個條件（`controller`／`stream`），只進統計。
 * @property promptCount 已經呼叫過幾次 launchReviewFlow。Play 不告訴我們卡片有沒有真的出現
 *   （帳號有配額），能記的只有「呼叫過」。
 * @property promptAt 上次呼叫的 epoch millis，冷卻期用。
 */
data class ReviewUsageState(
    val controllerSessions: Int = 0,
    val eligibleProcess: String = "",
    val eligibleSource: String = "",
    val promptCount: Int = 0,
    val promptAt: Long = 0L,
) {
    val eligible: Boolean get() = eligibleProcess.isNotEmpty()
}

/**
 * 好評引導的純規則（不碰 Android，JVM 單測見 ReviewPromptRulesTest）。
 *
 * 三道門缺一不可：
 *  1. **真的用出心得**：單次串流畫面累計滿 [Thresholds.streamMillis]，或控制器會話成功建立滿
 *     [Thresholds.controllerSessions] 次（預設 5 分鐘、2 次，Remote Config 可調，27 C3）；
 *  2. **不是當下，而是下一次冷啟動**：[ReviewUsageState.eligibleProcess] 必須不是目前行程，
 *     而且這個行程裡還沒進過任何會話（剛從串流頁退回首頁時彈，跟當場彈是同一種打擾）；
 *  3. **首頁當下適合**：頁面真的在前台，由首頁自己判斷。
 *
 * 政策紅線：絕不在評分卡之前加「喜歡這個 App 嗎？」之類的前置問句（review gating），
 * 要彈就直接彈 Play 官方卡。
 */
object ReviewPromptRules {

    /**
     * 單次串流畫面累計多久算用出心得的預設值（27 C3）。
     *
     * 首發是 20 分鐘，30 天只有 9 人達標、串流撐過 10 分鐘的只有 4 人；改成 5 分鐘並做成
     * Remote Config `review_stream_minutes`，實際門檻看 [Thresholds]。
     */
    const val STREAM_MILLIS: Long = 5L * 60 * 1000

    /** 控制器會話成功建立幾次算用出心得的預設值（27 C3，首發是 5 次）；遠端值 `review_controller_sessions`。 */
    const val CONTROLLER_SESSIONS: Int = 2

    /** 一生最多呼叫幾次。給 Play 配額沒放行的人第二次機會，但也就兩次（01 §4.9）。 */
    const val MAX_PROMPTS: Int = 2

    /**
     * 兩次呼叫之間至少隔幾天。60 天沿用 android-inapp-review 的建議值：
     * 短了使用者會記得「上個月才問過」，長了第二次機會就沒意義。
     */
    const val COOLDOWN_DAYS: Int = 60

    const val SOURCE_CONTROLLER = "controller"
    const val SOURCE_STREAM = "stream"

    /**
     * 「用出心得」的兩個門檻（27 C3）。由讀取端從 Remote Config 組好傳進來，這裡不碰 SDK。
     *
     * @property streamMillis 單次串流畫面累計多久
     * @property controllerSessions 控制器會話成功建立幾次
     */
    data class Thresholds(
        val streamMillis: Long = STREAM_MILLIS,
        val controllerSessions: Int = CONTROLLER_SESSIONS,
    ) {
        companion object {
            /**
             * 從 Remote Config 的原始值組門檻；不合理的值（≤0）各自退回預設，不讓後台打錯一個數字
             * 就變成「一開串流就達標」或「永遠達不到」。分鐘數另外夾住上限，避免換算毫秒時溢位。
             */
            fun fromRemote(streamMinutes: Long, controllerSessions: Long): Thresholds = Thresholds(
                streamMillis = if (streamMinutes > 0) {
                    streamMinutes.coerceAtMost(MAX_STREAM_MINUTES) * 60_000L
                } else {
                    STREAM_MILLIS
                },
                controllerSessions = if (controllerSessions > 0) {
                    controllerSessions.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                } else {
                    CONTROLLER_SESSIONS
                },
            )

            /** 一天；再長的單次串流門檻沒有意義，只是防溢位。 */
            private const val MAX_STREAM_MINUTES: Long = 24L * 60
        }
    }

    data class Policy(
        /** Remote Config `review_prompt_enabled`；false 時完全不觸發。 */
        val enabled: Boolean = true,
        val maxPrompts: Int = MAX_PROMPTS,
        val cooldownMillis: Long = COOLDOWN_DAYS * 24L * 60 * 60 * 1000,
    )

    /**
     * 控制器會話成功建立一次。滿 [Thresholds.controllerSessions] 次且目前沒有待彈的資格時記下資格。
     *
     * 門檻在記錄當下判：遠端把門檻調低後，已經累積到新門檻的人要在下一次會話才達標，不回溯。
     */
    fun onControllerSession(
        state: ReviewUsageState,
        process: String,
        thresholds: Thresholds = Thresholds(),
    ): ReviewUsageState {
        val counted = state.copy(controllerSessions = state.controllerSessions + 1)
        return if (counted.controllerSessions >= thresholds.controllerSessions) {
            markEligible(counted, process, SOURCE_CONTROLLER)
        } else {
            counted
        }
    }

    /** 單次串流畫面累計達 [Thresholds.streamMillis]；計時由 ReviewPreferences 負責，這裡只記資格。 */
    fun onStreamMilestone(state: ReviewUsageState, process: String): ReviewUsageState =
        markEligible(state, process, SOURCE_STREAM)

    /**
     * 已經呼叫 launchReviewFlow。資格與控制器次數一起清掉，第二次得重新達成。
     */
    fun onPrompted(state: ReviewUsageState, now: Long): ReviewUsageState = state.copy(
        controllerSessions = 0,
        eligibleProcess = "",
        eligibleSource = "",
        promptCount = state.promptCount + 1,
        promptAt = now,
    )

    /**
     * 現在（首頁、冷啟動後）該不該請求評分卡。
     *
     * @param now epoch millis，由呼叫端傳入，單測才能指定時間
     * @param process 目前行程的代號
     * @param sessionUsedThisProcess 這個行程裡是否已經進過控制器或串流會話
     */
    fun shouldPrompt(
        state: ReviewUsageState,
        now: Long,
        process: String,
        sessionUsedThisProcess: Boolean,
        policy: Policy = Policy(),
    ): Boolean {
        // 遠端總開關：配額被打爆或政策變動時一鍵關掉，不必等發版
        if (!policy.enabled) return false
        if (!state.eligible) return false
        // 在這個行程裡才達成的，等下一次冷啟動
        if (state.eligibleProcess == process) return false
        // 剛從會話頁退回首頁：人還在「剛玩完」的情緒裡，這次冷啟動就不問了
        if (sessionUsedThisProcess) return false
        if (state.promptCount >= policy.maxPrompts) return false
        // 冷卻期。時鐘倒退（改系統時間）時差值為負，同樣當作冷卻中——保守的一邊是不彈
        if (state.promptCount > 0 && now - state.promptAt < policy.cooldownMillis) return false
        return true
    }

    /** 已經有資格（還沒彈）或已經用完一生額度時不覆寫，保留最早達成的那一次。 */
    private fun markEligible(state: ReviewUsageState, process: String, source: String): ReviewUsageState {
        if (state.eligible || state.promptCount >= MAX_PROMPTS) return state
        return state.copy(eligibleProcess = process, eligibleSource = source)
    }
}

/**
 * 單次串流「畫面真的在播」的累計時長（純邏輯，時間由呼叫端傳入 elapsedRealtime）。
 *
 * 斷線重連期間暫停、重連成功出畫面後接著累計，不歸零：重連一次就重算整段門檻，
 * 網路稍差的人永遠達不到門檻，偏偏他們撐過來還繼續玩，正是最有心得的一群。
 * 非執行緒安全，由持有者自己同步。
 */
class StreamPlayClock {
    private var accumulated = 0L
    private var runningSince = -1L

    val running: Boolean get() = runningSince >= 0

    /** 畫面出現；已在計時就忽略。 */
    fun resume(now: Long) {
        if (runningSince < 0) runningSince = now
    }

    /** 畫面沒了（重連中、會話結束）；沒在計時就忽略。 */
    fun pause(now: Long) {
        if (runningSince < 0) return
        // elapsedRealtime 不會倒退，保險起見仍夾在 0 以上
        accumulated += (now - runningSince).coerceAtLeast(0L)
        runningSince = -1L
    }

    fun elapsed(now: Long): Long =
        accumulated + if (runningSince >= 0) (now - runningSince).coerceAtLeast(0L) else 0L

    fun reset() {
        accumulated = 0L
        runningSince = -1L
    }
}
