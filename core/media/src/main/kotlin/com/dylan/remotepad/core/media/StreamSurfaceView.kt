package com.dylan.remotepad.core.media

import android.content.Context
import android.util.AttributeSet
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView

/** 畫面比例模式（01 §4.3）。 */
enum class VideoScaleMode {
    /** 等比置中，四周留黑邊。 */
    FIT,

    /** 拉滿父容器，不保持比例。 */
    STRETCH,

    /** 等比放大到蓋滿父容器，超出的部分由父容器裁切。 */
    CROP,
}

/**
 * 串流畫面（01 §4.3）。
 *
 * 三種比例：[VideoScaleMode.FIT] 等比置中、[VideoScaleMode.STRETCH] 填滿、
 * [VideoScaleMode.CROP] 等比放大蓋滿。
 * CROP 以 `setScaleX/Y` 放大（02 §4：比例在 Surface 層以縮放處理，不重新編碼），
 * 量測仍然等於父容器，因此在 Compose 的 `AndroidView` + `clipToBounds()` 下會被正確裁切。
 * Compose 端的包裝在 feature-stream 的 StreamSurface（core-media 沒有 Compose 依賴）。
 */
class StreamSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs) {

    /** 畫面寬高比，預設 16:9。 */
    var aspectRatio: Float = DEFAULT_ASPECT_RATIO
        set(value) {
            if (value > 0f && value != field) {
                field = value
                requestLayout()
            }
        }

    /** 畫面比例模式，預設等比置中。 */
    var scaleMode: VideoScaleMode = VideoScaleMode.FIT
        set(value) {
            if (value != field) {
                field = value
                requestLayout()
            }
        }

    /** Surface 可用（含尺寸變更後重新可用）。在主執行緒回呼。 */
    var onSurfaceAvailable: ((Surface) -> Unit)? = null

    /** Surface 即將銷毀，必須在回呼返回前停止使用。 */
    var onSurfaceDestroyed: (() -> Unit)? = null

    init {
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                onSurfaceAvailable?.invoke(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                onSurfaceAvailable?.invoke(holder.surface)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                onSurfaceDestroyed?.invoke()
            }
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val availableHeight = MeasureSpec.getSize(heightMeasureSpec)
        if (availableWidth <= 0 || availableHeight <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            resetScale()
            return
        }

        when (scaleMode) {
            VideoScaleMode.FIT -> {
                val byWidth = (availableWidth / aspectRatio).toInt()
                val width: Int
                val height: Int
                if (byWidth <= availableHeight) {
                    width = availableWidth
                    height = byWidth
                } else {
                    width = (availableHeight * aspectRatio).toInt()
                    height = availableHeight
                }
                setMeasuredDimension(width, height)
                resetScale()
            }

            VideoScaleMode.STRETCH -> {
                setMeasuredDimension(availableWidth, availableHeight)
                resetScale()
            }

            VideoScaleMode.CROP -> {
                // 量測填滿父容器（畫面被拉伸），再以縮放把比例還原並蓋滿，超出的由父容器裁切
                setMeasuredDimension(availableWidth, availableHeight)
                applyCropScale(availableWidth, availableHeight)
            }
        }
    }

    private fun resetScale() {
        if (scaleX != 1f) scaleX = 1f
        if (scaleY != 1f) scaleY = 1f
    }

    private fun applyCropScale(width: Int, height: Int) {
        val parentRatio = width.toFloat() / height.toFloat()
        // 父容器比畫面窄：橫向放大；否則縱向放大
        val targetScaleX = if (parentRatio < aspectRatio) aspectRatio / parentRatio else 1f
        val targetScaleY = if (parentRatio < aspectRatio) 1f else parentRatio / aspectRatio
        if (scaleX != targetScaleX) scaleX = targetScaleX
        if (scaleY != targetScaleY) scaleY = targetScaleY
    }

    private companion object {
        const val DEFAULT_ASPECT_RATIO = 16f / 9f
    }
}
