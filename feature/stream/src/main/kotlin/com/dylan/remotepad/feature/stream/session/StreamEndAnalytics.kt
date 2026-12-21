package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.session.RemoteRoute
import com.dylan.remotepad.core.session.RemoteRouteTags

/**
 * 串流結束埋點的值（`stream_end`）。
 *
 * 格式 `<remote|local>|<結束原因>|<路由>|<代理>|<時長檔>`，例如
 * `remote|ctrl_unknown|vpn_no_bypass|proxy_auto|d<1m`。
 *
 * - 路由與代理兩欄直接用 [RemoteRouteTags.route]／[RemoteRouteTags.proxy]，與 `remote_route` 事件
 *   （[RemoteRouteTags.combined]）同一份實作：以前這裡另寫一份，代理的說法和 `remote_route` 不一致，
 *   兩個事件在後台對不起來；
 * - 本地會話沒有路由這回事，兩欄都填 `na`；
 * - 結束原因：從沒連上就離開的會話是 `abandoned`（見 `StreamSessionViewModel.CAUSE_ABANDONED`），
 *   不算進 `stopped`。
 *
 * 要回答的問題是「開 VPN 的人串流是不是特別短、特別常原因不明地斷」，所以時長只分三檔，
 * 不帶精確秒數。純函式，抽出來只為了好驗。
 */
internal object StreamEndAnalytics {

    fun value(remote: Boolean, cause: String, route: RemoteRoute?, durationMs: Long): String {
        val kind = if (remote) "remote" else "local"
        val routeTag = if (remote) RemoteRouteTags.route(route) else NOT_APPLICABLE
        val proxyTag = if (remote) RemoteRouteTags.proxy(route) else NOT_APPLICABLE
        return "$kind|$cause|$routeTag|$proxyTag|${durationTag(durationMs)}"
    }

    fun durationTag(durationMs: Long): String = when {
        durationMs < ONE_MINUTE_MS -> "d<1m"
        durationMs < TEN_MINUTES_MS -> "d1-10m"
        else -> "d10m+"
    }

    private const val NOT_APPLICABLE = "na"
    private const val ONE_MINUTE_MS = 60_000L
    private const val TEN_MINUTES_MS = 600_000L
}
