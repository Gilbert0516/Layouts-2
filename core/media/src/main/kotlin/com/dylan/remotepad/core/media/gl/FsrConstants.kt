package com.dylan.remotepad.core.media.gl

//==============================================================================
// 本檔包含 AMD FidelityFX Super Resolution 1.0（FSR）的衍生程式碼，
// 依 MIT 授權使用。以下是 AMD 原始的授權聲明，依 MIT 條款必須完整保留：
//
// FidelityFX Super Resolution
// Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in
// all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
// THE SOFTWARE.
//
// 上游：https://github.com/GPUOpen-Effects/FidelityFX-FSR
//==============================================================================

import kotlin.math.exp

/**
 * AMD FidelityFX Super Resolution 1.0（FSR 1.0）的 CPU 端常數產生器。
 *
 * 忠實轉寫自 AMD 官方 `ffx_fsr1.h` 的 `FsrEasuCon` 與 `FsrRcasCon`（MIT 授權）：
 * https://github.com/GPUOpen-Effects/FidelityFX-FSR
 * 實際檔案路徑：`ffx-fsr/ffx-fsr1.h`（repo 根目錄沒有這個檔）。
 *
 * FSR 1.0 的 shader 端把「輸入尺寸」「輸出尺寸」「sharpness」全部壓成 `AU4`（4 個 uint，GLSL 端當 `vec4` 讀）
 * 傳進 GPU，因此這裡回傳的 `FloatArray` 可以直接 `glUniform4fv` 餵給 `uniform vec4 uCon0..uCon3`。
 *
 * 與 AMD 原版唯一的差異：維度為 0／負值／NaN 時 AMD 會產生 Inf／NaN（`1.0/0.0`），
 * 這裡改成先 coerce 到最小 1.0，讓 renderer 端在尚未拿到合法尺寸時也不會把 NaN 灌進 GPU。
 */
object FsrConstants {

    /** ln2，用來把 exp2 換成 kotlin.math 有的 exp。 */
    private const val LN2 = 0.6931472f

    /**
     * AMD `FsrEasuCon` 的 Kotlin 轉寫，回傳 4 個 vec4（長度 16 的 FloatArray，順序 con0, con1, con2, con3）。
     *
     * 對應 AMD 原版的參數語意（不做 Dynamic Resolution 的 letterbox）：
     * `inputViewportInPixelsX/Y` 與 `inputSizeInPixelsX/Y` 都取 `inputWidth`／`inputHeight`，
     * `outputSizeInPixelsX/Y` 取 `outputWidth`／`outputHeight`。
     *
     * 原文（`ffx-fsr/ffx-fsr1.h` 第 156-202 行）：
     * ```
     * con0[0]=inputViewportInPixelsX*ARcpF1(outputSizeInPixelsX);
     * con0[1]=inputViewportInPixelsY*ARcpF1(outputSizeInPixelsY);
     * con0[2]=0.5*inputViewportInPixelsX*ARcpF1(outputSizeInPixelsX)-0.5;
     * con0[3]=0.5*inputViewportInPixelsY*ARcpF1(outputSizeInPixelsY)-0.5;
     * con1[0]= 1.0/inputSizeInPixelsX;   con1[1]= 1.0/inputSizeInPixelsY;   // 輸入 texel 大小 pp
     * con1[2]= 1.0/inputSizeInPixelsX;   con1[3]=-1.0/inputSizeInPixelsY;
     * con2[0]=-1.0/inputSizeInPixelsX;   con2[1]= 2.0/inputSizeInPixelsY;
     * con2[2]= 1.0/inputSizeInPixelsX;   con2[3]= 2.0/inputSizeInPixelsY;
     * con3[0]= 0.0/inputSizeInPixelsX;   con3[1]= 4.0/inputSizeInPixelsY;
     * con3[2]=con3[3]=0;
     * ```
     * shader 端把 con0.xy/zw 用來算 `pp = ip * con0.xy + con0.zw`，con1/con2/con3 直接用來算
     * F（左上角）與三個 gather 中心的輸入空間座標。
     */
    fun easuCon(
        inputWidth: Int,
        inputHeight: Int,
        outputWidth: Int,
        outputHeight: Int,
    ): FloatArray {
        // AMD 對 0 尺寸沒有防護，1/0 會變 Inf；這裡夾到 1 讓結果有限且可預期。
        val viewportW = inputWidth.coerceAtLeast(1).toFloat()
        val viewportH = inputHeight.coerceAtLeast(1).toFloat()
        val inputW = inputWidth.coerceAtLeast(1).toFloat()
        val inputH = inputHeight.coerceAtLeast(1).toFloat()
        val outputW = outputWidth.coerceAtLeast(1).toFloat()
        val outputH = outputHeight.coerceAtLeast(1).toFloat()

        val rcpInputX = 1.0f / inputW
        val rcpInputY = 1.0f / inputH
        val rcpOutputX = 1.0f / outputW
        val rcpOutputY = 1.0f / outputH

        return floatArrayOf(
            // con0：輸出整數像素座標 -> 輸入空間（viewport）位置。
            viewportW * rcpOutputX,
            viewportH * rcpOutputY,
            0.5f * viewportW * rcpOutputX - 0.5f,
            0.5f * viewportH * rcpOutputY - 0.5f,

            // con1：輸入空間的 texel 大小（pp），以及四個 gather 中心相對 F 的偏移。
            rcpInputX,
            rcpInputY,
            1.0f * rcpInputX,
            -1.0f * rcpInputY,

            // con2：從 (0) 起算的 gather 中心偏移。
            -1.0f * rcpInputX,
            2.0f * rcpInputY,
            1.0f * rcpInputX,
            2.0f * rcpInputY,

            // con3：只用到 xy，zw 固定 0。
            0.0f * rcpInputX,
            4.0f * rcpInputY,
            0.0f,
            0.0f,
        )
    }

