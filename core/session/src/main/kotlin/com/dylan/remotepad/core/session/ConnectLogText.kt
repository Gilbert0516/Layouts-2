package com.dylan.remotepad.core.session

import androidx.annotation.StringRes

/**
 * 日誌事件的在地化文案（docs/16 §9 等待頁改版）。
 *
 * 文案放在 core-session 而不是 feature：免 PIN 註冊（feature-hosts）和遠端連線（feature-stream）
 * 刷的是同一組事件，04 §2.2 又不允許兩個 feature 互相依賴，放在事件定義旁邊最不會漏改。
 * core-session 沒有 Compose，這裡只挑字串資源，`stringResource` 由 UI 端呼叫。
 *
 * 有 detail 的事件分兩個版本：detail 缺席時不能把 `null` 印到畫面上，退回不帶佔位符的那句。
 */
@StringRes
fun ConnectLogEntry.textRes(): Int = when (kind) {
    ConnectLogKind.TOKEN_REFRESHED -> R.string.connect_log_token_refreshed
    ConnectLogKind.TOKEN_REUSED -> R.string.connect_log_token_reused
    ConnectLogKind.NAT_OK -> R.string.connect_log_nat_ok
    ConnectLogKind.NAT_STRICT -> R.string.connect_log_nat_strict
    ConnectLogKind.UPNP_SEARCHING -> R.string.connect_log_upnp_searching
    ConnectLogKind.UPNP_FOUND -> R.string.connect_log_upnp_found
    ConnectLogKind.UPNP_NOT_FOUND -> R.string.connect_log_upnp_not_found
    ConnectLogKind.UPNP_SKIPPED -> R.string.connect_log_upnp_skipped
    ConnectLogKind.PUBLIC_ADDRESS -> if (detail != null) {
        R.string.connect_log_public_address
    } else {
        R.string.connect_log_public_address_found
    }

    ConnectLogKind.SESSION_CREATED -> R.string.connect_log_session_created
    ConnectLogKind.CONSOLE_NOTIFIED -> R.string.connect_log_console_notified
    ConnectLogKind.WAITING_CONSOLE -> R.string.connect_log_waiting_console
    ConnectLogKind.CONSOLE_ANSWERED -> if (detail != null) {
        R.string.connect_log_console_answered_from
    } else {
        R.string.connect_log_console_answered
    }

    ConnectLogKind.CONNECTED -> R.string.connect_log_connected
    ConnectLogKind.RETRYING -> R.string.connect_log_retrying
    ConnectLogKind.REGISTERING -> R.string.connect_log_registering
    ConnectLogKind.REGISTERED -> if (detail != null) {
        R.string.connect_log_registered_with
    } else {
        R.string.connect_log_registered
    }

    ConnectLogKind.FAILED -> R.string.connect_log_failed
}

/**
 * 要填進 [textRes] 佔位符的值；選到的文案沒有佔位符時為 null。
 *
 * UI 端寫成 `textArgument?.let { stringResource(res, it) } ?: stringResource(res)`，
 * 不必自己記哪些事件有佔位符。
 */
val ConnectLogEntry.textArgument: String?
    get() = detail?.takeIf { kind in KindsWithDetail }

private val KindsWithDetail = setOf(
    ConnectLogKind.PUBLIC_ADDRESS,
    ConnectLogKind.CONSOLE_ANSWERED,
    ConnectLogKind.REGISTERED,
)
