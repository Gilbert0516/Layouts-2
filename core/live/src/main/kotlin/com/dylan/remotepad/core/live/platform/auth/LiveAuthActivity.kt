package com.dylan.remotepad.core.live.platform.auth

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender
import android.os.Bundle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * YouTube 授權的跳板（docs/28 §6.2）：透明、沒有畫面，只負責把 GMS 的同意畫面（PendingIntent）開起來，
 * 收到結果後交回 [GoogleConsentRelay]，然後自己關掉。
 *
 * 為什麼要一個 Activity：GIS 的 `AuthorizationClient` 要使用者操作時給的是 PendingIntent，只能用
 * `startIntentSenderForResult` 開；連接器在 core-live、沒有 Activity。契約的 [com.dylan.remotepad.core.live.platform.LoginChallenge.Browser]
 * 給的網址是 `<applicationId>.liveauth://youtube/consent`，畫面照平常開網址的方式（ACTION_VIEW，Custom Tabs 也會解析到這裡）
 * 打開它就會進到這個 Activity。
 *
 * 必須 exported：隱式 intent 在 Android 14 之後只會送到 exported 的元件。別的 app 打開它也沒有作用——
 * 沒有待開的同意畫面就直接關掉，有的話開的也是我們自己的授權頁，結果只回到本 app。
 *
 * 用 framework 的 Activity 而不是 ComponentActivity：core-live 沒有 androidx.activity 依賴，
 * 這裡也只需要 onActivityResult。
 */
class LiveAuthActivity : Activity() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface RelayEntryPoint {
        fun googleConsentRelay(): GoogleConsentRelay
    }

    private val relay: GoogleConsentRelay by lazy {
        EntryPointAccessors.fromApplication(applicationContext, RelayEntryPoint::class.java).googleConsentRelay()
    }

    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 重建（旋轉、深色模式切換）時同意畫面已經開著，不要再開第二次，等 onActivityResult 就好
        if (savedInstanceState?.getBoolean(STATE_LAUNCHED) == true) {
            launched = true
            return
        }
        val pending = relay.takeLaunch() as? PendingIntent
        if (pending == null) {
            finish()
            return
        }
        try {
            startIntentSenderForResult(pending.intentSender, REQUEST_CONSENT, null, 0, 0, 0)
            launched = true
        } catch (_: IntentSender.SendIntentException) {
            relay.deliver(GoogleAuth.Failed("send_intent"))
            finish()
        } catch (_: RuntimeException) {
            relay.deliver(GoogleAuth.Failed("send_intent"))
            finish()
        }
    }

    override fun onDestroy() {
        // 同意畫面開著時跳板被系統收掉（例如使用者從最近使用把它滑掉）：當成取消，
        // 不然登入頁會一直轉圈。結果已經交過時 deliver 不會覆蓋（CompletableDeferred 只認第一次）
        if (isFinishing && launched) relay.deliver(GoogleAuth.Cancelled)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCHED, launched)
    }

    @Deprecated("framework Activity 的結果回呼；這裡沒有 androidx.activity 可用")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CONSENT) return
        val outcome = if (resultCode == RESULT_OK) {
            GmsGoogleAuthorizer.fromResultIntent(this, data)
        } else {
            GoogleAuth.Cancelled
        }
        relay.deliver(outcome)
        finish()
    }

    companion object {
        private const val REQUEST_CONSENT = 0x4C41
        private const val STATE_LAUNCHED = "launched"

        /** manifest 的 intent-filter：scheme 是 `${applicationId}.liveauth`，host 是 `youtube`。 */
        const val SCHEME_SUFFIX = ".liveauth"
        const val HOST_YOUTUBE = "youtube"

        fun consentUri(packageName: String): String = "$packageName$SCHEME_SUFFIX://$HOST_YOUTUBE/consent"
    }
}
