package com.dylan.remotepad.feature.hosts.analytics

import com.dylan.remotepad.feature.hosts.wizard.PinReason

import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.session.PsnRegistFailure
import com.dylan.remotepad.feature.hosts.account.AccountPath
import com.dylan.remotepad.feature.hosts.account.WebFailure
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 精靈、登入與配對的埋點（04 §3.2 第 5 週接 corekit）。
 * 事件不含 Account ID、IP、主機名稱（04 §5.4）。
 */
interface HostsAnalytics {
    /** 進入精靈第 [step] 步；歡迎頁為 0。 */
    fun wizardStep(step: Int)

    /** 某一步的結果；[reason] 為失敗原因的英文代碼。 */
    fun wizardResult(step: Int, ok: Boolean, reason: String?)

    /**
     * Account ID 取得結果（docs/16 §1.2）。
     *
     * @param path `AccountPath.key`：embedded／browser／account_id／online_id。
     * @param result [LoginResults] 的其中一個值；白屏診斷靠的就是 `web_error`、`blank`
     *   與 `http_<code>` 三者的比例（docs/16 §2）。
     */
    fun loginResult(path: String, result: String)

    fun pairResult(ok: Boolean, reason: String?)

    /**
     * 免 PIN 註冊的結果（docs/16 §5「Analytics」）。
     *
     * 這條路徑在真機上失敗的原因彼此差很多（對稱 NAT、非主要主機的 PS4、主機沒開遠端遊玩），
     * 而每一種的修法都不一樣。沒有這個事件的話，線上只看得到「有多少人最後是用 PIN 配對的」，
     * 看不出來他們是**沒得選**還是**免 PIN 失敗了**。
     *
     * @param result [RegistResults] 的其中一個值。
     * @param source [RegistSources]：精靈新增，或主機管理進來的重新配對。
     */
    fun psnRegist(result: String, source: String)

    /**
     * 註冊步上使用者選了哪一種方式（兩種都能走時才會問，[com.dylan.remotepad.feature.hosts.wizard.RegisterChoices]）。
     *
     * 用來回頭看「建議」準不準：選了沒被建議的那一條的比例高，就是建議規則要改。
     *
     * @param method [RegisterMethods]。
     * @param recommended 選的是不是畫面上標了「建議」的那一條。
     * @param source [RegistSources]。
     */
    fun registerMethod(method: String, recommended: Boolean, source: String)
}

/**
 * 經 [AppAnalytics] 上報到 corekit，所以統計開關關掉時一樣不送（04 §5.4）。
 *
 * [AppAnalytics] 每個事件只帶一個值，多個維度用 `:` 串起來，與 `remote_connect` 的 `fail:<原因>` 同一個寫法。
 * 串進去的全是程式碼裡的常數或 enum 名（步驟序號、[LoginResults]、[RegistResults]、路徑 key），
 * 沒有任何使用者輸入，因此不會帶出 Account ID、IP 或主機名稱（隱私政策 §4）。
 */
@Singleton
class CorekitHostsAnalytics @Inject constructor(
    private val analytics: AppAnalytics,
) : HostsAnalytics {
    override fun wizardStep(step: Int) =
        analytics.log(AnalyticsEvents.WIZARD_STEP, step.toString())

    override fun wizardResult(step: Int, ok: Boolean, reason: String?) =
        analytics.log(AnalyticsEvents.WIZARD_RESULT, "$step:" + outcome(ok, reason))

    override fun loginResult(path: String, result: String) =
        analytics.log(AnalyticsEvents.LOGIN_RESULT, "$path:$result")

    override fun pairResult(ok: Boolean, reason: String?) =
        analytics.log(AnalyticsEvents.PAIR_RESULT, outcome(ok, reason))

    override fun psnRegist(result: String, source: String) =
        analytics.log(AnalyticsEvents.PSN_REGIST, "$source:$result")

    override fun registerMethod(method: String, recommended: Boolean, source: String) =
        analytics.log(
            AnalyticsEvents.REGISTER_METHOD,
            "$source:$method:" + if (recommended) "recommended" else "other",
        )

    private fun outcome(ok: Boolean, reason: String?): String =
        if (ok) "ok" else "fail:" + (reason ?: "unknown")
}

/** 單測與沒有統計後端時用的空實作。 */
@Singleton
class NoOpHostsAnalytics @Inject constructor() : HostsAnalytics {
    override fun wizardStep(step: Int) = Unit
    override fun wizardResult(step: Int, ok: Boolean, reason: String?) = Unit
    override fun loginResult(path: String, result: String) = Unit
    override fun pairResult(ok: Boolean, reason: String?) = Unit
    override fun psnRegist(result: String, source: String) = Unit
    override fun registerMethod(method: String, recommended: Boolean, source: String) = Unit
}

/**
 * [HostsAnalytics.loginResult] 的 `result` 維度（docs/16 §1.2）。
 *
 * 刻意不是 enum：這些字串會直接進 Analytics 的維度，寫成常數比較不會有人在別處
 * 自己拼一個大小寫不同的版本；`http_<code>` 也不可能窮舉成 enum。
 */
object LoginResults {
    const val OK: String = "ok"

