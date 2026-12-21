package com.dylan.remotepad.feature.stream.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.Surface
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.media.StreamSurfaceView
import com.dylan.remotepad.core.media.VideoScaleMode
import com.dylan.remotepad.core.media.VideoSize
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * 串流畫面（02 §4 直出路徑）。量測與 SurfaceHolder 都在 core-media 的 [StreamSurfaceView]，
 * 這一層只是 Compose 包裝（core-media 沒有 Compose 依賴）。
 *
 * @param onViewReady 交出 View 本身，供 `PixelCopy` 截圖；離開組合時回傳 null。
 *
 * 公開給 feature-tv：TV 串流頁沿用同一個畫面層，只換外圍的 UI（docs/11 批次 9）。
 */
@Composable
fun StreamSurface(
    onSurfaceAvailable: (Surface) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    scaling: VideoScaling,
    aspectRatio: Float,
    modifier: Modifier = Modifier,
    onViewReady: (StreamSurfaceView?) -> Unit = {},
) {
    // 等比置中由 Compose 決定框，不靠 SurfaceView.onMeasure 把自己縮小：
    // AndroidView 會把子 View 擺在左上角，縮小的畫面不會置中（實機回報「比例沒適配」）。
    // 框已經是對的比例之後，View 只要填滿它就好，所以 FIT 在 View 那層走 STRETCH。
    val ratio = if (aspectRatio > 0f) aspectRatio else VideoSize.DEFAULT_ASPECT_RATIO
    val sizeModifier = when (scaling) {
        VideoScaling.FIT -> Modifier.aspectRatio(ratio)
        VideoScaling.STRETCH, VideoScaling.CROP -> Modifier.fillMaxSize()
    }
    AndroidView(
        modifier = modifier.then(sizeModifier),
        factory = { context ->
            StreamSurfaceView(context).apply {
                this.aspectRatio = aspectRatio
                this.scaleMode = scaling.toScaleMode()
                this.onSurfaceAvailable = onSurfaceAvailable
                this.onSurfaceDestroyed = onSurfaceDestroyed
                onViewReady(this)
            }
        },
        update = { view ->
            view.aspectRatio = aspectRatio
            view.scaleMode = scaling.toScaleMode()
            view.onSurfaceAvailable = onSurfaceAvailable
            view.onSurfaceDestroyed = onSurfaceDestroyed
            onViewReady(view)
        },
        onRelease = { view ->
            view.onSurfaceAvailable = null
            view.onSurfaceDestroyed = null
            onViewReady(null)
        },
    )
}

/**
 * FIT 在 View 那層是「填滿給定的框」：框本身已經由 Compose 套上正確比例。
 * CROP 仍然要 View 自己放大（Compose 沒有等比放大到蓋滿的 modifier）。
 */
internal fun VideoScaling.toScaleMode(): VideoScaleMode = when (this) {
    VideoScaling.FIT -> VideoScaleMode.STRETCH
    VideoScaling.STRETCH -> VideoScaleMode.STRETCH
    VideoScaling.CROP -> VideoScaleMode.CROP
}

/**
 * 截圖（01 §5.3 快捷面板）。
 *
 * `SurfaceView` 的內容畫不進 Canvas，只能用 [PixelCopy] 從 Surface 取。
 * API 29 以上寫進 MediaStore 的 Pictures／<app 名>，26 到 28 寫進 app 自己的外部目錄，
 * 兩條路徑都不需要儲存權限。
 *
 * @return 是否成功存檔。
 */
internal suspend fun captureStreamShot(context: Context, view: StreamSurfaceView): File? {
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0) return null
    val bitmap = captureBitmap(view, width, height) ?: return null

    val saved = withContext(Dispatchers.IO) { saveToPictures(context, bitmap) }
    // 分享用的那一份另外寫進快取：MediaStore 的項目在 API 29 以下是 app 私有檔案，拿不到
    // 別人也讀得到的 Uri（01 §4.3 的「截圖附進反饋郵件」要用）
    val shareable = if (saved) withContext(Dispatchers.IO) { saveForSharing(context, bitmap) } else null
    bitmap.recycle()
    return shareable
}

/**
 * 把串流畫面拷進一張 [width]×[height] 的 ARGB_8888 bitmap（docs/23/06 §3.1）。
 *
 * PixelCopy 會自己把 Surface 的內容縮放到目標尺寸，所以 AI 提問取 768×432 的縮圖不必先拷全尺寸。
 * FSR 路徑與直出路徑的輸出都是這個 View 的 Surface，拿到的就是畫面上看到的那一幀。
 * 請求在主執行緒發（要碰 View 的 Surface），回呼在專用的背景執行緒，主執行緒不等。
 *
 * @return View 沒附著、Surface 無效、還沒有畫面或拷貝失敗時回 null。
 */
