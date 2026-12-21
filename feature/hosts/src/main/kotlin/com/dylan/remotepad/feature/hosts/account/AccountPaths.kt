package com.dylan.remotepad.feature.hosts.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.net.psn.PsnAccount
import com.dylan.remotepad.core.net.psn.PsnConstants
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.ChoiceCard
import com.dylan.remotepad.feature.hosts.common.ErrorText
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.common.maskedAccountId
import com.dylan.remotepad.feature.hosts.common.readClipboard
import com.dylan.remotepad.feature.hosts.wizard.AccountIdInputKind
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import java.util.Locale
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 內嵌登入頁載不起來的原因（docs/16 §2.3 第 7 條）。
 *
 * 以前只有一個沒有參數的 `onFailure`，實機上看到的永遠是同一句「登入頁載不起來」，
 * 白屏到底是被擋、是憑證、還是 renderer 掛了完全分不出來。分成五種之後，錯誤文案、
 * 使用者的下一步、埋點的 `result` 維度都從這裡來。
 */
sealed interface WebFailure {
    /** 主框架回了 4xx／5xx；[code] 是 HTTP status。 */
    data class Http(val code: Int) : WebFailure

    /** 憑證有問題。一律不放行——登入頁是要打密碼的地方。 */
    data object Ssl : WebFailure

    /** 頁面載完了，但 body 是空的（最典型的白屏）。 */
    data object Blank : WebFailure

    /** 連不上（含 Custom Tabs 開不起來）。 */
    data object Network : WebFailure

    /** WebView 的 renderer 行程被系統回收。 */
    data object RendererGone : WebFailure
}

/** Account ID 各條路徑的共用狀態（精靈步 2 與帳號頁「新增帳號」都用它）。 */
data class AccountUiState(
    val path: AccountPath? = null,
    val busy: Boolean = false,
    @param:StringRes val errorRes: Int? = null,
    /** 失敗後建議改走其他路徑（01 §4.1）。 */
    val suggestFallback: Boolean = false,
    val pasted: String = "",
    val onlineId: String = "",
    /** 手打的 Account ID（docs/16 §1.2 B1；TV 一直有，手機這次才露出）。 */
    val accountIdInput: String = "",
    val accounts: List<StoredAccountSummary> = emptyList(),
    val selectedAccountId: String? = null,
    /**
     * 使用者剛剛點到的是一個 token 已過期的帳號，被導過來重新登入（實機回饋 二-4）。
     *
     * 只影響提示文字；帶著過期帳號往下走會在配對或連線時才炸，而且錯誤碼看不出原因。
     */
    val relogin: Boolean = false,
    /**
     * 內嵌登入頁的重開次數。
     *
     * WebView 自己不會回到授權網址（過期後停在舊的 redirect 頁上），畫面端拿它當 key
     * 重新 `loadUrl`（實機回饋 二-4）。
     */
    val loginAttempt: Int = 0,
    /** Online ID 那條路是否可用；8.0 以上與第五代主機必須用登入取得的 Account ID（02 §3.2）。 */
    val onlineIdAllowed: Boolean = true,
    /**
     * Online ID 那條路要不要出現（27 A2，Remote Config `online_id_lookup_enabled`）。
     *
     * 與 [onlineIdAllowed] 不同：那個是「這台主機不能用」，卡片留著並說明原因；這個是查詢服務
     * 整個掛了，對誰都不能用，整張卡不畫。預設 false 與 Remote Config 的預設一致，
     * 兩個 ViewModel 建狀態時都要從 `onlineIdLookupEnabled()` 讀一次。
     */
    val onlineIdLookupEnabled: Boolean = false,
    /**
     * 選擇器上展開的是哪一張大卡（docs/16 §1.2）。
     *
     * 放在狀態裡而不是 `remember`：精靈與帳號頁共用同一份狀態，展開狀態由 ViewModel 管，
     * 才不會在旋轉、切分頁、或被導回選擇器時悄悄收起來。
     */
    val pickerGroup: PickerGroup? = null,
    /** 「僅本地設定」裡的進階摺疊（手打 Account ID）有沒有展開。 */
    val advancedExpanded: Boolean = false,
    /**
     * 內嵌登入頁最近一次失敗的原因；null 表示沒失敗過或已清掉。
     *
     * 與 [errorRes] 並存：這一個講的是「網頁載不起來」，[errorRes] 講的是「授權碼換不到 token」，
     * 兩者的下一步不一樣（重載頁面 vs 重新取碼），合成一個欄位就會互相蓋掉。
     */
    val webFailure: WebFailure? = null,
    /**
     * 本機的客戶端裝置識別碼（duid），由 ViewModel 從偏好讀出或首次產生。
     *
     * 授權 URL 必須帶它，而 PSN 只在**授權當下**把它綁進 token，事後補不了（07 §3.3），
     * 所以空字串時不能開登入頁——寧可等一下，也不要拿到一組對遠端連線無效的 token。
     */
    val duid: String = "",
)

