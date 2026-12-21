package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 埠轉發頁上一次成功映射的紀錄（10 §2 P1-4）。
 *
 * 只記「哪一台、什麼時候」兩件事：路由器上實際還剩幾條映射我們問不到（租期可能已過，
 * 也可能被使用者手動刪掉），所以這筆紀錄的用途只有兩個——決定進頁要不要自動續期一次，
 * 以及讓「移除映射」按鈕在重開 app 之後仍然找得到。
 */
data class PortForwardRecord(
    val hostId: String,
    val mappedAtMillis: Long,
)

/**
 * 手動指定的 PSN 連線代理（設定 → 網路 → PSN 連線代理）。
 *
 * 不直接用 core-session 的 `SignalProxy`：core-data 不依賴 core-session，轉換在 core-net 做。
 * 預設值填 Clash 的 mixed 埠，是因為選「手動」的人最常見的就是它，開對話框就不必從零開始打。
 */
data class PsnManualProxy(
    val type: PsnProxyType = PsnProxyType.HTTP,
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
) {
    /**
     * 主機格式合格（見 [isValidHost]）、埠在 1–65535。設定頁存檔前與 core-net 取用前都看這個，
     * 不合格就當作沒設定。
     *
     * 以前只檢查非空：貼 `http://127.0.0.1` 會組出 `http://http://127.0.0.1:7890` 交給 libcurl，
     * 錯誤只會在遠端連線時以「PSN 連不上」的樣子出現，使用者完全猜不到是這一欄填錯。
     */
    val isValid: Boolean get() = isValidHost(host) && port in MIN_PORT..MAX_PORT

    companion object {
        const val DEFAULT_HOST: String = "127.0.0.1"
        const val DEFAULT_PORT: Int = 7890
        const val MIN_PORT: Int = 1
        const val MAX_PORT: Int = 65_535

        /**
         * 把對話框裡的兩個欄位整理成要存的值；結果合不合格看 [isValid]。
         *
         * 使用者最常貼的是代理 App 畫面上那一整串（`http://127.0.0.1:7890`、`127.0.0.1:7890/`），
         * 所以主機欄先經 [normalizeHost] 去掉協定、結尾斜線與 IPv6 方括號。主機欄裡帶了埠時，
         * **以主機欄的埠為準**：埠欄預設就帶著 7890，使用者貼整串 `127.0.0.1:10809` 時明顯是要 10809，
         * 不能被預設值蓋掉；拆出來之後主機欄不再帶埠，也就不會疊成 `:7890:7890`。
         * 埠欄解析不出數字時埠記為 0（不合格），讓對話框標出錯誤，而不是悄悄換成預設值。
         */
        fun fromInput(type: PsnProxyType, hostInput: String, portInput: String): PsnManualProxy {
            val normalized = normalizeHost(hostInput)
            val port = normalized.port ?: portInput.trim().toIntOrNull() ?: 0
            return PsnManualProxy(type = type, host = normalized.host, port = port)
        }

        /**
         * 主機欄的正規化：去掉開頭的 `scheme://` 與結尾的 `/`，再拆出 `host:port` 的埠。
         *
         * 只有「恰好一個冒號、冒號後面全是數字」才當成 `host:port`：IPv6 字面值本身就有好幾個冒號，
         * 沒有方括號時分不出最後一段是埠還是位址，只能整串當位址。帶方括號的 `[::1]:7890` 則沒有歧義，
         * 照樣拆。方括號一律去掉再存——URL 該包方括號的地方由組 URL 的一方負責。
         */
        fun normalizeHost(raw: String): NormalizedProxyHost {
            val text = raw.trim().replaceFirst(SCHEME_PREFIX, "").trimEnd('/')
            if (text.startsWith('[')) {
                val close = text.indexOf(']')
                if (close > 0) {
                    val inner = text.substring(1, close)
                    val rest = text.substring(close + 1)
                    if (rest.isEmpty()) return NormalizedProxyHost(inner, null)
                    val port = if (rest.startsWith(':')) parsePortDigits(rest.substring(1)) else null
                    if (port != null) return NormalizedProxyHost(inner, port)
                }
                // 方括號沒收好或後面跟著怪東西：原樣交給驗證去擋
                return NormalizedProxyHost(text, null)
            }
            if (text.count { it == ':' } == 1) {
                val port = parsePortDigits(text.substringAfter(':'))
                if (port != null) return NormalizedProxyHost(text.substringBefore(':'), port)
            }
            return NormalizedProxyHost(text, null)
        }

        /**
         * 主機只能是網域／IPv4（`[A-Za-z0-9.-]`），或 IPv6 字面值（可帶方括號）。
         *
         * 刻意不在這裡做 DNS 或 `InetAddress` 解析：這是存檔前的格式檢查，要能在 JVM 單測跑、
         * 也不能因為當下 DNS 被汙染就不讓人存。
         */
        fun isValidHost(host: String): Boolean {
            if (host.isEmpty()) return false
            if (HOSTNAME.matches(host)) return true
            val literal = host.removeSurrounding("[", "]")
            return IPV6_LITERAL.matches(literal) && literal.count { it == ':' } >= 2
        }

        private fun parsePortDigits(text: String): Int? =
            text.takeIf { it.isNotEmpty() && it.length <= MAX_PORT_DIGITS && it.all(Char::isDigit) }?.toIntOrNull()

        private const val MAX_PORT_DIGITS = 5
        private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
        private val HOSTNAME = Regex("^[A-Za-z0-9.-]+$")
        private val IPV6_LITERAL = Regex("^[0-9A-Fa-f:.]+$")
    }
}

