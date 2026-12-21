package com.dylan.remotepad.core.net.local

import android.bluetooth.BluetoothManager
import android.content.Context
import android.view.InputDevice

/**
 * 藍牙干擾判定所需的兩件事（01 §4.5 最後一列）。
 *
 * 藍牙與 2.4GHz Wi‑Fi 共用頻段；開著卻沒有手柄連著時純粹是干擾源。
 */
data class BluetoothStatus(
    val enabled: Boolean,
    /** 目前有實體手柄接著（藍牙或 USB 都算）。 */
    val gamepadConnected: Boolean,
) {
    companion object {
        val Unknown: BluetoothStatus = BluetoothStatus(enabled = false, gamepadConnected = false)
    }
}

/**
 * 讀藍牙開關與是否有實體手柄。
 *
 * API 31 起 `BluetoothAdapter.isEnabled` 不需要 runtime 權限；26 到 30 靠 manifest 的
 * `BLUETOOTH`（`maxSdkVersion="30"`）。讀不到就當作關著，不丟例外。
 */
fun currentBluetoothStatus(context: Context): BluetoothStatus = runCatching {
    val manager = context.getSystemService(BluetoothManager::class.java)
    val enabled = manager?.adapter?.isEnabled == true
    BluetoothStatus(enabled = enabled, gamepadConnected = hasPhysicalGamepad())
}.getOrDefault(BluetoothStatus.Unknown)

/** 是否有實體手柄接著（`SOURCE_GAMEPAD` 或 `SOURCE_JOYSTICK`）。 */
fun hasPhysicalGamepad(): Boolean = runCatching {
    InputDevice.getDeviceIds().any { id ->
        val sources = InputDevice.getDevice(id)?.sources ?: return@any false
        sources.hasSource(InputDevice.SOURCE_GAMEPAD) || sources.hasSource(InputDevice.SOURCE_JOYSTICK)
    }
}.getOrDefault(false)

private fun Int.hasSource(source: Int): Boolean = (this and source) == source
