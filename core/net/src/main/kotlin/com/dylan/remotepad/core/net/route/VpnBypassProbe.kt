package com.dylan.remotepad.core.net.route

import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import java.net.DatagramSocket
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * VPN 允不允許 App 把 UDP 繞到實體網路。
 *
 * @param bypassAllowed true＝綁得上；false＝VPN 拒絕（沒開 `allowBypass`，系統回 EPERM）；
 *   null＝VPN 沒開，或找不到實體網路、或失敗原因不是權限，判斷不出來
 */
data class VpnBypassCheck(
    val vpnActive: Boolean,
    val bypassAllowed: Boolean?,
)

/**
 * 實際試綁一次，看 VPN 給不給繞（連線醫生與主機網路量測用）。
 *
 * 只有試綁才知道：`VpnService.Builder.allowBypass()` 是 VPN App 自己的設定，
 * 一般 App 讀不到。綁不上時遠端連線的 UDP 只能照舊進隧道，醫生要據此建議使用者
 * 把 Relaypad 加進代理 App 的繞過名單。
 */
@Singleton
class VpnBypassProbe @Inject constructor(
    private val routes: RemoteRouteResolver,
) {

    suspend fun check(): VpnBypassCheck = withContext(Dispatchers.IO) {
        if (!routes.vpnActive()) return@withContext VpnBypassCheck(vpnActive = false, bypassAllowed = null)
        val physical = routes.physicalNetwork()
            ?: return@withContext VpnBypassCheck(vpnActive = true, bypassAllowed = null)
        val allowed = try {
            DatagramSocket().use { socket -> physical.network.bindSocket(socket) }
            true
        } catch (e: IOException) {
            if (isPermissionDenied(e)) false else null
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.EPERM || e.errno == OsConstants.EACCES) false else null
        } catch (e: SecurityException) {
            false
        }
        VpnBypassCheck(vpnActive = true, bypassAllowed = allowed)
    }

    /**
     * `Network.bindSocket` 把 errno 包成 SocketException 丟出來，原始 [ErrnoException] 在 cause 裡。
     * 只有權限類錯誤才算「VPN 不允許」；網路剛好斷掉之類的錯誤不能拿來下這個結論。
     */
    private fun isPermissionDenied(e: IOException): Boolean {
        val errno = (e.cause as? ErrnoException)?.errno
        if (errno != null) return errno == OsConstants.EPERM || errno == OsConstants.EACCES
        val message = e.message.orEmpty()
        return "EPERM" in message || "EACCES" in message || "not permitted" in message
    }
}
