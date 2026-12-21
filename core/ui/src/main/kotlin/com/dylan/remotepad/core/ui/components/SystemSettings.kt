package com.dylan.remotepad.core.ui.components

import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * 跳系統設定的兩個入口（01 §4.5 修法按鈕用）。
 *
 * 有些 ROM 沒有這些 Activity，也有些會擋外部啟動，所以每一層都要能退：
 * 專用頁 → 設定首頁 → 什麼都不做。呼叫端不需要處理例外。
 */
fun openVpnSettings(context: Context): Boolean =
    startSettings(context, Settings.ACTION_VPN_SETTINGS) || openSettings(context)

fun openWifiSettings(context: Context): Boolean =
    startSettings(context, Settings.ACTION_WIFI_SETTINGS) || openSettings(context)

private fun openSettings(context: Context): Boolean = startSettings(context, Settings.ACTION_SETTINGS)

private fun startSettings(context: Context, action: String): Boolean = runCatching {
    context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
}.getOrDefault(false)
