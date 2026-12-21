package com.dylan.remotepad.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.PsnManualProxy
import com.dylan.remotepad.core.data.prefs.PsnProxyMode
import com.dylan.remotepad.core.data.prefs.PsnProxyType
import com.dylan.remotepad.core.net.route.PsnReachVerdict
import com.dylan.remotepad.core.net.route.toSignalProxy
import com.dylan.remotepad.core.session.SignalProxy
import com.dylan.remotepad.core.ui.components.RpCheckIcon
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/** 設定頁那一列的摘要：「自動」「關閉」或手動的 `http://127.0.0.1:7890`。 */
@Composable
internal fun psnProxySummary(mode: PsnProxyMode, manual: PsnManualProxy): String = when (mode) {
    PsnProxyMode.AUTO -> stringResource(R.string.settings_psn_proxy_value_auto)
    PsnProxyMode.OFF -> stringResource(R.string.settings_psn_proxy_value_off)
    // 欄位不合格時 core-net 會當作沒設定而直連，摘要也照實寫「關閉」，不顯示一個不會生效的位址
    PsnProxyMode.MANUAL -> if (manual.isValid) {
        manual.toSignalProxy().display()
    } else {
        stringResource(R.string.settings_psn_proxy_value_off)
    }
}

/**
 * PSN 連線代理對話框：三種模式；手動時填類型、主機、埠，可偵測本機代理與測試連線。
 *
 * 編輯中的值只活在對話框裡，按「儲存」才寫回偏好：測試一個還沒確定的代理不該改到正在用的設定。
 *
 * 邊襯區：對話框視窗由系統讓開鍵盤與系統列（`Dialog` 預設 `decorFitsSystemWindows`），
 * 這裡只把內容限高並可捲動，橫屏或鍵盤彈出時按鈕列仍然看得到。
 */
