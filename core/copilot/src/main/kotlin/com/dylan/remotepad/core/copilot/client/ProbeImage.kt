package com.dylan.remotepad.core.copilot.client

import android.graphics.Bitmap
import android.graphics.Color
import com.dylan.remotepad.core.copilot.frame.FrameEncoder

/** 測試連線用的 64×36 純色圖（橘色），回覆裡出現顏色字眼就代表影像真的送到了。 */
internal object ProbeImage {
    const val WIDTH = 64
    const val HEIGHT = 36

    fun frame(): CopilotFrame {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(0xFF, 0x77, 0x18))
        return FrameEncoder.encodeBlocking(bitmap)
    }
}
