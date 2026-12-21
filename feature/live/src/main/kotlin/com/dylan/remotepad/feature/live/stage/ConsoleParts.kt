package com.dylan.remotepad.feature.live.stage

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.InputDevice
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.insets.findActivity
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.ui.GamepadIcon
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveDot
import com.dylan.remotepad.feature.live.ui.openSystemSettings
import com.dylan.remotepad.feature.live.ui.rememberElapsedMs

/**
 * 有沒有實體手把接在手機上（docs/28 §4.5「偵測到沒有實體手把時用一張卡片教怎麼接」）。
 * 聽 InputManager 的增減，藍牙手把連上或拔掉 USB 時卡片會自己出現或消失。
 */
@Composable
internal fun rememberHasGamepad(): Boolean {
    val context = LocalContext.current
    var connected by remember { mutableStateOf(context.hasGamepad()) }
    DisposableEffect(context) {
        val manager = context.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { connected = context.hasGamepad() }
            override fun onInputDeviceRemoved(deviceId: Int) { connected = context.hasGamepad() }
            override fun onInputDeviceChanged(deviceId: Int) { connected = context.hasGamepad() }
        }
        manager?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }
    return connected
}

private fun Context.hasGamepad(): Boolean = InputDevice.getDeviceIds().any { id ->
    val device = InputDevice.getDevice(id) ?: return@any false
    // 虛擬裝置（螢幕鍵盤、注入器）不算；SOURCE_GAMEPAD 是按鍵、SOURCE_JOYSTICK 是搖桿，有一個就算手把
    !device.isVirtual && (
        (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (device.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        )
}

/** 接手把引導卡：藍牙配對或 USB（docs/28 §7.7：方案 B 手把接手機轉發）。 */
@Composable
internal fun GamepadGuideCard(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(shapes.hairline, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GamepadIcon(color = colors.primaryBright)
            Text(
                text = stringResource(R.string.live_console_pad_title),
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
        }
        LiveBodyText(
            stringResource(R.string.live_console_pad_body, stringResource(R.string.live_capture_mode_name)),
            muted = false,
        )
        NoteBlock(stringResource(R.string.live_console_pad_bt))
        NoteBlock(stringResource(R.string.live_console_pad_usb))
        SecondaryButton(
            text = stringResource(R.string.live_console_pad_bt_action),
            onClick = { context.openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS) },
        )
    }
}

/**
 * 省電黑屏（docs/28 §4.5）：整個螢幕蓋黑、視窗亮度壓到最低，只留一顆小紅點與時長；點一下恢復。
 *
 * 用不搶焦點的 Popup 而不是 Dialog：Dialog 會拿走按鍵焦點，接在手機上的實體手把的按鍵事件
 * 就進不了串流頁的轉發，人在電視前會突然不能玩。亮度改的是 Activity 視窗，離開（恢復、
 * 結束直播、離開頁面）時還原成原本的值。
 */
@Composable
internal fun PowerSaveCover(startedAtElapsedMs: Long?, onWake: () -> Unit) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity?.window
        val previous = window?.attributes?.screenBrightness
        window?.setBrightness(MIN_BRIGHTNESS)
        onDispose { if (previous != null) window.setBrightness(previous) }
    }
    val configuration = LocalConfiguration.current
    val wakeLabel = stringResource(R.string.live_console_saver_wake_cd)
    Popup(
        popupPositionProvider = FullScreenPosition,
        onDismissRequest = onWake,
        properties = PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        Box(
            modifier = Modifier
                .size(configuration.screenWidthDp.dp * 2, configuration.screenHeightDp.dp * 2)
                // 沉浸頁底色（兩套主題都是近黑）：OLED 上幾乎等於關掉像素
                .background(RemotePadTheme.colors.immersiveBackground)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onWake,
                )
                .semantics { contentDescription = wakeLabel },
        ) {
            if (startedAtElapsedMs != null) {
                Row(
                    modifier = Modifier.padding(start = 28.dp, top = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LiveDot(color = RemotePadTheme.colors.error, size = 8.dp)
                    Text(
                        text = LiveFormat.duration(rememberElapsedMs(startedAtElapsedMs)),
                        style = RemotePadTheme.type.label,
                        color = RemotePadTheme.colors.textMuted,
                    )
                }
            }
        }
    }
}

private fun android.view.Window.setBrightness(value: Float) {
    val attrs = attributes
    attrs.screenBrightness = value
    attributes = attrs
}

/** 永遠擺在視窗左上角：省電黑屏要整面蓋住，不跟著導播台的位置走。 */
private object FullScreenPosition : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset.Zero
}

/**
 * 視窗亮度的下限。0 在部分機型會直接把背光關掉，看起來像當機；0.01 是看得到小紅點的最低值。
 * 這是亮度，不是顏色。
 */
private const val MIN_BRIGHTNESS = 0.01f
