package com.dylan.remotepad.feature.live.ui

import android.content.Context
import android.content.pm.PackageManager
import com.dylan.remotepad.core.ui.insets.findActivity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * 掃 QR 把電腦上的位址與金鑰傳到手機（docs/33 §4.4）。用 Google Code Scanner：掃描畫面是 Play 服務畫的，
 * app 不用宣告相機權限（docs/33 §6）。掃到的字串交給呼叫端走跟「貼上」同一條解析。
 *
 * 掃到的內容裡就是金鑰：不進 log、不進分析事件。
 */
internal sealed interface QrScanResult {
    data class Scanned(val raw: String) : QrScanResult

    /** 使用者自己關掉掃描畫面，不算錯。 */
    data object Cancelled : QrScanResult

    /** 掃描模組還沒下載好、Play 服務不能用，或叫不起掃描畫面。 */
    data object Unavailable : QrScanResult
}

/**
 * 要不要顯示「掃描 QR」：有相機、而且 Google Play 服務可用。沒有 Play 服務的裝置不出現這顆（照樣可以貼上）；
 * 判斷錯了也有 [QrScanResult.Unavailable] 兜底。
 */
internal fun Context.qrScanAvailable(): Boolean {
    val camera = runCatching { packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }.getOrDefault(false)
    if (!camera) return false
    return runCatching {
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(this) == ConnectionResult.SUCCESS
    }.getOrDefault(false)
}

/** 叫出掃描畫面；結果在主執行緒回呼一次。只掃 QR，開自動拉近（電腦螢幕上的 QR 常常拍得小）。 */
internal fun Context.startQrScan(onResult: (QrScanResult) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
        .enableAutoZoom()
        .build()
    val task = try {
        GmsBarcodeScanning.getClient(findActivity() ?: this, options).startScan()
    } catch (_: RuntimeException) {
        onResult(QrScanResult.Unavailable)
        return
    }
    task.addOnSuccessListener { barcode -> onResult(QrScanResult.Scanned(barcode.rawValue.orEmpty())) }
        .addOnCanceledListener { onResult(QrScanResult.Cancelled) }
        .addOnFailureListener { onResult(QrScanResult.Unavailable) }
}
