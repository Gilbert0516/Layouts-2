package com.dylan.remotepad.feature.controller.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * 這台裝置的電量百分比（0 到 100），量不到回 null。
 *
 * 沉浸頁看不到系統列，控制器／串流畫面又是會長時間開著螢幕的頁面，所以在 HUD 上顯示
 * 一次電量（參考畫面同位置）。用 `ACTION_BATTERY_CHANGED` 的 sticky broadcast：註冊時
 * 會立刻收到目前的值，不必等下一次變化，也不必要求任何權限。
 */
@Composable
fun rememberBatteryPercent(): Int? {
    val context = LocalContext.current
    var percent by remember { mutableIntStateOf(readBatteryPercent(context) ?: -1) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                percent = intent?.let(::percentOf) ?: -1
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return percent.takeIf { it in 0..100 }
}

private fun readBatteryPercent(context: Context): Int? =
    runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::percentOf)
    }.getOrNull()

private fun percentOf(intent: Intent): Int? {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    return level * 100 / scale
}
