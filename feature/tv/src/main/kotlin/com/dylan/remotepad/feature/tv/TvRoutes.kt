package com.dylan.remotepad.feature.tv

import android.net.Uri
import com.dylan.remotepad.feature.stream.StreamRoutes

/**
 * Android TV 導航圖的路由（M3b，docs/11 §3.2）。導航圖本身由 app 組起來，
 * 因為付費牆、隱私、關於都在 app 模組。
 */
object TvRoutes {
    const val HOME = "tv/home"
    const val PAIRING = "tv/pairing"
    const val SETTINGS = "tv/settings"

    /**
     * 參數名刻意與 [StreamRoutes] 相同：TV 串流頁沿用 `StreamSessionViewModel`，
     * 它從 SavedStateHandle 以這兩個名字讀主機與是否遠端。
     */
    const val STREAM = "tv/stream/{${StreamRoutes.ARG_HOST}}?${StreamRoutes.ARG_REMOTE}={${StreamRoutes.ARG_REMOTE}}"

    /** TV 首版不做遠端連線（docs/11 D3），remote 固定 false。 */
    fun stream(hostId: String): String = "tv/stream/${Uri.encode(hostId)}?${StreamRoutes.ARG_REMOTE}=false"
}
