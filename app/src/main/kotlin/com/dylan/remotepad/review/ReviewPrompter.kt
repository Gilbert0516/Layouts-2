package com.dylan.remotepad.review

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.google.android.gms.tasks.Task
import com.google.android.play.core.review.ReviewException
import com.google.android.play.core.review.ReviewInfo
import com.google.android.play.core.review.ReviewManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 拉起 Play 的半屏評分卡並把漏斗打進統計（01 §4.9）。
 *
 * 這裡不做觸發判定（那是 core-data 的 ReviewPromptRules），也不畫任何 UI：卡片是 Play 自己的，
 * 語言跟著 Play 走，本功能因此沒有新增文案。
 *
 * 刻意用 callback 而不是 review-ktx 的 suspend 版：呼叫點在首頁的 LaunchedEffect 裡，
 * 狀態一翻 coroutine 就被取消，suspend 版會死在第一個掛起點上、卡片永遠不出現，而且沒有錯誤。
 * callback 由 Play 持有，跟 composition 的生死無關。
 *
 * [ReviewManager] 來自 `createReviewManager`：debug 包是 FakeReviewManager（不經 Play 安裝也能走完
 * 流程、看 log），release 包才是真的。FakeReviewManager 只放在 debug sourceSet，混進 main 的話
 * release 會靜默不出卡，漏斗卻看起來完全正常。
 */
@Singleton
class ReviewPrompter @Inject constructor(
    private val analytics: AppAnalytics,
) {

    /**
     * @param promptNumber 這是第幾次請求（1 或 2），只進統計
     * @param onLaunching 即將呼叫 launchReviewFlow 時回呼一次，呼叫端在這裡落盤計次。
     *   拿不到 ReviewInfo（側載、沒有 Play）不計次：一生只有兩次機會，不該燒在根本拉不起卡的機器上
     */
    fun prompt(activity: Activity, promptNumber: Int, onLaunching: () -> Unit) {
        Log.i(TAG, "review: request #$promptNumber")
        report(AnalyticsEvents.REVIEW_PROMPT_REQUEST, promptNumber)
        // 沒有 Play 服務或 Play 過舊的機器上每一步都可能丟例外；錦上添花的功能最差就是不彈
        runCatching {
            val manager = createReviewManager(activity)
            manager.requestReviewFlow().addOnCompleteListener { request ->
                onRequestComplete(activity, manager, request, promptNumber, onLaunching)
            }
        }.onFailure {
            Log.w(TAG, "review: requestReviewFlow threw", it)
            report(AnalyticsEvents.REVIEW_PROMPT_ERROR, promptNumber, ERROR_CODE_UNKNOWN)
        }
    }

    private fun onRequestComplete(
        activity: Activity,
        manager: ReviewManager,
        request: Task<ReviewInfo>,
        promptNumber: Int,
        onLaunching: () -> Unit,
    ) {
        runCatching {
            if (!request.isSuccessful) {
                val code = request.errorCode()
                Log.w(TAG, "review: no ReviewInfo, code=$code", request.exception)
                report(AnalyticsEvents.REVIEW_PROMPT_ERROR, promptNumber, code)
                return
            }
            // requestReviewFlow 是非同步的，回來時人可能已經走了；這時拉起的卡片會蓋在下一個畫面上
            if (activity.isFinishing || activity.isDestroyed) {
                Log.i(TAG, "review: activity gone, skip")
                return
            }
            // 先落盤再拉卡：卡片一起來首頁就可能離開前台，而 Play 不回報結果，能記的本來就只有「呼叫過」
            onLaunching()
            report(AnalyticsEvents.REVIEW_PROMPT_LAUNCH, promptNumber)
            manager.launchReviewFlow(activity, request.result).addOnCompleteListener { flow ->
                if (flow.isSuccessful) {
                    Log.i(TAG, "review: flow done (Play does not tell whether it was shown)")
                    report(AnalyticsEvents.REVIEW_PROMPT_COMPLETE, promptNumber)
                } else {
                    val code = flow.errorCode()
                    Log.w(TAG, "review: flow failed, code=$code", flow.exception)
                    report(AnalyticsEvents.REVIEW_PROMPT_ERROR, promptNumber, code)
                }
            }
        }.onFailure {
            Log.w(TAG, "review: launchReviewFlow threw", it)
            report(AnalyticsEvents.REVIEW_PROMPT_ERROR, promptNumber, ERROR_CODE_UNKNOWN)
        }
    }

    private fun report(event: String, promptNumber: Int, errorCode: Int? = null) {
        val value = if (errorCode == null) "prompt_$promptNumber" else "prompt_$promptNumber:$errorCode"
        runCatching { analytics.log(event, value) }
    }

    private fun Task<*>.errorCode(): Int =
        (exception as? ReviewException)?.errorCode ?: ERROR_CODE_UNKNOWN

    private companion object {
        const val TAG = "Review"

        /** 不是 ReviewException 時的佔位碼。不能用 -1：那是 Play 的 INTERNAL_ERROR。 */
        const val ERROR_CODE_UNKNOWN = -99
    }
}

/** 從 Compose 的 Context 包裝鏈找出宿主 Activity；預覽等非 Activity 的 Context 回 null。 */
internal fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