/** 各條路徑的操作回呼。 */
class AccountActions(
    val onSelectPath: (AccountPath?) -> Unit,
    /** 展開／收起選擇器上的一張大卡；同一張再點一次收起（傳 null 也是收起）。 */
    val onSelectGroup: (PickerGroup?) -> Unit,
    /** 展開／收起「僅本地設定」裡的進階摺疊。 */
    val onToggleAdvanced: () -> Unit,
    val onCode: (String) -> Unit,
    val onPastedChange: (String) -> Unit,
    val onSubmitPasted: () -> Unit,
    val onOnlineIdChange: (String) -> Unit,
    val onSubmitOnlineId: () -> Unit,
    val onAccountIdChange: (String) -> Unit,
    /** 手打的 Account ID 送出（docs/16 §1.2 B1）。 */
    val onSubmitAccountId: (String) -> Unit,
    val onSelectExisting: (String) -> Unit,
    val onWebFailure: (WebFailure) -> Unit,
    /** 內嵌登入頁重開一次（授權碼過期時的唯一出路，二-4；白屏時的「重試」也走它）。 */
    val onRetryEmbedded: () -> Unit,
    /**
     * 內嵌登入頁開始載入一個網址（含 SPA 內的路由切換，docs/38 B4）。
     *
     * 只交給 ViewModel 分類成階段（`WizardRules.loginStageOf`），網址本身不進埋點也不進 log。
     * 帳號管理頁不需要的話用預設的空實作。
     */
    val onWebStage: (String?) -> Unit = {},
)

/**
 * Account ID 的取得路徑（01 §4.1、05 §9 帳號列、docs/16 §1.2）。
 * 選擇器分兩層：先選「登入 PSN」或「僅本地設定」，再選群組裡的實際路徑。
 */
@Composable
fun AccountPathsContent(
    state: AccountUiState,
    actions: AccountActions,
    modifier: Modifier = Modifier,
    /** 只畫在選擇器（還沒進任何路徑）的最下面；精靈用它放「沒有帳號／沒有主機」的出口（docs/38 B2）。 */
    pickerFooter: (@Composable () -> Unit)? = null,
) {
    when (state.path) {
        AccountPath.EMBEDDED -> if (state.duid.isBlank()) {
            // duid 還沒準備好（第一次產生），先不開登入頁
            LoadingLoginPlaceholder(modifier)
        } else {
            EmbeddedLogin(state, actions, modifier)
        }
        else -> Column(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
        ) {
            when (state.path) {
                null -> {
                    PathPicker(state, actions)
                    pickerFooter?.invoke()
                }
                AccountPath.BROWSER -> BrowserLogin(state, actions)
                AccountPath.ONLINE_ID -> OnlineIdLookup(state, actions)
                AccountPath.ACCOUNT_ID -> AccountIdEntry(state, actions)
                AccountPath.EMBEDDED -> Unit
            }
        }
    }
}

/**
 * duid 第一次產生時的短暫佔位。
 *
 * 正常情況看不到（產生 duid 只是一次 `SecureRandom`）；會出現只有兩種情形：
 * 裝置的 SecureRandom 極慢，或偏好寫入失敗。寧可看到轉圈，也不要拿一組沒帶 duid 的 token
 * 去走完授權——那種 token 要到遠端連線時才會失敗，而且錯誤碼看不出原因。
 */
@Composable
private fun LoadingLoginPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = RemotePadTheme.colors.primary)
    }
}

/**
 * 兩層選擇器（docs/16 §1.2）。
 *
 * 以前是三張平行的卡，使用者要先讀懂三段技術描述才知道差別在哪；現在先問一個他答得出來的
 * 問題——「要不要登入」——再在群組裡排步數最少的在前。既有帳號維持在最上方：已經有帳號的人
 * 根本不該再走一次登入。
 */
@Composable
private fun PathPicker(state: AccountUiState, actions: AccountActions) {
    if (state.accounts.isNotEmpty()) {
        SectionLabel(text = stringResource(R.string.hosts_account_existing))
        // 既有帳號與下面的路徑用同一張卡：清單列（SettingRow）看起來像設定項不像選項，
        // 選中態也不明顯，使用者以為「已存的帳號不能點」（實機回饋 二-8）
        Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
            state.accounts.forEach { account ->
                val selected = account.accountId == state.selectedAccountId
                ChoiceCard(
                    title = account.onlineId.ifBlank { maskedAccountId(account.accountId) },
                    // 帳號頁與精靈共用同一套狀態判斷：過期／要重新登入的帳號在這裡也看得出來
                    description = accountSubtitle(account),
                    selected = selected,
                    tagText = if (selected) stringResource(R.string.hosts_account_in_use) else null,
                    onClick = { actions.onSelectExisting(account.accountId) },
                )
            }
        }
    }

    SectionLabel(text = stringResource(R.string.hosts_account_paths))

    // 錯誤放在兩張大卡上面（27 A2）：Online ID 查詢失敗回到這裡時，「登入 PSN」那張會自動展開，
    // 錯誤字若排在最下面，展開的子卡一多就被推出畫面，使用者看不到為什麼被帶回來
    if (state.errorRes != null) {
        ErrorText(text = stringResource(state.errorRes))
        // 新的 Online ID 服務錯誤自己就講了「改用登入 PSN」，再接一句「試試下面的方式」是重複
        if (state.suggestFallback && state.errorRes != R.string.hosts_account_error_online_id_service) {
            HintText(text = stringResource(R.string.hosts_account_try_other_path))
        }
    }

    PickerGroupCard(
        group = PickerGroup.SIGN_IN,
        title = stringResource(R.string.hosts_account_group_sign_in_title),
        description = stringResource(R.string.hosts_account_group_sign_in_desc),
        // 只有這一群拿得到 token；遠端連線是產品的主線，所以推薦標記固定掛在這裡
        recommended = true,
        state = state,
        actions = actions,
    )
    PickerGroupCard(
        group = PickerGroup.LOCAL,
        title = stringResource(R.string.hosts_account_group_local_title),
        description = stringResource(R.string.hosts_account_group_local_desc),
        recommended = false,
        state = state,
        actions = actions,
    )
}

