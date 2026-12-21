package com.dylan.remotepad.feature.hosts.account

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.dylan.remotepad.core.net.route.RemoteRouteResolver
import com.dylan.remotepad.core.session.SignalProxy
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 內嵌登入頁要走的 PSN 代理。
 *
 * 設定頁的「PSN 連線代理」原本只管到 token 刷新與原生信令，登入頁的 WebView 仍直連 Sony，
 * 大陸使用者連第一步都過不去。判斷交給 [RemoteRouteResolver.currentSignalProxy]：跟
 * `PsnAccountClient` 同一個來源，模式、手動欄位、VPN 開著時自動模式不給代理，這些規則只寫一次。
 *
 * 做成 ViewModel 是比照這個畫面其他依賴的取法（Hilt 注入）；不快取結果，每次進登入頁重新判斷，
 * 使用者可能剛改過設定或剛開關 VPN。
 */
@HiltViewModel
class LoginProxyViewModel @Inject constructor(
    private val routes: RemoteRouteResolver,
) : ViewModel() {
    suspend fun currentProxy(): SignalProxy? = routes.currentSignalProxy()
}

/**
 * WebView `ProxyConfig` 的規則字串：`http://host:port` 或 `socks5://host:port`。
 *
 * SOCKS 用 `socks5` 而不是 `socks`：Chromium 把 `socks://` 當 SOCKS4，那一版不能把網域交給代理端解析。
 * IPv6 位址要包方括號（`ProxyConfig.Builder.addProxyRule` 的格式要求）；已經帶方括號的不重複包。
 */
internal fun webViewProxyRule(proxy: SignalProxy): String {
    val scheme = when (proxy.type) {
        SignalProxy.Type.HTTP -> "http"
        SignalProxy.Type.SOCKS5 -> "socks5"
    }
    val host = proxy.host.trim()
    val urlHost = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
    return "$scheme://$urlHost:${proxy.port}"
}

/**
 * 進登入頁前把 WebView 的代理設好；回傳 true 之後才可以載入頁面。
 *
 * `ProxyController` 是**整個行程**的 WebView 設定，所以：
 * - 套用要等 listener 回呼——官方文件明講在那之前發出去的連線不保證走新代理；
 * - 離開畫面（dispose）一定清掉，不然 app 裡其他 WebView 之後也全走這個代理；
 * - 沒有代理、裝置的 WebView 不支援 `PROXY_OVERRIDE`、或規則被拒（`IllegalArgumentException`）
 *   時照舊直連，不擋登入：代理是加分項，不能變成登入的新失敗點。
 *
 * 放在 renderer 重建（`LoginWebView` 的世代計數）外層：重建 WebView 不需要重設代理。
 */
@Composable
internal fun rememberLoginProxyReady(viewModel: LoginProxyViewModel = hiltViewModel()): Boolean {
    val context = LocalContext.current
    val override = remember { LoginProxyOverride(ContextCompat.getMainExecutor(context)) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(override) {
        val proxy = viewModel.currentProxy()
        // 判斷路由那一段（IO）回來時畫面可能已經離開；離開了就不能再設，否則沒有人會清
        coroutineContext.ensureActive()
        if (proxy != null) override.apply(webViewProxyRule(proxy))
        ready = true
    }
    DisposableEffect(override) {
        onDispose { override.clear() }
    }
    return ready
}

/** 一次登入頁停留期間的代理覆寫；只在主執行緒上用。 */
private class LoginProxyOverride(private val executor: Executor) {
    private var applied = false

    suspend fun apply(rule: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val config = try {
            ProxyConfig.Builder().addProxyRule(rule).build()
        } catch (e: IllegalArgumentException) {
            Log.w(LOG_TAG, "proxy rule rejected, loading login page directly")
            return
        }
        // 先記下再呼叫：等 listener 的途中離開畫面，dispose 也要知道該清
        applied = true
        val accepted = withTimeoutOrNull(APPLY_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                try {
                    ProxyController.getInstance().setProxyOverride(config, executor) {
                        if (cont.isActive) cont.resume(true)
                    }
                } catch (e: IllegalArgumentException) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        }
        when (accepted) {
            false -> {
                applied = false
                Log.w(LOG_TAG, "proxy override rejected, loading login page directly")
            }
            // listener 一直沒回來：設定多半已經送出，照樣載入，總比一直轉圈好；離開時照樣清
            null -> Log.w(LOG_TAG, "proxy override not confirmed in ${APPLY_TIMEOUT_MS}ms")
            true -> Unit
        }
    }

    fun clear() {
        if (!applied) return
        applied = false
        runCatching { ProxyController.getInstance().clearProxyOverride(executor) {} }
            .onFailure { Log.w(LOG_TAG, "clear proxy override failed", it) }
    }

    private companion object {
        const val LOG_TAG = "LoginWebViewProxy"

        /** 套用通常是幾毫秒的事；等這麼久還沒回來就不等了。 */
        const val APPLY_TIMEOUT_MS = 3_000L
    }
}
