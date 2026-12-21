package com.dylan.remotepad.review

import android.content.Context
import com.google.android.play.core.review.ReviewManager
import com.google.android.play.core.review.testing.FakeReviewManager

/**
 * debug 包的評分卡來源：FakeReviewManager 不畫 UI、一律回成功，
 * 讓 adb 直裝的包也能走完 request → launch → complete 並在 logcat（tag `Review`）看到。
 * 真的卡片只有從 Play 安裝的 release 包會出現（內部測試軌）。
 */
internal fun createReviewManager(context: Context): ReviewManager = FakeReviewManager(context)
