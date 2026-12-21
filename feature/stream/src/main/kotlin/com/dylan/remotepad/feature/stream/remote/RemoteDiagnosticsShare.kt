package com.dylan.remotepad.feature.stream.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.dylan.remotepad.core.session.RemoteDiagnostics

/**
 * 把最近一次遠端連線的診斷記錄（[RemoteDiagnostics.exportText]，已遮罩）用系統分享面板送出去。
 *
 * 遠端連線頁的失敗畫面與串流頁的結束對話框共用。走 ACTION_SEND 純文字而不是寄信：
 * 大陸使用者回報多半走微信、QQ 或論壇，讓他自己挑 App。沒有可接的 App 時安靜吞掉。
 */
internal fun shareRemoteDiagnostics(context: Context, chooserTitle: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, DIAGNOSTICS_SUBJECT)
        putExtra(Intent.EXTRA_TEXT, RemoteDiagnostics.exportText())
    }
    val chooser = Intent.createChooser(send, chooserTitle).apply {
        // Compose 的 LocalContext 通常就是 Activity；保險起見，拿到的不是 Activity 時補上 NEW_TASK
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(chooser) }
}

/** 郵件類 App 會拿它當主旨；不翻譯，回報到我們手上時一眼認得出來。 */
private const val DIAGNOSTICS_SUBJECT = "Relaypad remote diagnostics"