/**
 * [PsnManualProxy.normalizeHost] 的結果。
 *
 * @param host 去掉協定、結尾斜線、埠與 IPv6 方括號之後的主機；格式不一定合格
 * @param port 從主機欄拆出來的埠；主機欄沒帶埠時為 null
 */
data class NormalizedProxyHost(val host: String, val port: Int?)

/** 外網連線偏好（01 §4.4、07 §8）。 */
interface NetworkPreferences {
    val remoteMode: Flow<RemoteConnectMode>

    /** 手動埠轉發時使用的主機位址；空字串表示未設定。 */
    val manualAddress: Flow<String>

    /** 客戶端裝置識別碼（duid）；從未登入過時為 null。 */
    val deviceDuid: Flow<String?>

    /** 埠猜測；預設關，只在探測到隨機埠分配或首次打洞失敗後打開（07 §3.6）。 */
    val portGuessing: Flow<Boolean>

    /**
     * 行動數據下自動降到 720p／30fps（07 §9.3、19 A1）。
     *
     * 這是唯一真源：設定頁開關讀寫它，建立串流會話時讀它。以前設定頁寫的是另一個 key
     * （`stream_mobile_data_downgrade`）而會話讀這個，開關等於沒作用；舊 key 仍讀來做相容，
     * 規則見 [resolveCellularAuto720p]。
     */
    val cellularAuto720p: Flow<Boolean>

    /**
     * 主機就在同一個區網時，按「遠端連線」改走本地串流（預設開）。
     *
     * 在家點遠端雖然封包多半也走區網，但要多等一輪打洞、依賴 PSN 與外網，失敗時還會被誤判成
     * 「遠端不能用」。關掉是給想在家測遠端路徑、或確實要走 PSN 的人。
     */
    val remotePreferLocal: Flow<Boolean>

    /**
     * 只在 debug 包出現的「本地區網直連（跳過 VPN）」開關。
     *
     * 打開時，原生層的 UDP socket（區網探索、喚醒、本地串流）與連往私有網段的 TCP
     * （會話請求、控制通道、配對）會綁到 Wi-Fi／乙太網路，
     * 不跟著 VPN 隧道走；關掉就維持原本的路由（本地串流也可能走 Tailscale 這類 VPN 介面）。
     * 這是診斷用開關，預設關，release 包沒有入口。
     */
    val debugLocalLanBypass: Flow<Boolean>

    /** 埠轉發頁上一次成功映射的紀錄；從沒映射過（或已經撤銷）時為 null（10 §2 P1-4）。 */
    val portForwardRecord: Flow<PortForwardRecord?>

    /** PSN 連線代理模式；預設 [PsnProxyMode.AUTO]。 */
    val psnProxyMode: Flow<PsnProxyMode>

    /**
     * 手動代理的類型、主機與埠（三個欄位一起讀，免得讀到一半被改掉）。
     *
     * 模式不是 [PsnProxyMode.MANUAL] 時也照樣有值：那是上一次填的，切回手動時直接帶出來。
     */
    val psnManualProxy: Flow<PsnManualProxy>

