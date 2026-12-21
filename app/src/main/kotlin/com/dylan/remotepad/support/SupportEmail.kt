package com.dylan.remotepad.support

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.dylan.remotepad.R

/**
 * 反饋郵件出口（01 §4.9，依 android-feedback-email skill）。
 *
 * 契約（FAQ 頁尾、關於頁、連線醫生頁共用，不得改簽名）：
 * - [send]：以 ACTION_SENDTO 開郵件 App；主旨與內文同時寫進 mailto query 與 extras（Gmail 只認前者）。
 *   沒有郵件 App 時 toast `error_no_app_to_handle`，回傳 false。
 * - [sendOrCopy]：同上，但沒有郵件 App 時把 [fallbackText] 複製到剪貼簿並 toast `feedback_diagnostics_copied`。
 * - 收件人取 `R.string.support_email`；為空白時呼叫端不應顯示入口（[isAvailable]）。
 *
 * ## 為什麼主旨與內文要放兩份
 *
 * Gmail 對 `ACTION_SENDTO` 只認 mailto URI 裡的 query（`?subject=&body=`），`EXTRA_SUBJECT` /
 * `EXTRA_TEXT` 一律忽略——只放 extras 開出來是一封空白信。Outlook、三星郵件等多半認 extras。
 * 兩邊都給、內容一致，誰認哪一邊都拿得到同一份。
 *
 * ## 為什麼用 ACTION_SENDTO 而不是 ACTION_SEND
 *
 * 後者會把圖庫、雲端硬碟、社群 App 全列進選單，使用者要在十幾個圖示裡找郵件；
 * 前者只有郵件客戶端接得住。
 */
object SupportEmail {

    /** 支援信箱還沒定案（04 §1.3）時 `support_email` 是空字串，所有反饋入口整列不顯示。 */
    fun isAvailable(context: Context): Boolean = address(context).isNotBlank()

    /**
     * 寄信；沒有郵件客戶端時 toast `error_no_app_to_handle`。
     *
     * @return true 表示郵件 App 真的開出去了。
     */
    fun send(context: Context, subject: String, body: String): Boolean {
        val address = address(context)
        if (address.isBlank()) return false
        return runCatching { context.startActivity(prepare(context, intent(address, subject, body))) }
            .onFailure { toast(context, R.string.error_no_app_to_handle) }
            .isSuccess
    }

    /**
     * 寄信；寄不出去時把 [fallbackText] 複製到剪貼簿。
     *
     * 給畫面上已經有診斷文字的頁面（連線醫生報告）用：沒有郵件 App 的機器正是最需要
     * 回報相容性的那批，至少讓他把資訊帶走。
     */
    fun sendOrCopy(context: Context, subject: String, body: String, fallbackText: String): Boolean {
        val address = address(context)
        if (address.isBlank()) return false
        return runCatching { context.startActivity(prepare(context, intent(address, subject, body))) }
            .onFailure { copyToClipboard(context, fallbackText) }
            .isSuccess
    }

    /** 複製診斷文字到剪貼簿並 toast；剪貼簿也拿不到時退成「沒有 App 能處理」。 */
    fun copyToClipboard(context: Context, text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            toast(context, R.string.error_no_app_to_handle)
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
        toast(context, R.string.feedback_diagnostics_copied)
    }

    /**
     * [address] **不做** [Uri.encode]：它是我們自己的常數，`@` 編成 `%40` 反而有客戶端解不回來。
     * 主旨與內文要編（空格 `%20`、換行 `%0A`）。用字串拼接而不是 `Uri.Builder`：
     * Builder 走階層式 URI，容易拼成 `mailto://`。
     */
    private fun intent(address: String, subject: String, body: String): Intent {
        val uri = Uri.parse("mailto:$address?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
        return Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
    }

    private fun address(context: Context): String = context.getString(R.string.support_email).trim()

    /**
     * 非 Activity 的 context（Application、Service）呼叫 startActivity 要帶 NEW_TASK，否則拋
     * AndroidRuntimeException；從 Activity 呼叫則**不能**帶，郵件視窗會跑到另一個 task。
     * Compose 的 LocalContext 多半是包了幾層 ContextWrapper 的 Activity，所以沿鏈找。
     */
    private fun prepare(context: Context, intent: Intent): Intent {
        if (context.findActivity() == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun toast(context: Context, resId: Int) {
        Toast.makeText(context, resId, Toast.LENGTH_SHORT).show()
    }

    private const val CLIP_LABEL = "diagnostics"
}
