package com.dylan.remotepad.core.live.video

/**
 * 紋理座標用的 4×4 矩陣（column-major，跟 GL 與 `SurfaceTexture.getTransformMatrix` 同一種排法）。
 *
 * 不用 `android.opengl.Matrix`：這裡的東西要能在 JVM 單元測試裡驗，而且只會用到乘法與幾個固定的變換。
 * 所有函式都寫進呼叫端給的陣列，不配置。
 */
internal object TexMatrices {

    fun setIdentity(out: FloatArray) {
        for (i in 0 until 16) out[i] = 0f
        out[0] = 1f
        out[5] = 1f
        out[10] = 1f
        out[15] = 1f
    }

    /**
     * 上下翻轉：v' = 1 - v。點陣圖用 `GLUtils.texImage2D` 上傳後第 0 列（圖的最上面）在 t = 0，
     * 而我們的四邊形 v = 0 在下面，不翻的話整張圖是倒的。
     */
    fun setFlipVertical(out: FloatArray) {
        setIdentity(out)
        out[5] = -1f
        out[13] = 1f
    }

    /**
     * 鏡頭用：輸入是「正過來之後」的顯示座標，輸出是感光元件方向的紋理座標，接著才乘
     * SurfaceTexture 的矩陣。
     *
     * 先在顯示座標上做水平鏡像（自拍的鏡像是對「正的畫面」左右翻），再繞中心逆時針轉
     * [rotationDegrees]：畫面要順時針轉 θ 才正，等於「顯示上的一點回到原圖要逆時針轉 θ」。
     * 例：θ = 90 時顯示的右上角 (1, 1) 取的是原圖左上角 (0, 1)。
     */
    fun setRotateMirror(rotationDegrees: Int, mirror: Boolean, out: FloatArray) {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        // 只接受 90 的倍數，用整數的 cos／sin 避免浮點誤差把邊緣取樣到紋理外
        val cos: Float
        val sin: Float
        when ((normalized + 45) / 90 % 4) {
            1 -> { cos = 0f; sin = 1f }
            2 -> { cos = -1f; sin = 0f }
            3 -> { cos = 0f; sin = -1f }
            else -> { cos = 1f; sin = 0f }
        }
        val scaleX = if (mirror) -1f else 1f
        val shiftX = if (mirror) 1f else 0f
        val center = 0.5f
        setIdentity(out)
        // q = R · (Sx · p + tx) + (c − R · c)
        out[0] = cos * scaleX
        out[1] = sin * scaleX
        out[4] = -sin
        out[5] = cos
        out[12] = cos * shiftX + center - (cos * center - sin * center)
        out[13] = sin * shiftX + center - (sin * center + cos * center)
    }

    /**
     * 這個紋理矩陣有沒有把軸轉了 90 度（u 主要影響 y、而不是 x）。
     * SurfaceTexture 的矩陣只會是 0／90／180／270 度加上翻轉與些微裁切縮放，比大小就夠穩。
     */
    fun swapsAxes(m: FloatArray): Boolean = kotlin.math.abs(m[0]) < kotlin.math.abs(m[1])

    /**
     * 鏡頭畫面正過來之後寬高要不要對調：SurfaceTexture 矩陣自己轉了 90 度、與
     * [rotationDegrees] 是 90／270，兩者恰好一個成立才對調。
     */
    fun cameraAxesSwapped(stMatrix: FloatArray, rotationDegrees: Int): Boolean {
        val quarterTurn = ((rotationDegrees % 180) + 180) % 180 == 90
        return swapsAxes(stMatrix) != quarterTurn
    }

    /** out = a × b（先套 b 再套 a）。[out] 不可以和 [a]、[b] 是同一個陣列。 */
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
                out[col * 4 + row] = sum
            }
        }
    }

    /** 測試用：把 (u, v) 套上 [m]，寫進 [out] 的前兩格。 */
    fun apply(m: FloatArray, u: Float, v: Float, out: FloatArray) {
        out[0] = m[0] * u + m[4] * v + m[12]
        out[1] = m[1] * u + m[5] * v + m[13]
    }
}
