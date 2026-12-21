package com.dylan.remotepad.core.live.engine.camera

import android.view.Surface

/**
 * 鏡頭畫面該轉幾度、要不要再鏡像（docs/28 §7.5）。純函式，不碰 CameraX。
 *
 * 背景：鏡頭直接畫進 SurfaceTexture 時，相機服務會把「感光元件方向 → 裝置自然方向」的旋轉
 * （前鏡頭再加一次水平翻轉）寫進 buffer 的 transform，`SurfaceTexture.getTransformMatrix`
 * 拿到的矩陣就含這一段；CameraX 用 `TransformationInfo.hasCameraTransform() == true` 表示這種情況。
 * 合成器的鏡頭取樣是「先做我們給的旋轉鏡像，再乘 SurfaceTexture 的矩陣」（`video/TexMatrices`），
 * 所以我們給的角度是**乘完 SurfaceTexture 矩陣之後還差多少**，跟 CameraX 的 PreviewView 對
 * TextureView 做的補正一樣（`PreviewTransformation.getRemainingRotationDegrees`）：
 *
 * - 有 camera transform：只差螢幕相對自然方向的旋轉，補 `-displayRotation`
 * - 沒有（中間有 GL 處理過，這裡不會發生，保險）：整段都要自己轉，用 CameraX 算好的 rotationDegrees
 */
internal object CameraRotation {

    /**
     * @param transformRotationDegrees `TransformationInfo.getRotationDegrees()`：原始 buffer 轉到目標方向要順時針轉幾度
     * @param hasCameraTransform `TransformationInfo.hasCameraTransform()`
     * @param displayRotationDegrees 螢幕目前相對自然方向的旋轉（[surfaceRotationToDegrees] 換算過的）
     * @return 給 `LiveCompositor.openCameraInput` 的 rotationDegrees（0／90／180／270）
     */
    fun compositorRotation(
        transformRotationDegrees: Int,
        hasCameraTransform: Boolean,
        displayRotationDegrees: Int,
    ): Int = if (hasCameraTransform) {
        normalize(360 - normalize(displayRotationDegrees))
    } else {
        normalize(transformRotationDegrees)
    }

    /**
     * 乘完 SurfaceTexture 的矩陣之後，畫面是不是已經被翻成自拍那種鏡像。
     *
     * 前鏡頭直接接 Surface 時相機服務會加水平翻轉（TextureView 直接接 Camera2 的前鏡頭預覽本來就是
     * 鏡像的），後鏡頭與外接鏡頭不會。
     */
    fun isPreMirrored(front: Boolean, hasCameraTransform: Boolean): Boolean = front && hasCameraTransform

    /** `Surface.ROTATION_*` 換成角度。 */
    fun surfaceRotationToDegrees(rotation: Int): Int = when (rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    private fun normalize(degrees: Int): Int = ((degrees % 360) + 360) % 360
}
