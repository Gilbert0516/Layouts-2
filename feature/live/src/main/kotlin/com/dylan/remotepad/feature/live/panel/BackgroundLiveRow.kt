package com.dylan.remotepad.feature.live.panel

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveToggleRow
import kotlinx.coroutines.delay

/**
 * 「螢幕關閉時繼續直播」（docs/28 §7.8 第二段、L9）。`LiveBackgroundControl.available` 為 false 時整列不畫：
 * 遠端開關關著、或這一版 manifest 沒宣告前景服務（現在就是這樣），使用者完全看不到這個選項。
 *
 * 打開時 Android 13 以上要通知權限才看得到常駐通知（時長與結束鍵）；沒給也照樣能熄屏直播，
 * 所以只在使用者剛打開的那一下問一次，之後改成一句說明加「允許」，不反覆跳系統對話框。
 */
@Composable
internal fun BackgroundLiveRow(viewModel: LivePanelViewModel) {
    val available by viewModel.backgroundAvailable.collectAsStateWithLifecycle()
    if (!available) return
    val enabled by viewModel.backgroundEnabled.collectAsStateWithLifecycle()
    val needsPermission by viewModel.needsNotificationPermission.collectAsStateWithLifecycle()
    var askAfterEnable by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onNotificationPermissionResult(granted)
    }
    val request = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
    // 打開之後 needsNotificationPermission 才會跟著變（協調器那邊算），等它變成 true 再問；
    // 一會兒都沒變（早就有權限）就不等了
    LaunchedEffect(askAfterEnable, needsPermission) {
        if (!askAfterEnable) return@LaunchedEffect
        if (needsPermission) {
            askAfterEnable = false
            request()
        } else {
            delay(PERMISSION_WAIT_MS)
            askAfterEnable = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LiveToggleRow(
            title = stringResource(R.string.live_background_toggle),
            subtitle = stringResource(R.string.live_background_subtitle, stringResource(R.string.live_console_saver)),
            checked = enabled,
            onCheckedChange = { on ->
                viewModel.setBackgroundEnabled(on)
                askAfterEnable = on
            },
        )
        if (enabled && needsPermission && !askAfterEnable) {
            LiveBodyText(stringResource(R.string.live_background_notify), muted = false)
            TextActionButton(text = stringResource(R.string.live_background_allow), onClick = { request() })
        }
    }
}

private const val PERMISSION_WAIT_MS = 2_000L

/**
 * 開播前送標題或分類失敗的一句提示（docs/28 L6：失敗不擋開播，出一句提示）。
 * 從首頁或精靈開播時，送出結果回來那一刻那一頁已經不在了，所以由串流頁的疊層與導播台來講；
 * 幾秒後自己收起來，要再改就到狀態分頁。
 */
@Composable
internal fun BroadcastFailureBar(viewModel: LivePanelViewModel, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val failure by viewModel.broadcastFailure.collectAsStateWithLifecycle()
    val seq = failure ?: return
    LaunchedEffect(seq) {
        delay(FAILURE_BAR_MS)
        viewModel.clearBroadcastFailure()
    }
    com.dylan.remotepad.core.ui.components.RpSnackbar(
        text = stringResource(R.string.live_broadcast_failed),
        actionText = stringResource(R.string.live_action_close),
        onAction = viewModel::clearBroadcastFailure,
        modifier = modifier,
    )
}

private const val FAILURE_BAR_MS = 8_000L