    /**
     * AMD `FsrRcasCon` 的 Kotlin 轉寫，回傳 1 個 vec4（長度 4 的 FloatArray）。
     *
     * 原文（`ffx-fsr/ffx-fsr1.h` 第 662-672 行）：
     * ```
     * AF1 sharpness){                  // {0.0 := maximum, to N>0, N 是銳利度減半的 stops 數}
     *  sharpness=AExp2F1(-sharpness);  // AExp2F1 在 A_GLSL 是 exp2()
     *  varAF2(hSharp)=initAF2(sharpness,sharpness);
     *  con[0]=AU1_AF1(sharpness);      // float bits，shader 端讀 uCon.x
     *  con[1]=AU1_AH2_AF2(hSharp);     // 換算後的 linear 值的 half2 打包（shader 端沒用到，仍照原版填）
     *  con[2]=0;
     *  con[3]=0;}
     * ```
     * 注意上面 `hSharp` 是在 `sharpness=AExp2F1(-sharpness)` **之後**才建立的，
     * 所以 con1 打包的是 exp2 之後的值，不是傳入值。
     *
     * RCAS 取樣範圍的上下限 `FSR_RCAS_LIMIT = 0.25 - 1.0/16.0` 是編在 shader 裡的巨集，不在這裡。
     */
    fun rcasCon(sharpness: Float): FloatArray {
        // NaN 進來就當成最銳（0.0），不然 exp2 之後會一路 NaN 進 shader。
        // 另外把 range 夾在 [-30, 30]：再往外 exp2 就會 over/underflow 成 0 或 Inf，
        // 對「銳利度 stops」這種語意沒有實際意義，夾住可以保證餵給 GLSL 的值一定有限。
        val safeSharpness = if (sharpness.isNaN()) 0.0f else sharpness.coerceIn(-30.0f, 30.0f)
        // 原版註解：0.0 = 最銳，N>0 是「銳利度減半」的 stops 數；負值等於更銳，照原式 exp2 即可。
        // exp2(x) == exp(x * ln2)（kotlin.math 沒有 exp2，Android 上也沒有）。
        val value = exp(-safeSharpness * LN2)
        return floatArrayOf(
            value,
            // con1：AMD 是 AU1_AH2_AF2(initAF2(sharpness,sharpness))，
            // 也就是把「換算後的 linear 值」用 half2 打包（round-to-nearest-even）。
            // shader 只讀 .x，這一格是為了與原版格式一致才留著。
            half2x16LoHi(value, value),
            0.0f,
            0.0f,
        )
    }

    /**
     * `packHalf2x16` 的等價實作：低 16 bit 是 `.x` 的 half，高 16 bit 是 `.y` 的 half。
     *
     * `java.lang.Float.floatToFloat16` 是 Java 20 才有的 API，Android 上不存在，
     * 所以這裡照 IEEE 754 binary16 的位元規則自己寫。
     * 目前只有 `FsrRcasCon` 的 con1 用到，shader 端也不會讀它，但保留原版格式。
     */
    private fun half2x16LoHi(x: Float, y: Float): Float {
        val lo = floatToHalfBits(x)
        val hi = floatToHalfBits(y)
        return Float.fromBits((hi shl 16) or lo)
    }

    /** 單一 float -> binary16 位元（round-to-nearest-even）。 */
    private fun floatToHalfBits(value: Float): Int {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exponent = (bits ushr 23) and 0xFF
        val mantissa = bits and 0x7FFFFF

        // Inf／NaN：exponent 全 1。
        if (exponent == 0xFF) {
            return sign or 0x7C00 or if (mantissa != 0) 0x0200 else 0
        }
        // 轉成 half 的 biased exponent（half bias 15、float bias 127）。
        val halfExponent = exponent - 127 + 15
        if (halfExponent >= 0x1F) {
            // 超出 half 範圍 -> Inf。
            return sign or 0x7C00
        }
        if (halfExponent <= 0) {
            // subnormal 或 0：把隱含的 1 補回去再右移，並做 round-to-nearest-even。
            if (halfExponent < -10) {
                return sign
            }
            val withImplicit = mantissa or 0x800000
            val shift = 14 - halfExponent
            val shifted = withImplicit ushr shift
            val remainder = withImplicit and ((1 shl shift) - 1)
            val half = (1 shl (shift - 1))
            val rounded = if (remainder > half || (remainder == half && (shifted and 1) == 1)) shifted + 1 else shifted
            return sign or rounded
        }
        // 一般值：右移 13 位並做 round-to-nearest-even。
        val shifted = mantissa ushr 13
        val remainder = mantissa and 0x1FFF
        var half = (halfExponent shl 10) or shifted
        if (remainder > 0x1000 || (remainder == 0x1000 && (shifted and 1) == 1)) {
            half += 1
        }
        return sign or half
    }
}
