package com.dylan.remotepad.core.data.prefs

import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.di.IoDispatcher
import com.dylan.remotepad.core.data.review.ReviewPromptRules
import com.dylan.remotepad.core.data.review.ReviewUsageState
import com.dylan.remotepad.core.data.review.StreamPlayClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 好評引導的使用量記錄與狀態（01 §4.9）。判定規則在 [ReviewPromptRules]。
 *
 * 會話頁只呼叫 `on*` 系列：它們不掛起、不丟例外，也不需要會話頁知道門檻是多少。
 * 門檻（單次串流分鐘數、手柄會話次數）在這裡從 Remote Config 讀（27 C3），真正請求評分卡的只有首頁。
 */
interface ReviewPreferences {
    val state: Flow<ReviewUsageState>

    /** 目前行程的代號；條件在哪個行程達成就記哪個，下一次冷啟動才輪得到。 */
    val processToken: String

    /** 這個行程裡是否已經進過控制器或串流會話。 */
    val sessionUsedThisProcess: Boolean

    /** 控制器會話成功建立（同一頁內自動重連不要重複呼叫）。 */
    fun onControllerSessionEstablished()

    /** 串流畫面真的出現（首幀或重連後的首幀）。 */
    fun onStreamFrameVisible()

    /** 串流畫面沒了（開始重連）；累計時長保留。 */
    fun onStreamFrameLost()

    /** 串流會話結束；累計時長歸零，下一次會話重新算。 */
    fun onStreamSessionEnded()

    /** 首頁在一個行程裡只試一次；回 true 代表這次輪到呼叫端。 */
    fun claimPromptAttempt(): Boolean

    /** 已經呼叫 launchReviewFlow。在自己的 scope 裡落盤，不受呼叫端頁面生死影響。 */
    fun markPrompted(now: Long = System.currentTimeMillis())
}