    suspend fun setRemoteMode(value: RemoteConnectMode)
    suspend fun setManualAddress(address: String)
    suspend fun setDeviceDuid(duid: String)
    suspend fun setPortGuessing(enabled: Boolean)
    suspend fun setCellularAuto720p(enabled: Boolean)
    suspend fun setRemotePreferLocal(enabled: Boolean)

    /** 寫入 debug 本地區網直連開關；release 包沒有入口，但保留讀寫讓 debug 診斷頁共用。 */
    suspend fun setDebugLocalLanBypass(enabled: Boolean)

    /** 寫入或清掉埠轉發紀錄；傳 null 表示映射已經撤銷，兩個 key 一起移除。 */
    suspend fun setPortForwardRecord(record: PortForwardRecord?)

    suspend fun setPsnProxyMode(mode: PsnProxyMode)

    /** 三個欄位一次寫進同一個 edit，避免中途被讀到「新主機配舊埠」。 */
    suspend fun setPsnManualProxy(proxy: PsnManualProxy)

    companion object {
        val DEFAULT_REMOTE_MODE: RemoteConnectMode = RemoteConnectMode.PSN_AUTO
        const val DEFAULT_PORT_GUESSING: Boolean = false
        /** 預設開（19 決策 1）：流量是使用者看不到的成本，寧可先省，想要高畫質再到設定頁關。 */
        const val DEFAULT_CELLULAR_AUTO_720P: Boolean = true
        const val DEFAULT_REMOTE_PREFER_LOCAL: Boolean = true
        /** debug 本地區網直連預設關：不開就是目前的行為。 */
        const val DEFAULT_DEBUG_LOCAL_LAN_BYPASS: Boolean = false
        val DEFAULT_PSN_PROXY_MODE: PsnProxyMode = PsnProxyMode.AUTO
    }
}

@Singleton
class NetworkPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : NetworkPreferences {

    override val remoteMode: Flow<RemoteConnectMode> = store.data.map {
        PreferenceCodec.decode(
            it[PreferenceKeys.NETWORK_REMOTE_MODE],
            RemoteConnectMode.entries.toTypedArray(),
            NetworkPreferences.DEFAULT_REMOTE_MODE,
        )
    }.distinctUntilChanged()

    override val manualAddress: Flow<String> =
        store.data.map { it[PreferenceKeys.NETWORK_MANUAL_ADDRESS].orEmpty() }.distinctUntilChanged()

    override val deviceDuid: Flow<String?> = store.data.map {
        it[PreferenceKeys.NETWORK_DEVICE_DUID]?.takeIf { value -> value.isNotBlank() }
    }.distinctUntilChanged()

