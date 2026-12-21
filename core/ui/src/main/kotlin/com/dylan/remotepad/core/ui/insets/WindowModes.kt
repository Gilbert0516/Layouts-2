package com.dylan.remotepad.core.ui.insets

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.MultiWindowModeChangedInfo
import androidx.core.app.OnMultiWindowModeChangedProvider
import androidx.core.app.OnPictureInPictureModeChangedProvider
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer

/**
 * 目前是不是在子母畫面（PiP）小窗裡（01 §4.3）。
 *
 * 不從 `LocalConfiguration` 推：進出 PiP 時設定變更與模式回呼的先後在各版本不一致，
 * 用尺寸猜會在轉場那一兩幀猜錯，互動 UI 閃一下。直接聽 Activity 的模式回呼。
 */
@Composable
fun rememberIsInPictureInPictureMode(): Boolean {
    val activity = LocalContext.current.findActivity()
    var inPip by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity) {
        val provider = activity as? OnPictureInPictureModeChangedProvider
            ?: return@DisposableEffect onDispose {}
        val listener = Consumer<PictureInPictureModeChangedInfo> { info ->
            inPip = info.isInPictureInPictureMode
        }
        provider.addOnPictureInPictureModeChangedListener(listener)
        onDispose { provider.removeOnPictureInPictureModeChangedListener(listener) }
    }
    return inPip
}

/**
 * 目前是不是在多視窗（分割畫面、自由視窗、PiP 也算）裡。
 *
 * 沉浸頁用它決定要不要隱藏系統列：多視窗下系統不讓單一視窗把系統列藏掉，硬藏只會
 * 讓系統列反覆出現又消失。
 */
@Composable
fun rememberIsInMultiWindowMode(): Boolean {
    val activity = LocalContext.current.findActivity()
    var inMultiWindow by remember(activity) { mutableStateOf(activity?.isInMultiWindowMode == true) }
    DisposableEffect(activity) {
        val provider = activity as? OnMultiWindowModeChangedProvider
            ?: return@DisposableEffect onDispose {}
        val listener = Consumer<MultiWindowModeChangedInfo> { info ->
            inMultiWindow = info.isInMultiWindowMode
        }
        provider.addOnMultiWindowModeChangedListener(listener)
        onDispose { provider.removeOnMultiWindowModeChangedListener(listener) }
    }
    return inMultiWindow
}