/** 一張大卡＋（展開時）它底下的子卡。 */
@Composable
private fun PickerGroupCard(
    group: PickerGroup,
    title: String,
    description: String,
    recommended: Boolean,
    state: AccountUiState,
    actions: AccountActions,
) {
    val expanded = state.pickerGroup == group
    ChoiceCard(
        title = title,
        description = description,
        expanded = expanded,
        tagText = if (recommended) stringResource(R.string.hosts_account_recommended) else null,
        // 再點一次收起來：展開後大卡就是這一群的標題，點它應該回到「兩張大卡」的樣子
        onClick = { actions.onSelectGroup(if (expanded) null else group) },
    )
    if (!expanded) return

    val paths = AccountPathAvailability.of(group, state.onlineIdAllowed, state.onlineIdLookupEnabled)
    val recommendedPath = AccountPathAvailability.recommended(state.onlineIdAllowed, state.onlineIdLookupEnabled)
    Column(
        modifier = Modifier.padding(start = RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        paths.forEach { path ->
            // 手打 Account ID 收在「進階」裡：它要人去另一台裝置抄一串 12 字元，
            // 放在同一層會讓「僅本地設定」看起來比實際更麻煩（docs/16 §1.2 B1）
            if (path == AccountPath.ACCOUNT_ID) {
                AdvancedDisclosure(state, actions) { PathCard(path, recommendedPath, state, actions) }
            } else {
                PathCard(path, recommendedPath, state, actions)
            }
        }
    }
}

/** 「進階」摺疊；收起時只有一行可點的標題。 */
@Composable
private fun AdvancedDisclosure(
    state: AccountUiState,
    actions: AccountActions,
    content: @Composable () -> Unit,
) {
    SecondaryButton(
        text = stringResource(
            if (state.advancedExpanded) {
                R.string.hosts_account_advanced_hide
            } else {
                R.string.hosts_account_advanced_show
            },
        ),
        onClick = actions.onToggleAdvanced,
    )
    if (state.advancedExpanded) content()
}

/** 群組裡的一張路徑卡。 */
@Composable
private fun PathCard(
    path: AccountPath,
    recommendedPath: AccountPath?,
    state: AccountUiState,
    actions: AccountActions,
) {
    val enabled = AccountPathAvailability.isEnabled(path, state.onlineIdAllowed)
    ChoiceCard(
        title = stringResource(pathTitleOf(path)),
        description = stringResource(pathDescriptionOf(path)),
        tagText = if (enabled && path == recommendedPath) {
            stringResource(R.string.hosts_account_recommended)
        } else {
            null
        },
        enabled = enabled,
        onClick = { actions.onSelectPath(path) },
    )
    // 灰掉的卡一定要說明為什麼，否則使用者只會一直點它（02 §3.2 的限制不是他能猜到的）
    if (!enabled) HintText(text = stringResource(R.string.hosts_account_online_id_limit))
}

@StringRes
private fun pathTitleOf(path: AccountPath): Int = when (path) {
    AccountPath.EMBEDDED -> R.string.hosts_account_path_embedded_title
    AccountPath.BROWSER -> R.string.hosts_account_path_browser_title
    AccountPath.ACCOUNT_ID -> R.string.hosts_account_path_account_id_title
    AccountPath.ONLINE_ID -> R.string.hosts_account_path_online_id_title
}

@StringRes
private fun pathDescriptionOf(path: AccountPath): Int = when (path) {
    AccountPath.EMBEDDED -> R.string.hosts_account_path_embedded_desc
    AccountPath.BROWSER -> R.string.hosts_account_path_browser_desc
    AccountPath.ACCOUNT_ID -> R.string.hosts_account_path_account_id_desc
    AccountPath.ONLINE_ID -> R.string.hosts_account_path_online_id_desc
}

/**
 * 帳號列的副標：帶出「登入已過期／要重新登入才能遠端連線」的狀態。
 *
 * 與帳號管理頁（AccountsScreen）用同一套判斷，兩處的講法才不會不一致。
 */
@Composable
internal fun accountSubtitle(account: StoredAccountSummary): String {
    val masked = maskedAccountId(account.accountId)
    val expired = WizardRules.isAccountExpired(account)
    // 已經沒有用的 token 不必再喊過期：兩者都是「請重新登入」，重複講只是噪音
    val needsRelogin = !expired && account.hasToken && !account.tokenHasDuid
    return when {
        expired -> stringResource(R.string.hosts_accounts_expired, masked)
        needsRelogin -> stringResource(R.string.hosts_accounts_needs_relogin, masked)
        else -> masked
    }
}

@Composable
private fun EmbeddedLogin(
    state: AccountUiState,
    actions: AccountActions,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        if (state.relogin) {
            HintText(text = stringResource(R.string.hosts_account_relogin_notice))
        }
        HintText(text = stringResource(R.string.hosts_account_login_notice))
        if (state.webFailure != null) {
            WebFailureBlock(state.webFailure, state.busy, actions)
        }
        if (state.errorRes != null) {
            ErrorText(text = stringResource(state.errorRes))
            // 授權碼過期時 WebView 還停在舊的 redirect 頁上，沒有這顆就只能退出整條路徑
            // 重來（實機回饋 二-4）。
            if (state.errorRes == R.string.hosts_account_error_expired) {
                SecondaryButton(
                    text = stringResource(R.string.hosts_account_reopen_login),
                    onClick = actions.onRetryEmbedded,
                    enabled = !state.busy,
                )
            }
            // 「換其他方式」只在真的建議換路徑時才講：過期只要重開登入頁，叫人換方式是誤導
            if (state.suggestFallback) {
                HintText(text = stringResource(R.string.hosts_account_try_other_path))
            }
        }
        if (state.busy) {
            CircularProgressIndicator(color = RemotePadTheme.colors.primary)
        }
        LoginWebView(
            url = PsnConstants.loginUrl(state.duid, requestLocale()),
            attempt = state.loginAttempt,
            onCode = actions.onCode,
            onFailure = actions.onWebFailure,
            onStage = actions.onWebStage,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}

/**
 * 內嵌登入頁失敗時的說明與兩條出路（docs/16 §2.3 第 5、7 條）。
 *
 * 兩顆鈕缺一不可：白屏有一半是暫時的（renderer 被回收、一次 5xx），重載就好；另一半是
 * 這台裝置的 WebView 進不去登入頁，再重載幾次都一樣，那就要有一條真的走得通的路。
 */
@Composable
private fun WebFailureBlock(failure: WebFailure, busy: Boolean, actions: AccountActions) {
    ErrorText(text = webFailureText(failure))
    Row(horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        SecondaryButton(
            text = stringResource(R.string.hosts_account_web_retry),
            onClick = actions.onRetryEmbedded,
            enabled = !busy,
        )
        SecondaryButton(
            text = stringResource(R.string.hosts_account_web_use_browser),
            onClick = { actions.onSelectPath(AccountPath.BROWSER) },
            enabled = !busy,
        )
    }
}

@Composable
private fun webFailureText(failure: WebFailure): String = when (failure) {
    is WebFailure.Http -> stringResource(R.string.hosts_account_web_error_http, failure.code)
    WebFailure.Ssl -> stringResource(R.string.hosts_account_web_error_ssl)
    WebFailure.Blank -> stringResource(R.string.hosts_account_web_error_blank)
    WebFailure.Network -> stringResource(R.string.hosts_account_web_error_network)
    WebFailure.RendererGone -> stringResource(R.string.hosts_account_web_error_renderer)
}

/**
 * 內嵌登入頁；只攔官方 redirect 網址取授權碼，其餘一律交給頁面自己處理。
 *
 * renderer 掛掉時整個 WebView 就是一塊永久白板，沒辦法就地救活，只能整個重建——
 * [key] 加上一個世代計數就是為了這個（docs/16 §2.3 第 4 條）。
 *
 * 設定頁開了 PSN 連線代理時，WebView 要先套上同一組代理才建立、載入（[rememberLoginProxyReady]）；
 * 代理還沒設好之前先轉圈，不能讓第一個請求直連 Sony——大陸網路下那一下就是白屏或逾時。
 */
@Composable
private fun LoginWebView(
    url: String,
    attempt: Int,
    onCode: (String) -> Unit,
    onFailure: (WebFailure) -> Unit,
    onStage: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val proxyReady = rememberLoginProxyReady()
    var generation by remember { mutableIntStateOf(0) }
    if (!proxyReady) {
        LoadingLoginPlaceholder(modifier)
        return
    }
    key(generation) {
        LoginWebViewInstance(
            url = url,
            attempt = attempt,
            onCode = onCode,
            onFailure = onFailure,
            onStage = onStage,
            onRendererGone = { generation++ },
            modifier = modifier,
        )
    }
}

/**
 * 一個 WebView 實例的生命週期。
 *
 * 幾個實機上才會踩到的點：
 * - 預設 WebView 的 UA 有**兩個**身分標記（`; wv` 與 `Version/4.0`），登入頁只要認出一個就
 *   把人擋在不支援的分支；所以 UA 整條重組，並連同 Client Hints 一起改（docs/16 §2.3）。
 * - 登入流程跨網域，第三方 cookie 不開就一直回到登入頁。
 * - 頁面裡點進「忘記密碼」之後，系統返回鍵要先退網頁，不能直接把整步退掉。
 * - 登入頁是 SPA，JS 例外會讓它什麼都不畫；沒有 WebChromeClient 就連 console 都看不到。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebViewInstance(
    url: String,
    attempt: Int,
    onCode: (String) -> Unit,
    onFailure: (WebFailure) -> Unit,
    onStage: (String?) -> Unit,
    onRendererGone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val webView = remember { createLoginWebView(context) }
    var canGoBack by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    // 白頁看門狗的觸發：頁面每載完一次就換一次 tick，LaunchedEffect 也就重跑一次
    var finishTick by remember { mutableIntStateOf(0) }
    var finishedUrl by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = canGoBack) { webView.goBack() }
    // 重開登入頁：WebView 自己不會回到授權網址，要清掉歷史再載一次（二-4）
    LaunchedEffect(attempt) {
        if (attempt > 0) {
            webView.clearHistory()
            webView.loadUrl(url)
            canGoBack = false
        }
    }
    // 白頁看門狗（docs/16 §2.3 第 5 條）：載完了但 body 一個字都沒有，就是使用者看到的那片白
    LaunchedEffect(finishTick) {
        if (finishTick == 0) return@LaunchedEffect
        val target = finishedUrl
        // redirect 頁本來就是空白頁（授權碼在網址列裡），不能算失敗
        if (target != null && PsnAccount.isRedirectUrl(target)) return@LaunchedEffect
        // 登入頁是 SPA：HTML 殼先載完（onPageFinished），內容要等 bundle 跑完才有。慢網路下
        // 1.5 秒還是空的很正常，所以分幾次探，最後一次仍是空才算白屏。
        var lastLength = -1
        for (delayMs in BLANK_WATCHDOG_DELAYS_MS) {
            delay(delayMs)
            val length = suspendCancellableCoroutine<Int> { cont ->
                webView.evaluateJavascript(BLANK_PROBE_JS) { result ->
                    if (cont.isActive) cont.resume(result?.trim()?.toIntOrNull() ?: -1)
                }
            }
            lastLength = length
            if (length > 0) return@LaunchedEffect
        }
        if (lastLength == 0) onFailure(WebFailure.Blank)
    }
    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }
    Column(modifier = modifier) {
        // 進度條只在真的還在載的時候出現；停在 100% 的那條線比沒有還糟
        if (progress in 1 until FULL_PROGRESS) {
            LinearProgressIndicator(
                progress = { progress / FULL_PROGRESS.toFloat() },
                modifier = Modifier.fillMaxWidth(),
                color = RemotePadTheme.colors.primaryBright,
                trackColor = RemotePadTheme.colors.surfaceElevated,
            )
        }
        // WebView 必須以 EXACTLY 量測（2026-09-16 實機查出的白屏真因）：
        // Compose 的 AndroidView 在父層約束 min != max 時送 AT_MOST，Android WebView 會把這當成
        // wrap_content、視口高度改為「內容高度」，此時頁面裡 100vh／100dvh／100% 全部解析成 0；
        // Sony 登入頁的根容器是 height:100vh、下面一串 overflow:hidden，整頁就被裁成一片白。
        // 精靈的 AnimatedContent 與帳號頁的 verticalScroll 都會給非固定約束，這裡一律鎖成固定尺寸。
        val fallbackHeightPx = with(LocalDensity.current) {
            (LocalConfiguration.current.screenHeightDp * WEB_VIEW_FALLBACK_HEIGHT_FRACTION).dp.roundToPx()
        }
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .layout { measurable, constraints ->
                    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else fallbackHeightPx
                    val height = if (constraints.hasBoundedHeight && constraints.maxHeight > 0) {
                        constraints.maxHeight
                    } else {
                        fallbackHeightPx
                    }
                    val placeable = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { placeable.place(0, 0) }
                },
            factory = { webView },
            update = { view ->
                view.webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        progress = newProgress
                    }

                    /**
                     * 登入頁的 console；release 也記。
                     *
                     * 只留訊息、行號與來源檔名：`sourceId` 是完整網址，查詢字串裡可能帶
                     * 一次性的授權參數，log 不該有那種東西（04 §5.4）。
                     */
                    override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                        if (message == null) return false
                        val source = message.sourceId()
                            ?.substringBefore('?')
                            ?.substringAfterLast('/')
                            .orEmpty()
                        Log.w(
                            LOG_TAG,
                            "console ${message.messageLevel()} @$source:${message.lineNumber()} " +
                                message.message(),
                        )
                        return true
                    }

                    /**
                     * 登入頁用 `window.open` 另開的視窗（例如二階段驗證的說明頁）。
                     *
                     * 沒有這一段時 `window.open` 會靜默失敗，畫面上什麼都不會發生——這正是
                     * 「按了沒反應」型白屏的來源之一（docs/16 §2.2 H4）。把新視窗的第一個
                     * 網址接回主 WebView，使用者就不必在兩個 WebView 之間迷路。
                     */
                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: Message?,
                    ): Boolean {
                        val host = view ?: return false
                        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                        val proxy = WebView(host.context)
                        proxy.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                proxyView: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val target = request?.url?.toString()
                                // 不要在 proxy 自己的回呼裡 destroy 它；排到主 WebView 的佇列上做
                                host.post {
                                    if (target != null) host.loadUrl(target)
                                    proxy.destroy()
                                }
                                return true
                            }
                        }
                        transport.webView = proxy
                        resultMsg.sendToTarget()
                        return true
                    }
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean = handle(request?.url?.toString())

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        // 取消時要知道人走到哪一頁（docs/38 B4）；網址只交給 ViewModel 分類，不記下來
                        onStage(url)
                        if (!handle(url)) super.onPageStarted(view, url, favicon)
                        canGoBack = view?.canGoBack() == true
                    }

                    /**
                     * Sony 登入頁是 SPA：帳號、密碼、二階段驗證之間是前端路由切換（pushState／hash），
                     * 不會再觸發 onPageStarted，只有這裡收得到（docs/38 B4）。
                     */
                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        onStage(url)
                    }

                    override fun onPageCommitVisible(view: WebView?, url: String?) {
                        super.onPageCommitVisible(view, url)
                        view?.visibility = View.VISIBLE
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.visibility = View.VISIBLE
                        canGoBack = view?.canGoBack() == true
                        finishedUrl = url
                        finishTick++
                    }

                    /** 只有主框架載不起來才算失敗；頁面裡的資源掛掉不影響登入。 */
                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        super.onReceivedError(view, request, error)
                        if (request?.isForMainFrame == true) {
                            view?.visibility = View.VISIBLE
                            onFailure(WebFailure.Network)
                        }
                    }

                    /**
                     * 主框架回 4xx／5xx（docs/16 §2.2 H3）。
                     *
                     * 這種回應常常 body 是空的，畫出來就是一片白而且零提示；接上之後至少
                     * 使用者看得到 status code，埋點也分得出 `http_403` 和真的白屏。
                     */
                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                    ) {
                        super.onReceivedHttpError(view, request, errorResponse)
                        val code = errorResponse?.statusCode ?: return
                        if (request?.isForMainFrame == true && code >= HTTP_ERROR_FLOOR) {
                            onFailure(WebFailure.Http(code))
                        }
                    }

                    /** 憑證有問題一律不放行：這是要打 PSN 密碼的頁面，沒有「先將就」這個選項。 */
                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?,
                    ) {
                        handler?.cancel()
                        // 子資源（圖片、追蹤腳本）的憑證問題只擋掉那一個請求，不把整頁判成失敗；
                        // 只有主框架本身的憑證有問題才需要使用者換路徑
                        val failingUrl = error?.url
                        val mainUrl = view?.url
                        if (failingUrl == null || mainUrl == null || failingUrl == mainUrl) {
                            onFailure(WebFailure.Ssl)
                        } else {
                            Log.w(LOG_TAG, "ssl error on subresource ignored: ${failingUrl.substringBefore('?')}")
                        }
                    }

                    /**
                     * renderer 行程沒了（低記憶體、或 WebView 套件正在更新）。
                     *
                     * 回傳 true 是必須的：回 false 系統會連同我們的行程一起殺掉，使用者看到的
                     * 是 app 閃退而不是一個可以重試的錯誤。舊的 view 已經是塊白板，交給外層重建。
                     */
                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        Log.w(LOG_TAG, "renderer gone, crashed=${detail?.didCrash()}")
                        onFailure(WebFailure.RendererGone)
                        onRendererGone()
                        return true
                    }

                    private fun handle(target: String?): Boolean {
                        if (target == null || !PsnAccount.isRedirectUrl(target)) return false
                        val code = PsnAccount.extractCode(target)
                        // 回到 redirect 頁卻沒有授權碼（通常網址上是 error=…）：對使用者而言
                        // 和白屏一樣是「走完了什麼都沒拿到」，歸在 Blank 底下一起看比例
                        if (code == null) onFailure(WebFailure.Blank) else onCode(code)
                        return true
                    }
                }
                if (view.url == null) view.loadUrl(url)
            },
        )
    }
}

