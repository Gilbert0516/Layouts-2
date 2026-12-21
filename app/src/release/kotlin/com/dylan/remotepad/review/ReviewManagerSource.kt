package com.dylan.remotepad.review

import android.content.Context
import com.google.android.play.core.review.ReviewManager
import com.google.android.play.core.review.ReviewManagerFactory

/** release 包的評分卡來源：真正的 Play In-App Review。debug 版見 src/debug 同名檔。 */
internal fun createReviewManager(context: Context): ReviewManager = ReviewManagerFactory.create(context)