@Composable
internal fun PsnProxyDialog(
    initialMode: PsnProxyMode,
    initialManual: PsnManualProxy,
    detect: ProxyDetectState,
    test: ProxyTestState,
    onDetect: () -> Unit,
    onDetectApplied: () -> Unit,
    onTest: (SignalProxy) -> Unit,
    onFieldsChanged: () -> Unit,
    onSave: (PsnProxyMode, PsnManualProxy) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(initialMode) }
    var type by rememberSaveable { mutableStateOf(initialManual.type) }
    var host by rememberSaveable { mutableStateOf(initialManual.host) }
    var port by rememberSaveable { mutableStateOf(initialManual.port.toString()) }
    var showErrors by rememberSaveable { mutableStateOf(false) }

    // 欄位一律經這裡改：值真的變了才通知外面清掉測試結果——那個結果講的是舊值，
    // 留著會讓人以為新填的代理也測過。不用 LaunchedEffect(type, host, port)：它在旋轉重建時
    // 也會跑一次，會把剛測完的結果無故清掉
    fun edit(newType: PsnProxyType = type, newHost: String = host, newPort: String = port) {
        if (newType == type && newHost == host && newPort == port) return
        type = newType
        host = newHost
        port = newPort
        onFieldsChanged()
    }

    // 偵測到就直接填進欄位：使用者要的是「幫我填好」，不是再抄一次。
    // 只套用一次（套完通知 ViewModel 標成已套用）：否則旋轉螢幕重建時這裡會再跑一次，
    // 把使用者在偵測之後手改的值又蓋回偵測結果
    LaunchedEffect(detect) {
        if (detect is ProxyDetectState.Found && !detect.applied) {
            edit(
                newType = if (detect.proxy.type == SignalProxy.Type.SOCKS5) PsnProxyType.SOCKS5 else PsnProxyType.HTTP,
                newHost = detect.proxy.host,
                newPort = detect.proxy.port.toString(),
            )
            showErrors = false
            onDetectApplied()
        }
    }

    // 主機欄先正規化（去協定、拆埠、去 IPv6 方括號），驗證與存檔都用正規化後的值
    val edited = PsnManualProxy.fromInput(type, host, port)
    val hostValid = PsnManualProxy.isValidHost(edited.host)
    val portValid = edited.port in PsnManualProxy.MIN_PORT..PsnManualProxy.MAX_PORT

    // 存檔或測試前把正規化的結果寫回欄位，使用者看得到實際用的是哪個值。
    // 不經 edit()：值的意思沒變，測試結果不該因此被清掉
    fun showNormalized() {
        host = edited.host
        if (portValid) port = edited.port.toString()
    }

    RpDialog(
        title = stringResource(R.string.settings_row_psn_proxy),
        text = stringResource(R.string.settings_psn_proxy_dialog_body),
        confirmText = stringResource(R.string.settings_psn_proxy_save),
        onConfirm = {
            if (mode == PsnProxyMode.MANUAL && !(hostValid && portValid)) {
                showErrors = true
            } else {
                onSave(mode, edited)
            }
        },
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.settings_psn_proxy_cancel),
        content = {
            val maxBody = (LocalConfiguration.current.screenHeightDp * BODY_HEIGHT_FRACTION).dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxBody)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_psn_proxy_vpn_tip),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = RemotePadTheme.colors.textMuted,
                )
                ModeRow(
                    title = stringResource(R.string.settings_psn_proxy_mode_auto),
                    subtitle = stringResource(R.string.settings_psn_proxy_mode_auto_subtitle),
                    selected = mode == PsnProxyMode.AUTO,
                    onClick = { mode = PsnProxyMode.AUTO },
                )
                ModeRow(
                    title = stringResource(R.string.settings_psn_proxy_mode_off),
                    subtitle = stringResource(R.string.settings_psn_proxy_mode_off_subtitle),
                    selected = mode == PsnProxyMode.OFF,
                    onClick = { mode = PsnProxyMode.OFF },
                )
                ModeRow(
                    title = stringResource(R.string.settings_psn_proxy_mode_manual),
                    subtitle = stringResource(R.string.settings_psn_proxy_mode_manual_subtitle),
                    selected = mode == PsnProxyMode.MANUAL,
                    onClick = { mode = PsnProxyMode.MANUAL },
                )
                if (mode == PsnProxyMode.MANUAL) {
                    ManualFields(
                        type = type,
                        host = host,
                        port = port,
                        hostError = showErrors && !hostValid,
                        portError = showErrors && !portValid,
                        onType = { edit(newType = it) },
                        onHost = { edit(newHost = it) },
                        onPort = { value -> edit(newPort = value.filter { it.isDigit() }.take(PORT_MAX_DIGITS)) },
                    )
                    ManualActions(
                        detect = detect,
                        test = test,
                        onDetect = onDetect,
                        onTest = {
                            if (hostValid && portValid) {
                                showNormalized()
                                onTest(edited.toSignalProxy())
                            } else {
                                showErrors = true
                            }
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun ModeRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    SettingRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        trailing = { if (selected) RpCheckIcon(color = RemotePadTheme.colors.primaryBright) },
    )
}

@Composable
private fun ManualFields(
    type: PsnProxyType,
    host: String,
    port: String,
    hostError: Boolean,
    portError: Boolean,
    onType: (PsnProxyType) -> Unit,
    onHost: (String) -> Unit,
    onPort: (String) -> Unit,
) {
    Text(
        text = displayCase(stringResource(R.string.settings_psn_proxy_type)),
        style = RemotePadTheme.type.label.localized(),
        color = RemotePadTheme.colors.textMuted,
    )
    // 協定名不翻譯（HTTP、SOCKS5 是協定名稱，不是文案）
    RpSegmented(
        segments = listOf(RpSegment(TYPE_LABEL_HTTP), RpSegment(TYPE_LABEL_SOCKS5)),
        selectedIndex = if (type == PsnProxyType.SOCKS5) 1 else 0,
        onSelect = { index -> onType(if (index == 1) PsnProxyType.SOCKS5 else PsnProxyType.HTTP) },
    )
    RpTextField(
        value = host,
        onValueChange = onHost,
        label = stringResource(R.string.settings_psn_proxy_host),
        placeholder = PsnManualProxy.DEFAULT_HOST,
        isError = hostError,
        errorText = stringResource(R.string.settings_psn_proxy_host_error),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
    )
    RpTextField(
        value = port,
        onValueChange = onPort,
        label = stringResource(R.string.settings_psn_proxy_port),
        placeholder = PsnManualProxy.DEFAULT_PORT.toString(),
        isError = portError,
        errorText = stringResource(R.string.settings_psn_proxy_port_error),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
    )
}

@Composable
private fun ManualActions(
    detect: ProxyDetectState,
    test: ProxyTestState,
    onDetect: () -> Unit,
    onTest: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val detecting = detect == ProxyDetectState.Running
        val testing = test == ProxyTestState.Running
        SecondaryButton(
            text = stringResource(
                if (detecting) R.string.settings_psn_proxy_detecting else R.string.settings_psn_proxy_detect,
            ),
            onClick = onDetect,
            enabled = !detecting,
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(
            text = stringResource(
                if (testing) R.string.settings_psn_proxy_testing else R.string.settings_psn_proxy_test,
            ),
            onClick = onTest,
            enabled = !testing,
            modifier = Modifier.weight(1f),
        )
    }
    when (detect) {
        is ProxyDetectState.Found -> Text(
            text = stringResource(R.string.settings_psn_proxy_detect_found, detect.proxy.display()),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = RemotePadTheme.colors.textSecondary,
        )
        ProxyDetectState.NotFound -> Text(
            text = stringResource(R.string.settings_psn_proxy_detect_none),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = RemotePadTheme.colors.textMuted,
        )
        ProxyDetectState.Idle, ProxyDetectState.Running -> Unit
    }
    if (test is ProxyTestState.Done) {
        val result = test.result
        val ms = result.slowestMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        // 狀態不能只靠顏色（05 §7）：StatusChip 一定帶文字
        when (result.verdict) {
            PsnReachVerdict.OK -> StatusChip(
                text = stringResource(R.string.settings_psn_proxy_test_ok, ms),
                status = RpStatus.READY,
            )
            PsnReachVerdict.SLOW -> StatusChip(
                text = stringResource(R.string.settings_psn_proxy_test_slow, ms),
                status = RpStatus.IDLE,
            )
            PsnReachVerdict.FAIL -> StatusChip(
                text = stringResource(R.string.settings_psn_proxy_test_fail),
                status = RpStatus.FAILED,
            )
        }
    }
}

/** 內容區最多佔螢幕高度的一半：再高的話橫屏時標題與按鈕列會被擠出去。 */
private const val BODY_HEIGHT_FRACTION = 0.5f

private const val PORT_MAX_DIGITS = 5
private const val TYPE_LABEL_HTTP = "HTTP"
private const val TYPE_LABEL_SOCKS5 = "SOCKS5"