@Singleton
class ReviewPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
    private val analytics: AppAnalytics,
    private val remoteConfig: AppRemoteConfig,
    @param:IoDispatcher io: CoroutineDispatcher,
) : ReviewPreferences {

    /**
     * 自己的 scope：串流門檻的計時要跨過會話頁的 ViewModel（畫中畫、切背景時頁面還活著，
     * 但落盤不該跟著頁面一起被取消）。
     */
    private val scope = CoroutineScope(SupervisorJob() + io)

    // Singleton 在一個行程裡只建一次，所以隨機值就等於「這一次冷啟動」
    override val processToken: String = UUID.randomUUID().toString()

    @Volatile
    private var used = false
    override val sessionUsedThisProcess: Boolean get() = used

    private val promptClaimed = AtomicBoolean(false)

    private val lock = Any()
    private val clock = StreamPlayClock()
    private var milestoneRecorded = false
    private var milestoneJob: Job? = null

    /** 這一次串流會話用的門檻；畫面出現時讀一次，會話結束補記時用同一個值，中途改遠端值不會前後不一。 */
    private var streamMillis = ReviewPromptRules.STREAM_MILLIS

    /**
     * 門檻的遠端值（27 C3，`review_stream_minutes`／`review_controller_sessions`）。每次用到才讀：
     * Remote Config 在行程啟動後才 activate，Singleton 建構時讀到的可能還是預設值。
     * 讀失敗或值不合理（≤0）時退回預設，規則在 [ReviewPromptRules.Thresholds.fromRemote]。
     */
    private fun thresholds(): ReviewPromptRules.Thresholds = runCatching {
        ReviewPromptRules.Thresholds.fromRemote(
            streamMinutes = remoteConfig.long(
                RemoteConfigKeys.REVIEW_STREAM_MINUTES,
                RemoteConfigKeys.REVIEW_STREAM_MINUTES_DEFAULT,
            ),
            controllerSessions = remoteConfig.long(
                RemoteConfigKeys.REVIEW_CONTROLLER_SESSIONS,
                RemoteConfigKeys.REVIEW_CONTROLLER_SESSIONS_DEFAULT,
            ),
        )
    }.getOrDefault(ReviewPromptRules.Thresholds())

    override val state: Flow<ReviewUsageState> =
        store.data.map { it.toReviewState() }.distinctUntilChanged()

    override fun onControllerSessionEstablished() {
        used = true
        val required = thresholds()
        scope.launch { update { ReviewPromptRules.onControllerSession(it, processToken, required) } }
    }

    override fun onStreamFrameVisible() {
        used = true
        synchronized(lock) {
            if (milestoneRecorded || clock.running) return
            val now = SystemClock.elapsedRealtime()
            // 會話的第一幀才讀門檻；重連後的首幀沿用，同一次會話只有一個門檻
            if (clock.elapsed(now) == 0L) streamMillis = thresholds().streamMillis
            clock.resume(now)
            // 用一個延遲任務在達標那一刻記一次，而不是每秒寫盤；畫面中斷就取消，重新出現再排
            val remaining = (streamMillis - clock.elapsed(now)).coerceAtLeast(0L)
            milestoneJob?.cancel()
            milestoneJob = scope.launch {
                delay(remaining)
                recordStreamMilestone()
            }
        }
    }

    override fun onStreamFrameLost() {
        synchronized(lock) {
            clock.pause(SystemClock.elapsedRealtime())
            milestoneJob?.cancel()
            milestoneJob = null
        }
    }

    override fun onStreamSessionEnded() {
        val reached: Boolean
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            clock.pause(now)
            milestoneJob?.cancel()
            milestoneJob = null
            // 延遲任務被取消的瞬間剛好到點時由這裡補記
            reached = !milestoneRecorded && clock.elapsed(now) >= streamMillis
            clock.reset()
            milestoneRecorded = false
        }
        if (reached) scope.launch { update { ReviewPromptRules.onStreamMilestone(it, processToken) } }
    }

    override fun claimPromptAttempt(): Boolean = promptClaimed.compareAndSet(false, true)

    override fun markPrompted(now: Long) {
        scope.launch { update { ReviewPromptRules.onPrompted(it, now) } }
    }

    private suspend fun recordStreamMilestone() {
        synchronized(lock) {
            if (milestoneRecorded) return
            milestoneRecorded = true
        }
        update { ReviewPromptRules.onStreamMilestone(it, processToken) }
    }

    /** 在交易內讀改寫：行程剛起來時記憶體裡沒有可信的舊值，拿預設值 +1 會把累積次數抹掉。 */
    private suspend fun update(transform: (ReviewUsageState) -> ReviewUsageState) {
        var becameEligible: ReviewUsageState? = null
        runCatching {
            store.edit { prefs ->
                val before = prefs.toReviewState()
                val after = transform(before)
                if (after != before) prefs.write(after)
                becameEligible = after.takeIf { !before.eligible && it.eligible }
            }
        }
        // 只帶條件來源，不含主機或帳號資訊（02 §8）
        becameEligible?.let { analytics.log(AnalyticsEvents.REVIEW_PROMPT_ELIGIBLE, it.eligibleSource) }
    }

    private fun Preferences.toReviewState() = ReviewUsageState(
        controllerSessions = this[PreferenceKeys.REVIEW_CONTROLLER_SESSIONS] ?: 0,
        eligibleProcess = this[PreferenceKeys.REVIEW_ELIGIBLE_PROCESS].orEmpty(),
        eligibleSource = this[PreferenceKeys.REVIEW_ELIGIBLE_SOURCE].orEmpty(),
        promptCount = this[PreferenceKeys.REVIEW_PROMPT_COUNT] ?: 0,
        promptAt = this[PreferenceKeys.REVIEW_PROMPT_AT] ?: 0L,
    )

    private fun MutablePreferences.write(state: ReviewUsageState) {
        this[PreferenceKeys.REVIEW_CONTROLLER_SESSIONS] = state.controllerSessions
        this[PreferenceKeys.REVIEW_ELIGIBLE_PROCESS] = state.eligibleProcess
        this[PreferenceKeys.REVIEW_ELIGIBLE_SOURCE] = state.eligibleSource
        this[PreferenceKeys.REVIEW_PROMPT_COUNT] = state.promptCount
        this[PreferenceKeys.REVIEW_PROMPT_AT] = state.promptAt
    }
}
