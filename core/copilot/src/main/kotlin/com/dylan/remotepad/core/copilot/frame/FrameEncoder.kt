package com.dylan.remotepad.core.copilot.frame

import android.graphics.Bitmap
import android.util.Base64
import com.dylan.remotepad.core.copilot.client.CopilotFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** Bitmap → JPEG q70 → base64（docs/23/06 §3.1）。768×432 約 40 到 60 KB。 */
object FrameEncoder {
    const val DEFAULT_WIDTH: Int = 768
    const val DEFAULT_HEIGHT: Int = 432
    const val JPEG_QUALITY: Int = 70

    suspend fun encode(bitmap: Bitmap, quality: Int = JPEG_QUALITY): CopilotFrame =
        withContext(Dispatchers.Default) { encodeBlocking(bitmap, quality) }

    fun encodeBlocking(bitmap: Bitmap, quality: Int = JPEG_QUALITY): CopilotFrame {
        val out = ByteArrayOutputStream(64 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return CopilotFrame(
            jpegBase64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP),
            width = bitmap.width,
            height = bitmap.height,
        )
    }

    /**
     * 兩張圖是不是幾乎一樣（按下與放開各取一幀時，相同就只送一張）。
     * 取 32×18 灰階的平均絕對差，門檻 [threshold]（0 到 255）。
     */
    fun similar(a: Bitmap, b: Bitmap, threshold: Int = 6): Boolean {
        val sa = Bitmap.createScaledBitmap(a, 32, 18, true)
        val sb = Bitmap.createScaledBitmap(b, 32, 18, true)
        var sum = 0L
        for (y in 0 until 18) for (x in 0 until 32) {
            sum += abs(gray(sa.getPixel(x, y)) - gray(sb.getPixel(x, y)))
        }
        if (sa !== a) sa.recycle()
        if (sb !== b) sb.recycle()
        return sum / (32 * 18) <= threshold
    }

    private fun gray(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val bl = argb and 0xFF
        return (r * 299 + g * 587 + bl * 114) / 1000
    }
}