/**
 * 建一個「看起來就是 Chrome」的 WebView（docs/16 §2.3 第 1、2、3、6 條）。
 *
 * UA 與 Client Hints 要一起改：只改 UA 字串沒有用，Chromium 另外會送 `Sec-CH-UA` 標頭，
 * 裡面的 brand 預設是 `Android WebView`，登入頁只要看那個就知道我們是誰（docs/16 §2.2 H1）。
 */
@SuppressLint("SetJavaScriptEnabled")
private fun createLoginWebView(context: Context): WebView = WebView(context).apply {
    // Compose 的 AndroidView 把子 View 以 WRAP_CONTENT 的 LayoutParams 掛進去；Chromium 的
    // AwLayoutSizer 看到高度是 WRAP_CONTENT 就進「內容高度」模式，Blink 的視口高度變成 0，
    // 頁面裡 100vh／100%／clientHeight 全是 0——Sony 登入頁的根容器是 height:100vh，整頁就白了
    // （2026-09-16 實機查出）。MeasureSpec 已經是 EXACTLY 也沒用，它看的是 LayoutParams。
    layoutParams = android.view.ViewGroup.LayoutParams(
        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
    )
    // 第一幀內容提交前不畫：硬體 functor 在 Compose 樹裡的第一次繪製會把整個視窗塗黑，
    // 直到頁面有內容才恢復（實機約 5 秒的全黑）。onPageCommitVisible 之後再顯示。
    visibility = View.INVISIBLE
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    // 登入頁的二階段驗證與說明頁會用 window.open；不開這兩個就是靜默失敗
    settings.setSupportMultipleWindows(true)
    settings.javaScriptCanOpenWindowsAutomatically = true

    val chromeMajor = chromeMajorOf(
        runCatching { WebViewCompat.getCurrentWebViewPackage(context)?.versionName }.getOrNull(),
    )
    settings.userAgentString = buildChromeMobileUa(
        androidRelease = Build.VERSION.RELEASE.orEmpty(),
        model = Build.MODEL.orEmpty(),
        chromeMajor = chromeMajor,
    )
    if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
        runCatching {
            WebSettingsCompat.setUserAgentMetadata(
                settings,
                UserAgentMetadata.Builder()
                    .setBrandVersionList(
                        listOf(
                            brandVersion("Chromium", chromeMajor),
                            brandVersion("Google Chrome", chromeMajor),
                            // Chromium 自己也會混一個假品牌進去，少了它反而不像
                            brandVersion("Not_A Brand", NOT_A_BRAND_VERSION),
                        ),
                    )
                    .setPlatform("Android")
                    .setPlatformVersion(Build.VERSION.RELEASE.orEmpty().ifBlank { "10" })
                    .setMobile(true)
                    .setModel(Build.MODEL.orEmpty().ifBlank { "K" })
                    .build(),
            )
        }
    }

    // 用軟體層畫這個 WebView（2026-09-16 實機查出的白屏根因）：
    // Pixel 6／Android 17 預覽版／WebView 151 上，Compose AndroidView 裡的 WebView 走硬體
    // draw functor 時什麼都不畫——DevTools 看得到完整的登入表單 DOM、把 body 塗紅螢幕也不變，
    // Page.captureScreenshot 直接逾時，代表 Chromium 的合成輸出根本沒送到 Android surface。
    // 登入頁是一張表單，軟體光柵化的代價可以忽略；串流頁不用 WebView，不受影響。

    val webView = this
    runCatching {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
    }
    // 只有 debug 包開遠端偵錯：真機接 chrome://inspect 才看得到實際的請求標頭與 console。
    // feature 模組沒有 app 的 BuildConfig，改看 manifest 合併後的 debuggable flag。
    if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
        WebView.setWebContentsDebuggingEnabled(true)
    }
}

