package com.dylan.remotepad.support

import android.content.Context
import android.os.Build
import com.common.corekit.CoreKit
import com.common.corekit.billing.BillingManager
import com.common.corekit.billing.ProManager
import com.dylan.remotepad.BuildConfig
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.SupportPreferences
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.session.AppEdition
import com.dylan.remotepad.core.session.EditionProvider
import com.dylan.remotepad.core.session.PaidEditionRules
import com.dylan.remotepad.core.session.corekit.firstInstallMillis
import com.dylan.remotepad.core.session.corekit.paidEditionUntil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 反饋信首的環境資訊塊（01 §4.9）。欄位名英文原樣、不進多語言；只有「請勿刪除」提示行
 * 與「請在下方描述問題」引導行走字串資源。
 *
 * 契約：呼叫端在 ViewModel 或 rememberCoroutineScope 內 `build()` 後交給 [SupportEmail]。
 * 內容：app 版本（debug 標註）、版本身分、機型 codename 與 model、Android 版本、ROM、locale、
 * 已配對主機的類型與韌體、最近一次連線醫生摘要、Pro 狀態與購買記錄、Billing 狀態。
 *
 * `edition`／`legacy_paid`／`first_install` 三行是 17 D9 的判定依據：客服收到「我買 app 時還是
 * 付費的，升級後被鎖」的信，先看 first_install 是否晚於轉換時刻（重裝過），再對訂單發促銷碼。
 *
 * ## 為什麼欄位不翻譯
 *
 * 這幾行是寫給我們自己看的：翻成十九種語言等於同一份資料在信箱裡長成十九種樣子。
 * 值也用後台認得的原始形態——`Build.DEVICE` codename（Play Console 裝置排除清單認的是它，
 * 不是 model）、連線醫生的 `CheckItem.id`（與報告同一套值）、Play 訂單號 `GPA.xxxx`。
 *
 * ## 不放什麼
 *
 * 不放 Android ID、GAID、PSN 帳號、主機或手機的 IP（04 §5.4）。信是使用者自己寄的，
 * 每一行他都看得到，但別讓他有機會覺得被蒐集。
 */