    /** 授權碼過期（使用者在登入頁停太久）。 */
    const val EXPIRED: String = "expired"

    /** 使用者自己退出這條路徑。 */
    const val CANCELLED: String = "cancelled"

    /**
     * 退出時帶上走到哪一個階段（docs/38 B4）：`cancelled:<stage>`，stage 是
     * [WizardRules.loginStageOf] 的回傳值；null 時照舊是 [CANCELLED]。
     *
     * 只有內嵌登入會帶：其他路徑沒有 WebView，沒有階段可言，報表上維持原本的 `cancelled`。
     */
    fun cancelled(stage: String?): String = if (stage.isNullOrBlank()) CANCELLED else "$CANCELLED:$stage"

    /** 手打 Account ID 格式不對（docs/38 B1）；以前混在 [WEB_ERROR] 裡，看起來像登入頁壞了。 */
    const val FORMAT: String = "format"

    /** 登入頁載不起來，且不是下面兩種可細分的情況。 */
    const val WEB_ERROR: String = "web_error"

    /** 登入頁載完了卻是一片空白（docs/16 §2.1 的主症狀）。 */
    const val BLANK: String = "blank"

    /** 主框架回了 4xx／5xx。 */
    fun http(code: Int): String = "http_$code"

    /** 由網頁失敗原因換成維度值。 */
    fun of(failure: WebFailure): String = when (failure) {
        is WebFailure.Http -> http(failure.code)
        WebFailure.Blank -> BLANK
        WebFailure.Ssl, WebFailure.Network, WebFailure.RendererGone -> WEB_ERROR
    }

    /** Online ID 查詢：服務那一側失敗（HTTP 狀態碼不對、回應解析不了，27 A2）。 */
    const val SERVICE: String = "service"

    /** Online ID 查詢：服務正常回應，但查無此人。 */
    const val NOT_FOUND: String = "not_found"

    /** Online ID 查詢：連不上服務。 */
    const val NETWORK: String = "network"

    /** 由 [com.dylan.remotepad.feature.hosts.account.AccountLinkResult.Failure] 的 reason 換成維度值。 */
    fun ofReason(reason: String): String =
        if (reason == EXPIRED) EXPIRED else WEB_ERROR

    /**
     * 同上，但看路徑（27 A2）：Online ID 的失敗拆成 [SERVICE]、[NOT_FOUND]、[NETWORK]。
     *
     * 以前全部歸成 `web_error`，21 天 329 人試過、0 人成功，事件上卻分不出是服務掛了還是打錯 ID。
     * 其他路徑照舊走 [ofReason]，既有的維度值一個都不動（線上報表還在用）。
     * Online ID 查詢不會有 `expired`；認不得的 reason 歸 [SERVICE]，那邊不會是使用者輸入的問題。
     *
     * 唯一的例外是手打 Account ID 的格式錯（docs/38 B1）：那是使用者輸入的問題，報成 `web_error`
     * 會被當成登入頁故障，改成 [FORMAT]。
     */
    fun ofReason(reason: String, path: AccountPath): String {
        if (path == AccountPath.ACCOUNT_ID && reason == WizardRules.ACCOUNT_ID_FORMAT_REASON) return FORMAT
        if (path != AccountPath.ONLINE_ID) return ofReason(reason)
        return when (reason) {
            WizardRules.NETWORK_REASON -> NETWORK
            WizardRules.NOT_FOUND_REASON -> NOT_FOUND
            WizardRules.EXPIRED_REASON -> EXPIRED
            else -> SERVICE
        }
    }
}

/**
 * [HostsAnalytics.psnRegist] 的 `result` 維度（docs/16 §5）。
 *
 * 與 [LoginResults] 同一個理由寫成常數而不是 enum：這些字串直接進 Analytics 的維度，
 * 在別處自己拼一個大小寫不同的版本就會分裂成兩個維度值。
 */
object RegistResults {
    const val OK: String = "ok"

    /** 使用者自己取消了進行中的免 PIN 註冊。 */
    const val CANCELLED: String = "cancelled"

    /** 失敗原因就是 [PsnRegistFailure] 的名字轉小寫。 */
    fun of(failure: PsnRegistFailure): String = failure.name.lowercase()

    /** 沒有嘗試免 PIN、直接落到 PIN 表單：`skipped_` 加上原因，例如 `skipped_not_on_account`。 */
    fun skipped(reason: PinReason): String = "skipped_" + reason.name.lowercase()
}

/** [HostsAnalytics.registerMethod] 的 `method` 維度。 */
object RegisterMethods {
    /** 主機畫面上的 8 位配對碼。 */
    const val PIN: String = "pin"

    /** 免配對碼，透過 PSN 帳號。 */
    const val PSN: String = "psn"
}

/** [HostsAnalytics.psnRegist] 的 `source` 維度（docs/16 §5）。 */
object RegistSources {
    /** 精靈的新增主機流程。 */
    const val WIZARD: String = "wizard"

    /** 主機管理 → 重新配對。 */
    const val REPAIR: String = "repair"
}

@Module
@InstallIn(SingletonComponent::class)
abstract class HostsAnalyticsModule {
    @Binds
    abstract fun bindHostsAnalytics(impl: CorekitHostsAnalytics): HostsAnalytics
}
