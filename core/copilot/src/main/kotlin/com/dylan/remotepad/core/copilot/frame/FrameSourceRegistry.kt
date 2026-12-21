package com.dylan.remotepad.core.copilot.frame

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 目前的畫面來源（docs/23/06 §3.1）。串流頁進入時 [set]、離開時 [clear]；
 * 提問與演示工具都從這裡拿幀，不直接認識串流頁。
 */
@Singleton
class FrameSourceRegistry @Inject constructor() {

    private val source = MutableStateFlow<FrameSource?>(null)

    val available: StateFlow<FrameSource?> = source.asStateFlow()

    fun set(frameSource: FrameSource) {
        source.value = frameSource
    }

    /** 只有還是同一個來源時才清掉，避免後進的頁面被先離開的頁面清空。 */
    fun clear(frameSource: FrameSource) {
        source.compareAndSet(frameSource, null)
    }

    suspend fun captureBitmap(
        maxWidth: Int = FrameEncoder.DEFAULT_WIDTH,
        maxHeight: Int = FrameEncoder.DEFAULT_HEIGHT,
    ): Bitmap? = source.value?.capture(maxWidth, maxHeight)
}
