package com.dylan.remotepad.feature.tv.input

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry

/**
 * 目前有沒有接上實體手柄，插拔時自動重組（01 §4.7：TV 沒有手柄就不能串流）。
 *
 * TV 首頁拿它禁用串流入口，串流頁拿它判斷要不要顯示「接上手柄後開始」。
 * 插拔訊號來自 [GamepadDeviceRegistry]，但「算不算手柄」改用 [GamepadDeviceRegistry.isFullController]：
 * 那份列舉連只有方向鍵的裝置也收，而 TV 遙控器正是那種裝置，照單全收的話永遠算「有手柄」。
 *
 * 初值先同步列舉一次：若從空清單起算，已經接著手柄的使用者會看到入口先灰一下才亮。
 */
@Composable
fun rememberHasGamepad(): Boolean {
    val context = LocalContext.current.applicationContext
    val registry = remember(context) { GamepadDeviceRegistry(context) }
    val initial = remember(registry) { registry.current() }
    val devices by registry.devices.collectAsStateWithLifecycle(initialValue = initial)
    return devices.any { GamepadDeviceRegistry.isFullController(it.deviceId) }
}