internal suspend fun captureBitmap(view: StreamSurfaceView, width: Int, height: Int): Bitmap? {
    if (width <= 0 || height <= 0) return null
    return withContext(Dispatchers.Main.immediate) {
        if (!view.isAttachedToWindow) return@withContext null
        val surface = view.holder.surface
        if (surface == null || !surface.isValid) return@withContext null
        val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull()
            ?: return@withContext null
        val copied = suspendCancellableCoroutine { continuation ->
            try {
                PixelCopy.request(
                    view,
                    bitmap,
                    { result -> if (continuation.isActive) continuation.resume(result == PixelCopy.SUCCESS) },
                    pixelCopyHandler,
                )
            } catch (e: IllegalArgumentException) {
                // Surface 在檢查之後、請求之前剛好被銷毀
                if (continuation.isActive) continuation.resume(false)
            }
        }
        if (copied) {
            bitmap
        } else {
            bitmap.recycle()
            null
        }
    }
}

/** PixelCopy 回呼用的背景執行緒；整個行程共用一條，第一次取幀時才建。 */
private val pixelCopyHandler: Handler by lazy {
    val thread = HandlerThread("StreamPixelCopy").apply { start() }
    Handler(thread.looper)
}

/** 寫一份快取副本給 FileProvider 分享；失敗回 null（截圖本身還是成功的）。 */
private fun saveForSharing(context: Context, bitmap: Bitmap): File? = runCatching {
    val dir = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
    // 只留最近幾張：這些是給使用者馬上分享用的，不需要長期佔空間
    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_SHOTS)?.forEach { it.delete() }
    val stamp = SimpleDateFormat(FILE_TIME_PATTERN, Locale.US).format(Date())
    val file = File(dir, "${albumName(context)}_$stamp.png")
    FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    file
}.getOrNull()

/**
 * 把截圖丟進分享面板（使用者可以選 Gmail 等，附件就直接帶上）。
 *
 * 用 ACTION_SEND 而不是 ACTION_SENDTO：後者（mailto）**不能帶附件**，而這個功能的整個目的
 * 就是讓使用者把畫面連同診斷資訊一起寄出去。
 */
internal fun shareShot(context: Context, file: File) {
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = MIME_PNG
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, null)) }
}

private fun saveToPictures(context: Context, bitmap: Bitmap): Boolean {
    val album = albumName(context)
    val stamp = SimpleDateFormat(FILE_TIME_PATTERN, Locale.US).format(Date())
    val fileName = "${album}_$stamp.png"
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        saveToMediaStore(context, bitmap, album, fileName)
    } else {
        saveToAppPictures(context, bitmap, fileName)
    }
}

private fun saveToMediaStore(context: Context, bitmap: Bitmap, album: String, fileName: String): Boolean {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, MIME_PNG)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$album")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = runCatching { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }
        .getOrNull() ?: return false
    val written = runCatching {
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) } ?: false
    }.getOrDefault(false)
    if (!written) {
        runCatching { resolver.delete(uri, null, null) }
        return false
    }
    val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
    runCatching { resolver.update(uri, done, null, null) }
    return true
}

private fun saveToAppPictures(context: Context, bitmap: Bitmap, fileName: String): Boolean {
    val directory = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: return false
    if (!directory.exists() && !directory.mkdirs()) return false
    val file = File(directory, fileName)
    return runCatching {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    }.getOrDefault(false)
}

/**
 * 相簿名稱取 app 自己的標籤，不寫死字串（feature 模組看不到 app 的 `R.string.app_name`，
 * 用 `ApplicationInfo.loadLabel` 取的是同一份資源）。
 */
private fun albumName(context: Context): String {
    val label = runCatching { context.applicationInfo.loadLabel(context.packageManager).toString() }.getOrDefault("")
    return label.filter { it.isLetterOrDigit() }.ifBlank { FALLBACK_ALBUM }
}

private const val MIME_PNG = "image/png"
private const val PNG_QUALITY = 100
private const val FILE_TIME_PATTERN = "yyyyMMdd_HHmmss"

/** 分享用快取副本的目錄與保留張數。 */
private const val SHARE_DIR = "shots"
private const val KEEP_SHOTS = 3
private const val FALLBACK_ALBUM = "Capture"