private fun brandVersion(brand: String, major: Int): UserAgentMetadata.BrandVersion =
    UserAgentMetadata.BrandVersion.Builder()
        .setBrand(brand)
        .setMajorVersion(major.toString())
        .setFullVersion("$major.0.0.0")
        .build()

@Composable
private fun BrowserLogin(state: AccountUiState, actions: AccountActions) {
    val context = LocalContext.current

    /*
     * 從瀏覽器切回來時自動接手：登入完成後停在一張空白頁，使用者只能複製網址，
     * 再叫他回來按「貼上」「解析」就太長了。剪貼簿裡認得出授權碼就直接送出。
     *
     * 兩個觸發點缺一不可（實機回饋 二-1）：
     * - ON_RESUME 涵蓋「切到瀏覽器再切回來」，但 Android 10 之後剪貼簿只讓有焦點的前景
     *   app 讀，resume 當下未必已經拿到焦點，常常讀到 null；
     * - 視窗焦點事件補上這一刻，也涵蓋「回到 app 之後才複製網址、再點一下畫面」。
     */
    /** 已經送出過的剪貼簿內容；自動讀取與貼上鍵共用，避免同一串送兩次。 */
    var submitted by remember { mutableStateOf<String?>(null) }

    /** 貼上與自動接手的共同出口：填回欄位並直接送出，不經過下面那條 300ms 的自動送出。 */
    val submitClip: (String, String) -> Unit = { clip, code ->
        submitted = clip
        actions.onPastedChange(clip)
        actions.onCode(code)
    }

    val tryPickUp: () -> Unit = {
        // Android 12+ 每讀一次剪貼簿就彈一次系統「已貼上」提示：已經在送、欄位裡已經有碼、
        // 或這一輪已經接手過，就不要再讀（實機回饋 二-1 小疑慮）
        if (!state.busy && submitted == null && PsnAccount.extractCode(state.pasted) == null) {
            val clip = readClipboard(context)
            if (clip != null) {
                PsnAccount.extractCode(clip)?.let { code -> submitClip(clip, code) }
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, state.busy) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tryPickUp()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val view = LocalView.current
    DisposableEffect(view, state.busy) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus -> if (hasFocus) tryPickUp() }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }

    // 手動打字（或使用者自己把網址貼進欄位）之後不必再按一次「繼續」：
    // 認得出授權碼就自動送出。留 300ms 是等字串穩定下來，避免半截網址先送出去。
    // 貼上鍵與自動接手已經自己送過了，這裡要跳過，否則同一串會送兩次（二-1 小疑慮）。
    LaunchedEffect(state.pasted) {
        if (state.pasted.isBlank()) return@LaunchedEffect
        if (state.pasted == submitted) return@LaunchedEffect
        delay(AUTO_SUBMIT_DELAY_MS)
        if (PsnAccount.extractCode(state.pasted) != null) actions.onSubmitPasted()
    }

    // 被過期帳號導過來的人要先知道「為什麼又叫我登入」（實機回饋 二-4）
    if (state.relogin) {
        HintText(text = stringResource(R.string.hosts_account_relogin_notice))
    }
    HintText(text = stringResource(R.string.hosts_account_login_notice))
    BodyText(text = stringResource(R.string.hosts_account_browser_steps))
    RedirectUrlHint()
    PrimaryButton(
        text = stringResource(R.string.hosts_account_open_browser),
        onClick = {
            openInBrowser(context, PsnConstants.loginUrl(state.duid, requestLocale())) {
                actions.onWebFailure(WebFailure.Network)
            }
        },
        enabled = state.duid.isNotBlank(),
    )
    HintText(text = stringResource(R.string.hosts_account_paste_manual))
    // 鍵盤上的 Done 算主動送出（19 決策 8）：認不出授權碼時要報錯，不能像自動送出那樣安靜。
    // 多行輸入框不指定 imeAction 時 Enter 只會換行，所以要明講 Done。
    RpTextField(
        value = state.pasted,
        onValueChange = actions.onPastedChange,
        label = stringResource(R.string.hosts_account_paste_label),
        placeholder = stringResource(R.string.hosts_account_paste_hint),
        enabled = !state.busy,
        singleLine = false,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.onSubmitPasted() }),
    )
    SecondaryButton(
        text = stringResource(R.string.hosts_account_paste_from_clipboard),
        onClick = {
            val clip = readClipboard(context)
            val code = clip?.let(PsnAccount::extractCode)
            if (clip != null && code != null) {
                // 貼上的內容認得出授權碼就直接送出，不要讓使用者再按一顆按鈕
                submitClip(clip, code)
            } else {
                // 按鈕是使用者主動按的：剪貼簿是空的、或裡面的網址不含授權碼，都要當場說清楚
                // （19 A3）。以前只把內容填進欄位就沒下文，使用者以為按鈕壞了。
                // 順序不能反：onPastedChange 會清掉錯誤，先填再送才留得住錯誤訊息。
                actions.onPastedChange(clip.orEmpty())
                actions.onSubmitPasted()
            }
        },
        enabled = !state.busy,
    )
    if (state.webFailure != null) {
        ErrorText(text = webFailureText(state.webFailure))
    }
    if (state.errorRes != null) {
        ErrorText(text = stringResource(state.errorRes))
        if (state.suggestFallback) {
            HintText(text = stringResource(R.string.hosts_account_try_other_path))
        }
    }
}

