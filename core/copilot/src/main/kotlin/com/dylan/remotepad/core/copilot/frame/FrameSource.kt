package com.dylan.remotepad.core.copilot.frame

import android.graphics.Bitmap

/**
 * 畫面來源（docs/23/06 §3.1）。串流頁以 PixelCopy 實作；[maxWidth]×[maxHeight] 是目標上限，
 * 實作可以直接拷進這個尺寸的 bitmap（PixelCopy 會自己縮放）。不在串流中回 null。
 */
fun interface FrameSource {
    suspend fun capture(maxWidth: Int, maxHeight: Int): Bitmap?
}
