package com.dylan.remotepad.core.net.di

import android.content.Context
import com.dylan.remotepad.core.net.local.NetworkFingerprint
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.net.local.SharedPrefsNetworkMemoStore
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.net.psn.PsnAccountTokens
import com.dylan.remotepad.core.net.psn.TokenRefresh
import com.dylan.remotepad.core.net.route.PsnPushPreflightImpl
import com.dylan.remotepad.core.net.route.RemoteRouteResolver
import com.dylan.remotepad.core.net.stun.NatProbe
import com.dylan.remotepad.core.net.stun.StunClient
import com.dylan.remotepad.core.net.stun.StunDnsCache
import com.dylan.remotepad.core.net.stun.UdpStunSocketFactory
import com.dylan.remotepad.core.session.NatHint
import com.dylan.remotepad.core.session.NatHintProvider
import com.dylan.remotepad.core.session.NetworkMemoStore
import com.dylan.remotepad.core.session.NetworkKind
import com.dylan.remotepad.core.session.NetworkKindProvider
import com.dylan.remotepad.core.session.PsnPushPreflight
import com.dylan.remotepad.core.session.PsnToken
import com.dylan.remotepad.core.session.PsnTokenSource
import com.dylan.remotepad.core.session.RemoteRouteProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * core-session 的網路能力介面（`RemoteNetBridge.kt`）在 core-net 這一側的實作。
 *
 * 為什麼綁定住在這裡而不是 core-session：core-net 已經 `implementation(project(":core:session"))`，
 * 反過來再連一條就是 Gradle 的模組循環。方向只能是 core-net 實作 core-session 的介面
 * ——這也是既有模組圖本來的方向，沒有新增任何依賴邊。
 *
 * `HolepunchOpener` 與 `PsnRegistClient` 因此能被任何看得到 core-net 的模組注入
 * （feature-stream 的遠端連線頁、feature-hosts 的免 PIN 註冊步驟都已經依賴 core-net）。
 */
@Module
@InstallIn(SingletonComponent::class)
object SessionBridgeModule {

    /**
     * 連線前的輕量 NAT 探測。
     *
     * socket 逾時與連線醫生同值（`DoctorViewModel` 的 `natProbe`）：STUN 是輕量請求，
     * 1 秒沒回應就當這台伺服器不能用。這裡比醫生更不能等——醫生是使用者主動去看的頁面，
     * 這裡是連線路徑上的前置動作。整體時間預算由 `HolepunchOpener` 再包一道。
     *
     * VPN 開著而且找得到實體網路時，STUN 的 socket 綁到實體網路上（與打洞的 UDP 同一條路，
     * 見 [RemoteRouteResolver.bypassNetwork]）；每次探測重新判斷，因為 VPN 隨時可能被開關。
     * DNS 快取跨次共用，跟以前共用同一個 socket factory 時一樣。
     */
    @Provides
    @Singleton
    fun provideNatHintProvider(routes: RemoteRouteResolver): NatHintProvider {
        val dns = StunDnsCache()
        return NatHintProvider {
            val network = routes.bypassNetwork()?.network
            val probe = NatProbe(StunClient(UdpStunSocketFactory(NAT_PROBE_TIMEOUT_MS, dns, network)))
            val profile = probe.quickInspect()
            NatHint(
                symmetric = profile.symmetric,
                cgnat = profile.cgnat,
                needsPortGuessing = profile.needsPortGuessing,
                publicIpv4 = profile.publicIpv4,
            )
        }
    }

    /**
     * PSN access token：[PsnTokenSource.refresh] 無條件刷新，[PsnTokenSource.current] 還夠用就沿用。
     * 三種結果一對一對應，不要在這裡再做判斷（規則在 core-net 的 `PsnAccountTokens`／`TokenFreshness`）。
     */
    @Provides
    @Singleton
    fun providePsnTokenSource(tokens: PsnAccountTokens): PsnTokenSource = object : PsnTokenSource {
        override suspend fun refresh(accountId: String): PsnToken = tokens.refreshOrExplain(accountId).toPsnToken()

        override suspend fun current(accountId: String): PsnToken = tokens.currentOrExplain(accountId).toPsnToken()
    }


    /**
     * 目前是不是行動數據。
     *
     * 讀不到（沒有權限、系統服務拿不到）時回 [NetworkKind.OTHER]：那會讓呼叫端照舊試一次
     * UPnP，最壞就是多等兩秒，比誤判成行動數據而跳過一次有用的探索安全。
     */
    @Provides
    @Singleton
    fun provideNetworkKindProvider(@ApplicationContext context: Context): NetworkKindProvider =
        object : NetworkKindProvider {
            override fun current(): NetworkKind {
                val transport = runCatching { NetworkStatus.current(context).transport }.getOrNull()
                return if (transport == NetworkTransport.CELLULAR) NetworkKind.CELLULAR else NetworkKind.OTHER
            }

            /** 每個網路一份的快取 key；規則與「為什麼不用 SSID」見 [NetworkFingerprint]。 */
            override fun key(): String? = NetworkFingerprint.current(context)
        }

    /** UPnP 負面快取的持久化（`HolepunchOpener` 用）。 */
    @Provides
    @Singleton
    fun provideNetworkMemoStore(@ApplicationContext context: Context): NetworkMemoStore =
        SharedPrefsNetworkMemoStore(context)

    /** 遠端連線的路由：信令代理與 UDP 繞過 VPN（`HolepunchOpener` 用）。 */
    @Provides
    @Singleton
    fun provideRemoteRouteProvider(resolver: RemoteRouteResolver): RemoteRouteProvider = resolver

    /** 打洞前的推播 WebSocket 預檢（`HolepunchOpener` 用）。 */
    @Provides
    @Singleton
    fun providePsnPushPreflight(impl: PsnPushPreflightImpl): PsnPushPreflight = impl

    /** STUN 單次往返的等待上限，與連線醫生同值。 */
    private const val NAT_PROBE_TIMEOUT_MS = 1_000
}

/** core-net 的刷新結果 → core-session 的窄型別；放在模組外，免得被 Dagger 當成模組方法檢查。 */
private fun TokenRefresh.toPsnToken(): PsnToken = when (this) {
    is TokenRefresh.Ready -> PsnToken.Ready(accessToken, reused = reused)
    TokenRefresh.NeedsRelogin -> PsnToken.NeedsRelogin
    TokenRefresh.Unreachable -> PsnToken.Unreachable
}