/**
 * 「要複製的是哪一段」的示意：畫一條假網址列，把 `?code=` 之後標出來。
 * 純文字說明講不清楚，實機回報這一步最容易卡住。
 */
@Composable
private fun RedirectUrlHint() {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, shapes.panel)
            .border(shapes.padStrokeWidth, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.hosts_account_redirect_label),
            style = RemotePadTheme.type.label.localized(),
            color = colors.textMuted,
        )
        Text(
            text = REDIRECT_SAMPLE,
            style = RemotePadTheme.type.number.localized(),
            color = colors.primaryBright,
        )
        Text(
            text = stringResource(R.string.hosts_account_redirect_hint),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary,
        )
    }
}

/**
 * 手打 Account ID（docs/16 §1.2 B1）。
 *
 * TV 一直是這樣做的（docs/11 D3），手機這次才在「僅本地設定 → 進階」裡露出：
 * 已經在另一台裝置登入過的人，抄一串 12 字元比再走一次完整登入快得多。
 * 格式檢查與 TV 同一份 [WizardRules.normalizeAccountId]，遙控器漏打的 `=` 與空白都會補好。
 */
@Composable
private fun AccountIdEntry(state: AccountUiState, actions: AccountActions) {
    BodyText(text = stringResource(R.string.hosts_account_account_id_steps))
    val kind = WizardRules.classifyAccountIdInput(state.accountIdInput)
    // 提示與紅框看停手後的結果（WizardRules.ACCOUNT_ID_SETTLE_MS）：逐字判斷時，手打真的 Account ID
    // 打到第 3 個字就會跳「像 Online ID」。合法與清空馬上生效，按鈕不用等
    var settledKind by remember { mutableStateOf(kind) }
    LaunchedEffect(kind) {
        if (kind != AccountIdInputKind.VALID && kind != AccountIdInputKind.EMPTY) {
            delay(WizardRules.ACCOUNT_ID_SETTLE_MS)
        }
        settledKind = kind
    }
    val invalid = settledKind != AccountIdInputKind.VALID && settledKind != AccountIdInputKind.EMPTY
    RpTextField(
        value = state.accountIdInput,
        onValueChange = actions.onAccountIdChange,
        label = stringResource(R.string.hosts_account_account_id_label),
        placeholder = stringResource(R.string.hosts_account_account_id_hint),
        enabled = !state.busy,
        // 打到一半就喊格式錯誤只是噪音；等使用者停在一個明顯不合格的字串上才說
        isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
    )
    // 打進來的是 Online ID 或 email（docs/38 B1）：當場講清楚這一欄要的是另一串碼，
    // 並給一條直接改走登入的路；以前只有一句「格式不對」，平均每人試 4.7 次才放棄
    val lookalikeRes = when (settledKind) {
        AccountIdInputKind.LOOKS_ONLINE_ID -> R.string.hosts_account_account_id_looks_online_id
        AccountIdInputKind.LOOKS_EMAIL -> R.string.hosts_account_account_id_looks_email
        else -> null
    }
    if (lookalikeRes != null) {
        HintText(text = stringResource(lookalikeRes))
        TextActionButton(
            text = stringResource(R.string.hosts_account_account_id_sign_in_instead),
            onClick = { actions.onSelectPath(AccountPath.EMBEDDED) },
            enabled = !state.busy,
        )
    }
    // 其他格式不對（多半是抄錯）：按鈕停用了，要講清楚為什麼，不然只看得到紅框和按不下去的鈕
    if (settledKind == AccountIdInputKind.INVALID && state.errorRes == null) {
        ErrorText(text = stringResource(R.string.hosts_account_error_account_id_format))
    }
    // 格式不合法就不給按（與 TV 配對頁一致）：按下去只會換來一句格式錯誤
    PrimaryButton(
        text = stringResource(R.string.hosts_account_account_id_use),
        onClick = { actions.onSubmitAccountId(state.accountIdInput) },
        enabled = !state.busy && kind == AccountIdInputKind.VALID,
    )
    if (state.errorRes != null) {
        ErrorText(text = stringResource(state.errorRes))
    }
}

