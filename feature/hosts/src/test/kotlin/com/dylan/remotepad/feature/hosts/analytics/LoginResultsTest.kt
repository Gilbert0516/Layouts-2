package com.dylan.remotepad.feature.hosts.analytics

import com.dylan.remotepad.feature.hosts.account.AccountPath
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import kotlin.test.assertEquals
import org.junit.Test

/** `login_result` 的 result 維度（docs/16 §1.2、27 A2）。 */
class LoginResultsTest {

    /** Online ID 的失敗拆成三種，事件值是 `online_id:service` 這種寫法（path 由呼叫端串）。 */
    @Test
    fun splitsOnlineIdFailures() {
        val path = AccountPath.ONLINE_ID
        assertEquals(LoginResults.SERVICE, LoginResults.ofReason(WizardRules.HTTP_REASON, path))
        assertEquals(LoginResults.SERVICE, LoginResults.ofReason(WizardRules.PARSE_REASON, path))
        assertEquals(LoginResults.NOT_FOUND, LoginResults.ofReason(WizardRules.NOT_FOUND_REASON, path))
        assertEquals(LoginResults.NETWORK, LoginResults.ofReason(WizardRules.NETWORK_REASON, path))
        // 認不得的原因不是使用者輸入的問題，歸到服務
        assertEquals(LoginResults.SERVICE, LoginResults.ofReason("unknown", path))
        assertEquals("service", LoginResults.SERVICE)
        assertEquals("not_found", LoginResults.NOT_FOUND)
        assertEquals("network", LoginResults.NETWORK)
    }

    /** 其他路徑的既有值一個都不動：線上報表還在用 `web_error` 與 `expired`。 */
    @Test
    fun keepsOtherPathsUnchanged() {
        listOf(AccountPath.EMBEDDED, AccountPath.BROWSER, AccountPath.ACCOUNT_ID).forEach { path ->
            assertEquals(LoginResults.EXPIRED, LoginResults.ofReason(WizardRules.EXPIRED_REASON, path))
            listOf(
                WizardRules.HTTP_REASON,
                WizardRules.PARSE_REASON,
                WizardRules.NETWORK_REASON,
                WizardRules.NOT_FOUND_REASON,
                WizardRules.NO_CODE_REASON,
                WizardRules.ACCOUNT_ID_FORMAT_REASON,
            ).forEach { reason ->
                // 手打 Account ID 的格式錯是唯一的例外（docs/38 B1），見 accountIdFormatIsItsOwnValue
                if (path == AccountPath.ACCOUNT_ID && reason == WizardRules.ACCOUNT_ID_FORMAT_REASON) return@forEach
                assertEquals(LoginResults.WEB_ERROR, LoginResults.ofReason(reason, path), "$path $reason")
                assertEquals(LoginResults.ofReason(reason), LoginResults.ofReason(reason, path))
            }
        }
    }

    /** 手打 Account ID 格式不對是輸入問題，不再混進 `web_error`（docs/38 B1）。 */
    @Test
    fun accountIdFormatIsItsOwnValue() {
        assertEquals("format", LoginResults.FORMAT)
        assertEquals(
            LoginResults.FORMAT,
            LoginResults.ofReason(WizardRules.ACCOUNT_ID_FORMAT_REASON, AccountPath.ACCOUNT_ID),
        )
        // 同一個 reason 出現在別的路徑上（理論上不會）照舊
        assertEquals(
            LoginResults.WEB_ERROR,
            LoginResults.ofReason(WizardRules.ACCOUNT_ID_FORMAT_REASON, AccountPath.EMBEDDED),
        )
    }

    /** 內嵌登入取消帶階段（docs/38 B4）；沒有階段時與舊值相同。 */
    @Test
    fun cancelledCarriesTheStage() {
        assertEquals("cancelled", LoginResults.CANCELLED)
        assertEquals("cancelled", LoginResults.cancelled(null))
        assertEquals("cancelled", LoginResults.cancelled(""))
        assertEquals("cancelled:signin", LoginResults.cancelled(WizardRules.LOGIN_STAGE_SIGNIN))
        assertEquals("cancelled:loading", LoginResults.cancelled(WizardRules.loginStageOf(null)))
    }
}
