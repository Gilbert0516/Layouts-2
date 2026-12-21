package com.dylan.remotepad.paywall

import android.content.Context

/**
 * corekit 的 PaywallLauncher 落點：付費牆頁面（Compose）就緒後把 [launcher] 指到它，
 * 在那之前只記錄來源不彈頁，避免 ProGate 在頁面還沒接好時崩潰。
 */
object PaywallRouter {
    @Volatile
    var launcher: ((context: Context, source: String) -> Unit)? = null

    @Volatile
    var lastSource: String? = null
        private set

    fun launch(context: Context, source: String) {
        lastSource = source
        launcher?.invoke(context, source)
    }
}