@Composable
private fun OnlineIdLookup(state: AccountUiState, actions: AccountActions) {
    BodyText(text = stringResource(R.string.hosts_account_online_id_steps))
    RpTextField(
        value = state.onlineId,
        onValueChange = actions.onOnlineIdChange,
        label = stringResource(R.string.hosts_account_online_id_label),
        enabled = !state.busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
    )
    PrimaryButton(
        text = stringResource(R.string.hosts_account_lookup),
        onClick = actions.onSubmitOnlineId,
        enabled = !state.busy && state.onlineId.isNotBlank(),
    )
    if (state.errorRes != null) {
        ErrorText(text = stringResource(state.errorRes))
    }
    HintText(text = stringResource(R.string.hosts_account_online_id_limit))
}

/** 登入頁的語系參數。 */
private fun requestLocale(): String {
    val locale = Locale.getDefault()
    val country = locale.country.ifBlank { "US" }
    val language = locale.language.ifBlank { "en" }
    return "${language}_$country"
}

private fun openInBrowser(context: Context, url: String, onFailure: () -> Unit) {
    runCatching {
        CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
    }.onFailure { onFailure() }
}

/** 內嵌登入頁的 log tag（docs/16 §2.3 第 3 條）。 */
private const val LOG_TAG = "PsnLogin"