@Singleton
class SupportDiagnostics @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val hosts: HostRepository,
    private val support: SupportPreferences,
    private val editionProvider: EditionProvider,
    private val remoteConfig: AppRemoteConfig,
) {

    suspend fun build(): String = buildString {
        // 資訊塊放最上面：郵件 App 的游標多半落在既有內文之後，使用者自然接在下面寫。
        // 第一行與塊尾的引導行是給使用者看的，進多語言；其餘欄位維持英文原樣
        appendLine(context.getString(R.string.feedback_body_hint))
        appendLine("app: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})${debugSuffix()}")
        // 版本身分（17 D9）：先知道現在是付費期還是免費期，才讀得懂下面的 Pro 段
        appendLine("edition: ${editionName()}")
        appendLine("device: ${Build.DEVICE} / ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("rom: ${romVersion()}")
        appendLine("locale: ${Locale.getDefault().toLanguageTag()}")
        appendLine("consoles: ${consoles()}")
        appendLine("doctor: ${lastDoctorSummary()}")
        appendLine(proLines())
        appendLine(legacyLines())

        // 塊尾收口，空一行後放引導行，再留空行：游標落在最後，使用者接著引導行往下寫
        appendLine("---")
        appendLine()
        appendLine(context.getString(R.string.feedback_body_prompt))
        append("\n\n")
    }

    private fun editionName(): String = when (editionProvider.edition) {
        AppEdition.PAID -> "paid"
        AppEdition.FREE -> "free"
    }

    /**
     * 安裝時間判定（17 D9）：`legacy_paid` 是「安裝時間早於 `paid_edition_until`」的結果，
     * `first_install` 給客服對「是不是重裝過」。
     */
    private fun legacyLines(): String {
        val firstInstall = firstInstallMillis(context)
        val legacy = PaidEditionRules.isLegacyPaid(firstInstall, paidEditionUntil(remoteConfig))
        return "legacy_paid: ${yesNo(legacy)}\nfirst_install: ${formatDate(firstInstall)}"
    }

    /** debug 包標出來：模擬身份做出來的 Pro 狀態不能當真實購買去查。 */
    private fun debugSuffix(): String = if (BuildConfig.DEBUG) " debug" else ""

    /** 廠商顯示的完整 build 名（例：`AP4A.250105.002`）；少數 ROM 為空時退回 incremental。 */
    private fun romVersion(): String =
        Build.DISPLAY.takeIf { it.isNotBlank() } ?: Build.VERSION.INCREMENTAL.ifBlank { UNKNOWN }

    /**
     * 已配對主機的世代與韌體：`PS5 fw 9.00 "客廳"; PS4 fw 11.02 "臥室"`。
     *
     * 韌體版本決定 Sony 有沒有動過協定，是相容性回報的第一手線索；暱稱是使用者自己取的，
     * 對照時比 host-id 好認。位址與金鑰一律不進信裡（04 §5.4）。
     */
    private suspend fun consoles(): String {
        val stored = runCatching { hosts.observeHosts().first() }.getOrDefault(emptyList())
        if (stored.isEmpty()) return NONE
        return stored.joinToString(separator = "; ", transform = ::describeConsole)
    }

    private fun describeConsole(host: StoredHostSummary): String {
        val generation = if (host.isPs5) "PS5" else "PS4"
        val firmware = host.systemVersion.takeIf { it.isNotBlank() } ?: UNKNOWN
        val nickname = host.nickname.takeIf { it.isNotBlank() }?.let { " \"$it\"" }.orEmpty()
        return "$generation fw $firmware$nickname"
    }

    /** 最近一次連線醫生的摘要，由 feature-doctor 在檢測跑完時落盤；沒跑過就是 none。 */
    private suspend fun lastDoctorSummary(): String =
        runCatching { support.lastDoctorSummary.firstOrNull() }.getOrNull()?.takeIf { it.isNotBlank() } ?: NONE

    /**
     * Pro 狀態與購買記錄（corekit）。
     *
     * 購買記錄由 corekit 在校驗到 PURCHASED 時落盤，退款收回後仍留著——「曾經買過、現在被
     * 收回」對客服比「沒記錄」有用，所以未解鎖但有記錄時特別標出來，而不是寫成 `pro: yes`。
     * corekit 尚未 init（公開快照建置、初始化失敗）時整段退成 unknown，不能讓反饋信寄不出去。
     */
    private fun proLines(): String = runCatching { proLinesOrThrow() }.getOrElse {
        "pro: $UNKNOWN\nbilling: $UNKNOWN"
    }

    private fun proLinesOrThrow(): String = buildString {
        val unlocked = ProManager.isPro(context)
        // release 恆為 IDENTITY_REAL；debug 包切模擬身份時標出來，免得把假 Pro 當真訂單去查
        val identity = ProManager.getDebugIdentity(context)
        val productId = ProManager.getProProductId(context)

        val status = when {
            !CoreKit.getConfig().isBillingEnabled -> "yes (billing disabled)"
            identity != ProManager.IDENTITY_REAL ->
                "${yesNo(unlocked)} (debug identity: ${identityName(identity)})"
            unlocked -> "yes"
            productId != null -> "no (previous purchase revoked)"
            else -> "no"
        }
        appendLine("pro: $status")
        if (productId != null) {
            appendLine("pro_product: $productId")
            // License 測試帳號的購買沒有訂單號，unknown 是正常的；真實購買一定是 GPA. 開頭
            appendLine("pro_order: ${ProManager.getProOrderId(context) ?: UNKNOWN}")
            appendLine("pro_since: ${formatDate(ProManager.getProPurchaseTime(context))}")
        }
        // 「買不了」「看不到價格」類的反饋，第一個要看的就是這行
        append("billing: ${if (BillingManager.getInstance().isReady) "ready" else "not ready"}")
    }

    private fun yesNo(value: Boolean): String = if (value) "yes" else "no"

    private fun identityName(identity: Int): String = when (identity) {
        ProManager.IDENTITY_FREE -> "free"
        ProManager.IDENTITY_PRO -> "pro"
        ProManager.IDENTITY_BILLING_UNAVAILABLE -> "billing_unavailable"
        else -> "real"
    }

    /** 只到日期就夠客服對訂單了；時區用裝置本地的，不另標。 */
    private fun formatDate(epochMillis: Long): String {
        if (epochMillis <= 0L) return UNKNOWN
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochMillis))
    }

    private companion object {
        const val UNKNOWN = "unknown"
        const val NONE = "none"
    }
}
