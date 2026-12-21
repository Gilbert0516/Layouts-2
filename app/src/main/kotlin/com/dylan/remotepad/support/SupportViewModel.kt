package com.dylan.remotepad.support

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.session.AppEdition
import com.dylan.remotepad.core.session.EditionProvider
import com.dylan.remotepad.pro.ProAccess
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 反饋郵件的共用入口（01 §4.9）。關於頁、連線醫生頁、FAQ 頁尾都經過它。
 *
 * 內文一定在點擊當下才組：放在 composable 本體只會在該次組合求值一次，買完 Pro 或剛跑完
 * 連線醫生回來，信裡帶的還是舊資料。[SupportDiagnostics.build] 要讀 DataStore 與資料庫，
 * 是 suspend，所以統一在 [viewModelScope] 裡跑。
 */
@HiltViewModel
class SupportViewModel @Inject constructor(
    private val diagnostics: SupportDiagnostics,
    editionProvider: EditionProvider,
    proAccess: ProAccess,
) : ViewModel() {

    /**
     * 付費下載期（17 D9）：關於頁的 FAQ 列副標要用去掉「and Pro」的那一條。
     *
     * 關於頁本來就注入了本類，不為一個布林值再多開一個 ViewModel。
     */
    val paidEdition: Boolean = editionProvider.edition == AppEdition.PAID

    /**
     * 免費版而且現在有功能在賣（17 D10）。false 時關於頁的 FAQ 列副標同樣用去掉「and Pro」的那一條：
     * 既有功能全部免費後 FAQ 也沒有 Pro 購買區。付費版必為 false。
     */
    val proOffered: Boolean = !paidEdition && proAccess.sellsAnything

    /** 一般入口：寄不出去只 toast。 */
    fun send(context: Context, subject: String) {
        viewModelScope.launch { SupportEmail.send(context, subject, diagnostics.build()) }
    }

    /** 畫面上已經有診斷文字的入口（連線醫生報告）：寄不出去退到複製剪貼簿。 */
    fun sendOrCopy(context: Context, subject: String, fallbackText: String) {
        viewModelScope.launch {
            SupportEmail.sendOrCopy(context, subject, diagnostics.build(), fallbackText)
        }
    }
}

/**
 * 給 feature module 用的「寄信給我們」回呼（04 §2.2：feature 不依賴 app，由 app 接線）。
 *
 * 支援信箱還沒定案時回 null，呼叫端據此整顆按鈕不顯示——一個點下去只會 toast
 * 「沒有 App 能處理」的入口比沒有更傷信任。
 *
 * @param subject 信件主旨，由呼叫頁面決定（同主旨會被 Gmail 串成同一個 thread，方便整理）。
 * @return 傳入頁面上的純文字報告，寄不出去時它會被複製到剪貼簿。
 */
@Composable
fun rememberReportSender(subject: String): ((String) -> Unit)? {
    val context = LocalContext.current
    val viewModel: SupportViewModel = hiltViewModel()
    if (!SupportEmail.isAvailable(context)) return null
    return remember(context, subject, viewModel) {
        { report -> viewModel.sendOrCopy(context, subject, report) }
    }
}
