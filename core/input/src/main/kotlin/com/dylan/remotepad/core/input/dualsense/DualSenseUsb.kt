package com.dylan.remotepad.core.input.dualsense

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log

/** USB 上的 DualSense 狀態（02 §6）。 */
sealed interface DualSenseUsbState {
    /** 沒接、或接的不是 DualSense。 */
    data object Absent : DualSenseUsbState

    /** 接了但還沒取得權限；UI 要提供一顆按鈕去要。 */
    data object PermissionRequired : DualSenseUsbState

    /** 取得了權限但介面打不開——多半是被系統的 HID 驅動佔住（02 §6 要求提示這一種）。 */
    data object InterfaceBusy : DualSenseUsbState

    /** 可以送效果了。 */
    data object Ready : DualSenseUsbState
}

/**
 * DualSense 的 USB HID 輸出（02 §6）。
 *
 * 主機端的自適應扳機與觸覺只走 USB：先在控制通道送出 `ENABLE_DUALSENSE_FEATURES`，主機才會
 * 下發效果事件；app 這一側再把事件寫成 HID 輸出報告。
 *
 * 這個類別刻意**不丟例外**：USB 的每一步（取得權限、claim 介面、bulk transfer）在真實裝置上
 * 都會失敗，而失敗的原因對使用者來說只分成三種（沒接、沒授權、被系統佔住），全部用
 * [DualSenseUsbState] 表達。丟例外只會讓呼叫端多一層沒意義的 try/catch。
 *
 * 執行緒：`send` 會在原生事件回呼所在的執行緒被呼叫，所以內部自己同步；一次 transfer 的
 * 逾時設得很短（[TRANSFER_TIMEOUT_MS]），不讓串流的熱路徑被 USB 拖住。
 */
class DualSenseUsb private constructor(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val endpoint: UsbEndpoint,
    private val usbInterface: UsbInterface,
) {

    private val lock = Any()
    private var closed = false

    /** 送一份效果報告；成功回 true。任何失敗都只記 log，不打斷串流。 */
    fun send(report: DualSenseReport): Boolean = send(report.toByteArray())

    private fun send(bytes: ByteArray): Boolean = synchronized(lock) {
        if (closed) return false
        val sent = runCatching {
            connection.bulkTransfer(endpoint, bytes, bytes.size, TRANSFER_TIMEOUT_MS)
        }.getOrDefault(-1)
        if (sent < 0) {
            Log.w(TAG, "DualSense output report failed (sent=$sent)")
            return false
        }
        true
    }

    fun close() {
        val toClose = synchronized(lock) {
            if (closed) return
            closed = true
            true
        }
        if (!toClose) return
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    companion object {
        private const val TAG = "RemotePadDualSense"

        /** Sony 的 USB vendor id。 */
        const val VENDOR_SONY: Int = 0x054C

        /** DualSense。 */
        const val PRODUCT_DUALSENSE: Int = 0x0CE6

        /** DualSense Edge。 */
        const val PRODUCT_DUALSENSE_EDGE: Int = 0x0DF2

        /** 一次 HID 輸出的等待上限；串流的熱路徑不能被 USB 拖住。 */
        private const val TRANSFER_TIMEOUT_MS = 50

        /** 要求權限用的 action（Android 會把結果廣播回來）。 */
        const val ACTION_USB_PERMISSION: String = "com.relaypad.remoteplay.app.USB_PERMISSION"

        fun isDualSense(device: UsbDevice?): Boolean =
            device?.vendorId == VENDOR_SONY &&
                (device.productId == PRODUCT_DUALSENSE || device.productId == PRODUCT_DUALSENSE_EDGE)

        /** 目前接上的 DualSense；沒有就回 null。列舉不需要權限。 */
        fun find(context: Context): UsbDevice? {
            val manager = context.getSystemService(UsbManager::class.java) ?: return null
            return manager.deviceList.values.firstOrNull { isDualSense(it) }
        }

        fun hasPermission(context: Context, device: UsbDevice): Boolean {
            val manager = context.getSystemService(UsbManager::class.java) ?: return false
            return manager.hasPermission(device)
        }

        /** 要求權限用的 PendingIntent；由 UI 層拿去呼叫 `UsbManager.requestPermission`。 */
        fun permissionIntent(context: Context): PendingIntent {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            return PendingIntent.getBroadcast(
                context,
                0,
                Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                flags or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        /**
         * 打開裝置並 claim 出可以寫的那個介面。
         *
         * 找不到 interrupt OUT 端點、或 claim 失敗（被系統 HID 驅動佔住）都回 null；
         * 呼叫端據此顯示 [DualSenseUsbState.InterfaceBusy]。
         */
        fun open(context: Context, device: UsbDevice): DualSenseUsb? {
            val manager = context.getSystemService(UsbManager::class.java) ?: return null
            if (!manager.hasPermission(device)) return null

            val target = findWritableInterface(device) ?: run {
                Log.w(TAG, "no interrupt OUT endpoint on the DualSense")
                return null
            }
            val connection = runCatching { manager.openDevice(device) }.getOrNull() ?: run {
                Log.w(TAG, "openDevice failed")
                return null
            }
            if (!runCatching { connection.claimInterface(target.first, true) }.getOrDefault(false)) {
                Log.w(TAG, "claimInterface failed - the kernel HID driver probably holds it")
                runCatching { connection.close() }
                return null
            }
            return DualSenseUsb(device, connection, target.second, target.first)
        }

        /** 第一個有 interrupt OUT 端點的介面。DualSense 上那是 HID 介面。 */
        private fun findWritableInterface(device: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
            for (index in 0 until device.interfaceCount) {
                val candidate = device.getInterface(index)
                for (endpointIndex in 0 until candidate.endpointCount) {
                    val endpoint = candidate.getEndpoint(endpointIndex)
                    if (endpoint.direction == UsbConstants.USB_DIR_OUT &&
                        endpoint.type == UsbConstants.USB_ENDPOINT_XFER_INT
                    ) {
                        return candidate to endpoint
                    }
                }
            }
            // 有些韌體把輸出端點宣告成 bulk 而不是 interrupt
            for (index in 0 until device.interfaceCount) {
                val candidate = device.getInterface(index)
                for (endpointIndex in 0 until candidate.endpointCount) {
                    val endpoint = candidate.getEndpoint(endpointIndex)
                    if (endpoint.direction == UsbConstants.USB_DIR_OUT) return candidate to endpoint
                }
            }
            return null
        }
    }
}