/** 載完之後等多久才量 body：SPA 掛載還要一小段時間，量太早會把正常頁面誤判成白屏。 */
/** 父層給不出固定高度時 WebView 的高度（螢幕高的比例）。 */
private const val WEB_VIEW_FALLBACK_HEIGHT_FRACTION: Float = 0.7f

/** 白頁看門狗的探測間隔（累計約 10 秒）。 */
private val BLANK_WATCHDOG_DELAYS_MS: List<Long> = listOf(2_000L, 2_000L, 3_000L, 3_000L)

/** 白頁探針；回 `-1` 代表連 body 都沒有，回 `0` 代表有 body 但一個字都沒有。 */
private const val BLANK_PROBE_JS = "document.body ? document.body.innerText.trim().length : -1"

/** `onProgressChanged` 的滿值。 */
private const val FULL_PROGRESS = 100

/** 從幾號開始算 HTTP 錯誤。 */
private const val HTTP_ERROR_FLOOR = 400

/** 貼上／輸入網址後，等字串穩定再自動送出的延遲（實機回饋 二-1）。 */
private const val AUTO_SUBMIT_DELAY_MS = 300L

/** 示意用的 redirect 網址，不翻譯也不真的連過去；只是讓人認得複製的是哪一段。 */
private const val REDIRECT_SAMPLE = "https://remoteplay.dl.playstation.net/…/redirect?code=XXXXXXXX"