    override val portGuessing: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.NETWORK_PORT_GUESSING] ?: NetworkPreferences.DEFAULT_PORT_GUESSING
    }.distinctUntilChanged()

    override val cellularAuto720p: Flow<Boolean> = store.data.map {
        resolveCellularAuto720p(
            current = it[PreferenceKeys.NETWORK_CELLULAR_AUTO_720P],
            legacy = it[PreferenceKeys.STREAM_MOBILE_DATA_DOWNGRADE],
        )
    }.distinctUntilChanged()

    override val remotePreferLocal: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.NETWORK_REMOTE_PREFER_LOCAL] ?: NetworkPreferences.DEFAULT_REMOTE_PREFER_LOCAL
    }.distinctUntilChanged()

    override val debugLocalLanBypass: Flow<Boolean> = store.data.map {
        it[PreferenceKeys.NETWORK_DEBUG_LOCAL_LAN_BYPASS]
            ?: NetworkPreferences.DEFAULT_DEBUG_LOCAL_LAN_BYPASS
    }.distinctUntilChanged()

    override val portForwardRecord: Flow<PortForwardRecord?> = store.data.map { prefs ->
        val hostId = prefs[PreferenceKeys.NETWORK_PORT_FORWARD_HOST_ID]?.takeIf { it.isNotBlank() }
        // 沒有主機 id 就當作沒有紀錄：時間戳單獨存在沒有意義（不知道那是哪一台的洞）
        hostId?.let {
            PortForwardRecord(
                hostId = it,
                mappedAtMillis = prefs[PreferenceKeys.NETWORK_PORT_FORWARD_MAPPED_AT] ?: 0L,
            )
        }
    }.distinctUntilChanged()

    override val psnProxyMode: Flow<PsnProxyMode> = store.data.map {
        PreferenceCodec.decode(
            it[PreferenceKeys.NETWORK_PSN_PROXY_MODE],
            PsnProxyMode.entries.toTypedArray(),
            NetworkPreferences.DEFAULT_PSN_PROXY_MODE,
        )
    }.distinctUntilChanged()

    override val psnManualProxy: Flow<PsnManualProxy> = store.data.map { prefs ->
        PsnManualProxy(
            type = PreferenceCodec.decode(
                prefs[PreferenceKeys.NETWORK_PSN_PROXY_TYPE],
                PsnProxyType.entries.toTypedArray(),
                PsnProxyType.HTTP,
            ),
            host = prefs[PreferenceKeys.NETWORK_PSN_PROXY_HOST] ?: PsnManualProxy.DEFAULT_HOST,
            port = prefs[PreferenceKeys.NETWORK_PSN_PROXY_PORT] ?: PsnManualProxy.DEFAULT_PORT,
        )
    }.distinctUntilChanged()

    override suspend fun setRemoteMode(value: RemoteConnectMode) {
        store.edit { it[PreferenceKeys.NETWORK_REMOTE_MODE] = PreferenceCodec.encode(value) }
    }

    override suspend fun setManualAddress(address: String) {
        store.edit { it[PreferenceKeys.NETWORK_MANUAL_ADDRESS] = address.trim() }
    }

    override suspend fun setDeviceDuid(duid: String) {
        store.edit { it[PreferenceKeys.NETWORK_DEVICE_DUID] = duid }
    }

    override suspend fun setPortGuessing(enabled: Boolean) {
        store.edit { it[PreferenceKeys.NETWORK_PORT_GUESSING] = enabled }
    }

    override suspend fun setCellularAuto720p(enabled: Boolean) {
        store.edit { it[PreferenceKeys.NETWORK_CELLULAR_AUTO_720P] = enabled }
    }

    override suspend fun setRemotePreferLocal(enabled: Boolean) {
        store.edit { it[PreferenceKeys.NETWORK_REMOTE_PREFER_LOCAL] = enabled }
    }

    override suspend fun setDebugLocalLanBypass(enabled: Boolean) {
        store.edit { it[PreferenceKeys.NETWORK_DEBUG_LOCAL_LAN_BYPASS] = enabled }
    }

    override suspend fun setPortForwardRecord(record: PortForwardRecord?) {
        store.edit { prefs ->
            if (record == null) {
                // 兩個 key 一起移除：只清 id 會讓下一次寫入撿到一個舊時間戳
                prefs.remove(PreferenceKeys.NETWORK_PORT_FORWARD_HOST_ID)
                prefs.remove(PreferenceKeys.NETWORK_PORT_FORWARD_MAPPED_AT)
            } else {
                prefs[PreferenceKeys.NETWORK_PORT_FORWARD_HOST_ID] = record.hostId
                prefs[PreferenceKeys.NETWORK_PORT_FORWARD_MAPPED_AT] = record.mappedAtMillis
            }
        }
    }

    override suspend fun setPsnProxyMode(mode: PsnProxyMode) {
        store.edit { it[PreferenceKeys.NETWORK_PSN_PROXY_MODE] = PreferenceCodec.encode(mode) }
    }

    override suspend fun setPsnManualProxy(proxy: PsnManualProxy) {
        store.edit { prefs ->
            prefs[PreferenceKeys.NETWORK_PSN_PROXY_TYPE] = PreferenceCodec.encode(proxy.type)
            prefs[PreferenceKeys.NETWORK_PSN_PROXY_HOST] = proxy.host.trim()
            prefs[PreferenceKeys.NETWORK_PSN_PROXY_PORT] = proxy.port
        }
    }
}

/**
 * 行動數據降 720p 的讀取規則（19 A1）。
 *
 * 新 key 有值就用新 key；沒有的話看舊的設定頁 key（兩個 key 在同一個 settings DataStore），
 * 使用者以前在設定頁手動關過就沿用；兩個都沒有才用預設值。
 * 不做寫入式遷移：第一次在設定頁切換就會寫進新 key，之後舊 key 自然不再被讀到。
 * 舊的首次彈窗寫進新 key 的值（包括「保持畫質」的 false）照樣優先，那是使用者明確選過的。
 */
internal fun resolveCellularAuto720p(current: Boolean?, legacy: Boolean?): Boolean =
    current ?: legacy ?: NetworkPreferences.DEFAULT_CELLULAR_AUTO_720P
