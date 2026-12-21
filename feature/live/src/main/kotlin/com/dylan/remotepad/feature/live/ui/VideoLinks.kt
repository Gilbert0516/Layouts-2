package com.dylan.remotepad.feature.live.ui

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 打開與分享錄好的影片（總結頁的錄影、精彩回放存下的片段）。
 * 只吃 MediaStore 的 content URI（錄影器在 Android 10 起直接寫進 `Movies/Relaypad`，引擎把 URI 交出來，
 * 不必再用檔名去查）：app 專屬目錄裡的檔案沒有 FileProvider 路徑可以分享出去。
 */
internal fun Context.openVideo(uri: Uri) {
    runCatching {
        startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, VIDEO_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

internal fun Context.shareVideo(uri: Uri) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(VIDEO_MIME)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private const val VIDEO_MIME = "video/mp4"
