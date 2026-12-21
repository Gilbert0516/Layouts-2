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

/**
 * FSR 1.0 的 GLSL ES 3.00 片段著色器。
 *
 * 忠實轉寫自 AMD 官方 `ffx_fsr1.h` 的 `FsrEasuF` 與 `FsrRcasF`（MIT 授權）：
 * https://github.com/GPUOpen-Effects/FidelityFX-FSR
 * 實際檔案路徑：`ffx-fsr/ffx-fsr1.h`（repo 根目錄沒有這個檔）。
 *
 * 用 GLSL ES 3.10（不是 3.00）：`textureGather` 是 3.10 才有的，而 AMD 官方的 Vulkan GLSL 版
 * 就是直接把正規化座標交給 `textureGather`（`sample/src/VK/FSR_Pass.glsl` 第 44-46 行）。
 * 自己用 `textureLod` 模擬 2x2 gather 得正確重現 quad 的取整與分量順序，
 * 那種「差一個 texel 沒人看得出來」的錯誤不值得冒——直接用 3.10 的內建函式，語意與 AMD 逐位元一致。
 *
 * 代價是裝置要支援 GLES 3.1；不支援時 `GlVideoRenderer.create()` 回 null，
 * FSR 不啟用、畫面維持 SurfaceView 直出並提示使用者。
 */
internal object FsrShaders {

    /**
     * EASU（edge-adaptive spatial upscaling）片段著色器。
     *
     * I/O 契約：
     * - `uTexture`：輸入畫面，RGBA8，大小 = 輸入解析度（不是 external texture）。
     * - `uCon0..uCon3`：`FsrConstants.easuCon()` 的輸出。
     *
     * 整數像素座標 `ip` 直接取 `ivec2(gl_FragCoord.xy)`，與 AMD 傳進 `FsrEasuF` 的 `pos` 同義：
     * 這個 pass 的 viewport 就是輸出解析度，`gl_FragCoord` 的整數部分正好是輸出像素索引。
     */
    const val EASU_FRAGMENT: String = """#version 310 es
precision highp float;

//==============================================================================
// FidelityFX Super Resolution 1.0 - EASU (edge-adaptive spatial upscaling)
//
// 轉寫自 AMD FidelityFX FSR 1.0（MIT License）
//   https://github.com/GPUOpen-Effects/FidelityFX-FSR
//   原始檔：ffx-fsr/ffx-fsr1.h（FsrEasuF / FsrEasuSetF / FsrEasuTapF）
//
// 本檔為 GLSL ES 3.10 轉寫：直接用 textureGather，與 AMD 的 Vulkan GLSL 版語意一致。
// 傳入 gather 的座標是「正規化」座標（AMD 原文的 Gather4 輸入空間），不是 texel 座標。
//==============================================================================

uniform sampler2D uTexture;
// FsrConstants.easuCon() 產生的常數。
uniform vec4 uCon0;
uniform vec4 uCon1;
uniform vec4 uCon2;
uniform vec4 uCon3;

out vec4 fragColor;

//------------------------------------------------------------------------------
// gather：直接用 GLSL ES 3.10 的 textureGather，與 AMD 的 Vulkan GLSL 版一字不差。
//
//   AMD：AF4 FsrEasuRF(AF2 p) { return textureGather(sampler2D(tex, smp), p, 0); }
//
// 傳進來的 `p` 是「正規化」座標（`p0 = fp * con1.xy + con1.zw`，con1.xy 是 1/輸入尺寸），
// 這一點不能搞錯——它是 AMD 原文裡 Gather4 的輸入空間。
// textureGather 回傳的 4 個 texel 就是雙線性取樣會用到的那一組，
// 分量順序與 AMD 依賴的 `.wzxy` / `.yxwz` swizzle 完全對應。
//------------------------------------------------------------------------------
vec4 gather4(vec2 p) { return textureGather(uTexture, p, 0); }
vec4 gather4G(vec2 p) { return textureGather(uTexture, p, 1); }
vec4 gather4B(vec2 p) { return textureGather(uTexture, p, 2); }

//------------------------------------------------------------------------------
// ffx_a.h 的近似函式，AMD 在 EASU/RCAS 內部固定用這幾個（不是用硬體的 rcp/rsqrt）。
// 數值必須一致，否則 EASU 的 d2 加權與 RCAS 的 rcpL 會有些微差異。
//------------------------------------------------------------------------------
float APrxLoRcpF1(float a) {
  // ffx_a.h: AF1_AU1(AU1_(0x7ef07ebb)-AU1_AF1(a))
  return uintBitsToFloat(0x7ef07ebbu - floatBitsToUint(a));
}

float APrxLoRsqF1(float a) {
  // ffx_a.h: AF1_AU1(AU1_(0x5f347d74)-(AU1_AF1(a)>>AU1_(1)))
  return uintBitsToFloat(0x5f347d74u - (floatBitsToUint(a) >> 1u));
}

float ASatF1(float a) {
  // ffx_a.h: AMinF1(1.0f,AMaxF1(0.0f,a))
  return clamp(a, 0.0, 1.0);
}

float AMax3F1(float x, float y, float z) { return max(x, max(y, z)); }
float AMin3F1(float x, float y, float z) { return min(x, min(y, z)); }
vec3 AMin3F3(vec3 x, vec3 y, vec3 z) { return min(x, min(y, z)); }
vec3 AMax3F3(vec3 x, vec3 y, vec3 z) { return max(x, max(y, z)); }

//------------------------------------------------------------------------------
// FsrEasuTapF：單一 tap 的 Lanczos 近似加權。
// 原文 ffx_fsr1.h 第 239-272 行。
//------------------------------------------------------------------------------
void FsrEasuTapF(
  inout vec3 aC,  // 累積顏色（含負瓣）
  inout float aW, // 累積權重
  vec2 off,       // tap 相對 resolve 位置的像素偏移
  vec2 dir,       // 梯度方向
  vec2 len,       // 長度
  float lob,      // 負瓣強度
  float clp,      // 裁切點
  vec3 c) {       // tap 顏色
  // 依方向旋轉偏移。
  vec2 v;
  v.x = (off.x * dir.x) + (off.y * dir.y);
  v.y = (off.x * (-dir.y)) + (off.y * dir.x);
  // 各向異性。
  v *= len;
  // 距離平方。
  float d2 = v.x * v.x + v.y * v.y;
  // 限制在視窗內（角落 tap 很容易跑出視窗）。
  d2 = min(d2, clp);
  // 不用 sin()/rcp()/sqrt() 的 lanczos2 近似：
  //  (25/16 * (2/5 * x^2 - 1)^2 - (25/16 - 1)) * (1/4 * x^2 - 1)^2
  float wB = (2.0 / 5.0) * d2 + (-1.0);
  float wA = lob * d2 + (-1.0);
  wB *= wB;
  wA *= wA;
  wB = (25.0 / 16.0) * wB + (-(25.0 / 16.0 - 1.0));
  float w = wB * wA;
  // 加權平均。
  aC += c * w;
  aW += w;
}

//------------------------------------------------------------------------------
// FsrEasuSetF：對單一角（bilinear 象限）累積方向與長度。
// 原文 ffx_fsr1.h 第 275-313 行。biS/biT/biU/biV 是編譯期常數，
// 在 GLSL 裡改成 bool 參數，四個呼叫點的取值與原文一致。
//------------------------------------------------------------------------------
void FsrEasuSetF(
  inout vec2 dir,
  inout float len,
  vec2 pp,
  bool biS, bool biT, bool biU, bool biV,
  float lA, float lB, float lC, float lD, float lE) {
  // 計算 bilinear 權重，分支被編譯器當常數消掉。
  //  s t
  //  u v
  float w = 0.0;
  if (biS) w = (1.0 - pp.x) * (1.0 - pp.y);
  if (biT) w = pp.x * (1.0 - pp.y);
  if (biU) w = (1.0 - pp.x) * pp.y;
  if (biV) w = pp.x * pp.y;
  // 方向是 '+' 方向的差分。
  //    a
  //  b c d
  //    e
  // 長度把梯度反轉化為 0，平滑到 1，再成形，最後加上水平與垂直項。
  float dc = lD - lC;
  float cb = lC - lB;
  float lenX = max(abs(dc), abs(cb));
  lenX = APrxLoRcpF1(lenX);
  float dirX = lD - lB;
  dir.x += dirX * w;
  lenX = ASatF1(abs(dirX) * lenX);
  lenX *= lenX;
  len += lenX * w;
  // y 軸重複一次。
  float ec = lE - lC;
  float ca = lC - lA;
  float lenY = max(abs(ec), abs(ca));
  lenY = APrxLoRcpF1(lenY);
  float dirY = lE - lA;
  dir.y += dirY * w;
  lenY = ASatF1(abs(dirY) * lenY);
  lenY *= lenY;
  len += lenY * w;
}

//------------------------------------------------------------------------------
// FsrEasuF：EASU 主體。
// 原文 ffx_fsr1.h 第 315-437 行，逐行對映，沒有改寫演算法。
//------------------------------------------------------------------------------
void main() {
  // AMD 的 ip 是輸出像素整數座標；這個 pass 的 viewport 就是輸出解析度。
  ivec2 ip = ivec2(gl_FragCoord.xy);
  //--------------------------------------------------------------------------------
  // 取得 'f' 的位置。
  vec2 pp = vec2(ip) * uCon0.xy + uCon0.zw;
  vec2 fp = floor(pp);
  pp -= fp;
  //--------------------------------------------------------------------------------
  // 12-tap kernel。
  //    b c
  //  e f g h
  //  i j k l
  //    n o
  // p0/p1/p2/p3 是以輸入 texel 為單位的 gather 中心（AMD 原文用的是輸入空間的 p）。
  vec2 p0 = fp * uCon1.xy + uCon1.zw;
  // 這些都從 p0 推出來，避免在 pre-Navi 硬體上多拉常數。
  vec2 p1 = p0 + uCon2.xy;
  vec2 p2 = p0 + uCon2.zw;
  vec2 p3 = p0 + uCon3.xy;
  vec4 bczzR = gather4(p0);
  vec4 bczzG = gather4G(p0);
  vec4 bczzB = gather4B(p0);
  vec4 ijfeR = gather4(p1);
  vec4 ijfeG = gather4G(p1);
  vec4 ijfeB = gather4B(p1);
  vec4 klhgR = gather4(p2);
  vec4 klhgG = gather4G(p2);
  vec4 klhgB = gather4B(p2);
  vec4 zzonR = gather4(p3);
  vec4 zzonG = gather4G(p3);
  vec4 zzonB = gather4B(p3);
  //--------------------------------------------------------------------------------
  // 最簡單的多通道近似 luma（luma 乘 2，用 2 個 FMA/MAD）。
  vec4 bczzL = bczzB * 0.5 + (bczzR * 0.5 + bczzG);
  vec4 ijfeL = ijfeB * 0.5 + (ijfeR * 0.5 + ijfeG);
  vec4 klhgL = klhgB * 0.5 + (klhgR * 0.5 + klhgG);
  vec4 zzonL = zzonB * 0.5 + (zzonR * 0.5 + zzonG);
  // 重新命名。
  float bL = bczzL.x;
  float cL = bczzL.y;
  float iL = ijfeL.x;
  float jL = ijfeL.y;
  float fL = ijfeL.z;
  float eL = ijfeL.w;
  float kL = klhgL.x;
  float lL = klhgL.y;
  float hL = klhgL.z;
  float gL = klhgL.w;
  float oL = zzonL.z;
  float nL = zzonL.w;
  // 為 bilinear 內插累積。
  vec2 dir = vec2(0.0);
  float len = 0.0;
  FsrEasuSetF(dir, len, pp, true, false, false, false, bL, eL, fL, gL, jL);
  FsrEasuSetF(dir, len, pp, false, true, false, false, cL, fL, gL, hL, kL);
  FsrEasuSetF(dir, len, pp, false, false, true, false, fL, iL, jL, kL, nL);
  FsrEasuSetF(dir, len, pp, false, false, false, true, gL, jL, kL, lL, oL);
  //--------------------------------------------------------------------------------
  // 用近似值正規化，並清理接近 0 的情況。
  vec2 dir2 = dir * dir;
  float dirR = dir2.x + dir2.y;
  bool zro = dirR < (1.0 / 32768.0);
  dirR = APrxLoRsqF1(dirR);
  dirR = zro ? 1.0 : dirR;
  dir.x = zro ? 1.0 : dir.x;
  dir *= dirR;
  // 從 {0..2} 轉到 {0..1} 範圍，並用平方成形。
  len = len * 0.5;
  len *= len;
  // 拉伸 kernel：{1.0 垂直|水平，到對角線的 sqrt(2.0)}。
  float stretch = (dir.x * dir.x + dir.y * dir.y) * APrxLoRcpF1(max(abs(dir.x), abs(dir.y)));
  // 旋轉後各向異性長度：
  //  x := 邊緣上從 1.0 lerp 到 'stretch'
  //  y := 邊緣上從 1.0 lerp 到 2 倍
  vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 + (-0.5) * len);
  // 依邊緣量，視窗從 +/-{sqrt(2.0) 到略超過 2.0}。
  float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;
  // 把距離平方的裁切點設在可調視窗的末端。
  float clp = APrxLoRcpF1(lob);
  //--------------------------------------------------------------------------------
  // 累積，並與最近 4 個 tap 的 min/max 混合。
  //    b c
  //  e f g h
  //  i j k l
  //    n o
  vec3 min4 = min(AMin3F3(vec3(ijfeR.z, ijfeG.z, ijfeB.z), vec3(klhgR.w, klhgG.w, klhgB.w), vec3(ijfeR.y, ijfeG.y, ijfeB.y)),
                  vec3(klhgR.x, klhgG.x, klhgB.x));
  vec3 max4 = max(AMax3F3(vec3(ijfeR.z, ijfeG.z, ijfeB.z), vec3(klhgR.w, klhgG.w, klhgB.w), vec3(ijfeR.y, ijfeG.y, ijfeB.y)),
                  vec3(klhgR.x, klhgG.x, klhgB.x));
  // 累積。
  vec3 aC = vec3(0.0);
  float aW = 0.0;
  FsrEasuTapF(aC, aW, vec2(0.0, -1.0) - pp, dir, len2, lob, clp, vec3(bczzR.x, bczzG.x, bczzB.x)); // b
  FsrEasuTapF(aC, aW, vec2(1.0, -1.0) - pp, dir, len2, lob, clp, vec3(bczzR.y, bczzG.y, bczzB.y)); // c
  FsrEasuTapF(aC, aW, vec2(-1.0, 1.0) - pp, dir, len2, lob, clp, vec3(ijfeR.x, ijfeG.x, ijfeB.x)); // i
  FsrEasuTapF(aC, aW, vec2(0.0, 1.0) - pp, dir, len2, lob, clp, vec3(ijfeR.y, ijfeG.y, ijfeB.y)); // j
  FsrEasuTapF(aC, aW, vec2(0.0, 0.0) - pp, dir, len2, lob, clp, vec3(ijfeR.z, ijfeG.z, ijfeB.z)); // f
  FsrEasuTapF(aC, aW, vec2(-1.0, 0.0) - pp, dir, len2, lob, clp, vec3(ijfeR.w, ijfeG.w, ijfeB.w)); // e
  FsrEasuTapF(aC, aW, vec2(1.0, 1.0) - pp, dir, len2, lob, clp, vec3(klhgR.x, klhgG.x, klhgB.x)); // k
  FsrEasuTapF(aC, aW, vec2(2.0, 1.0) - pp, dir, len2, lob, clp, vec3(klhgR.y, klhgG.y, klhgB.y)); // l
  FsrEasuTapF(aC, aW, vec2(2.0, 0.0) - pp, dir, len2, lob, clp, vec3(klhgR.z, klhgG.z, klhgB.z)); // h
  FsrEasuTapF(aC, aW, vec2(1.0, 0.0) - pp, dir, len2, lob, clp, vec3(klhgR.w, klhgG.w, klhgB.w)); // g
  FsrEasuTapF(aC, aW, vec2(1.0, 2.0) - pp, dir, len2, lob, clp, vec3(zzonR.z, zzonG.z, zzonB.z)); // o
  FsrEasuTapF(aC, aW, vec2(0.0, 2.0) - pp, dir, len2, lob, clp, vec3(zzonR.w, zzonG.w, zzonB.w)); // n
  //--------------------------------------------------------------------------------
  // 正規化與 dering。
  vec3 pix = min(max4, max(min4, aC * (1.0 / aW)));
  fragColor = vec4(pix, 1.0);
}
"""

    /**
     * RCAS（robust contrast adaptive sharpening）片段著色器。
     *
     * I/O 契約：
     * - `uTexture`：EASU 的輸出，大小 = 輸出解析度。
     * - `uCon`：`FsrConstants.rcasCon()` 的輸出，只有 `.x` 有值。
     * - `uOutputSize`：輸出 texel 數；同時也是取樣時 clamp 的邊界。
     *
     * RCAS 只有 5 個單點取樣（十字形），本來就沒有用到 gather；照 AMD 用整數 texel 座標
     * （`ivec2(gl_FragCoord.xy)`，與 AMD 的 `pos` 同義）+ clamp 取樣，語意與 `FsrRcasLoadF` 一致。
     */
    const val RCAS_FRAGMENT: String = """#version 310 es
precision highp float;

//==============================================================================
// FidelityFX Super Resolution 1.0 - RCAS (robust contrast adaptive sharpening)
//
// 轉寫自 AMD FidelityFX FSR 1.0（MIT License）
//   https://github.com/GPUOpen-Effects/FidelityFX-FSR
//   原始檔：ffx-fsr/ffx-fsr1.h（FsrRcasF）
//
// 本檔為 GLSL ES 3.10 轉寫。RCAS 只需要 5 個單點取樣（十字形），
// AMD 原版就是逐 texel 讀取（texelFetch），沒有使用 gather。
// 沒有做任何 gamma／色彩空間轉換（AMD 原版也沒有）。
//==============================================================================

uniform sampler2D uTexture;
// FsrConstants.rcasCon() 產生的常數，只用到 .x。
uniform vec4 uCon;
// 輸出 texel 數：用來反推整數像素座標，同時當取樣 clamp 邊界。
uniform vec2 uOutputSize;

out vec4 fragColor;

// ffx_fsr1.h: #define FSR_RCAS_LIMIT (0.25-(1.0/16.0))
const float FSR_RCAS_LIMIT = 0.25 - (1.0 / 16.0);

// ffx_a.h 的近似函式。
// APrxMedRcpF1 是 RCAS 唯一用到的倒數，官方註解明說「rcpL 必須用中精度版本，
// 否則會出現可見的色調斷層（visible tonality changes）」，所以照抄位元算式。
float APrxMedRcpF1(float a) {
  float b = uintBitsToFloat(0x7ef19fffu - floatBitsToUint(a));
  return b * (-b * a + 2.0);
}
float AMax3F1(float x, float y, float z) { return max(x, max(y, z)); }
float AMin3F1(float x, float y, float z) { return min(x, min(y, z)); }

// FsrRcasLoadF：整數 texel 座標取樣，越界 = clamp（AMD 把輸入綁成 clamp sampler）。
vec4 FsrRcasLoadF(ivec2 p) {
  ivec2 m = max(ivec2(0), ivec2(uOutputSize) - ivec2(1));
  return texelFetch(uTexture, clamp(p, ivec2(0), m), 0);
}

//------------------------------------------------------------------------------
// FsrRcasF 主體。原文 ffx_fsr1.h 第 684-769 行，逐行對映。
// FSR_RCAS_PASSTHROUGH_ALPHA 與 FSR_RCAS_DENOISE 都沒有開啟（與 AMD 預設一致）。
//------------------------------------------------------------------------------
void main() {
  ivec2 ip = ivec2(gl_FragCoord.xy);
  // 演算法只需要最小 3x3 鄰域。
  //    b
  //  d e f
  //    h
  vec3 b = FsrRcasLoadF(ip + ivec2(0, -1)).rgb;
  vec3 d = FsrRcasLoadF(ip + ivec2(-1, 0)).rgb;
  vec3 e = FsrRcasLoadF(ip).rgb;
  vec3 f = FsrRcasLoadF(ip + ivec2(1, 0)).rgb;
  vec3 h = FsrRcasLoadF(ip + ivec2(0, 1)).rgb;
  // 重新命名（32-bit 版就是拆成純量）。
  float bR = b.r;
  float bG = b.g;
  float bB = b.b;
  float dR = d.r;
  float dG = d.g;
  float dB = d.b;
  float eR = e.r;
  float eG = e.g;
  float eB = e.b;
  float fR = f.r;
  float fG = f.g;
  float fB = f.b;
  float hR = h.r;
  float hG = h.g;
  float hB = h.b;
  // 這裡是 FsrRcasInputF 的位置：原版預設是空的，不做任何色彩轉換。
  // luma 乘 2。
  float bL = bB * 0.5 + (bR * 0.5 + bG);
  float dL = dB * 0.5 + (dR * 0.5 + dG);
  float eL = eB * 0.5 + (eR * 0.5 + eG);
  float fL = fB * 0.5 + (fR * 0.5 + fG);
  float hL = hB * 0.5 + (hR * 0.5 + hG);
  // 雜訊偵測。
  float nz = 0.25 * bL + 0.25 * dL + 0.25 * fL + 0.25 * hL - eL;
  nz = clamp(abs(nz) * APrxMedRcpF1(AMax3F1(AMax3F1(bL, dL, eL), fL, hL) - AMin3F1(AMin3F1(bL, dL, eL), fL, hL)), 0.0, 1.0);
  nz = (-0.5) * nz + 1.0;
  // 環上的 min 與 max。
  float mn4R = min(AMin3F1(bR, dR, fR), hR);
  float mn4G = min(AMin3F1(bG, dG, fG), hG);
  float mn4B = min(AMin3F1(bB, dB, fB), hB);
  float mx4R = max(AMax3F1(bR, dR, fR), hR);
  float mx4G = max(AMax3F1(bG, dG, fG), hG);
  float mx4B = max(AMax3F1(bB, dB, fB), hB);
  // 峰值範圍的常數。
  vec2 peakC = vec2(1.0, -1.0 * 4.0);
  // 限制器，這裡需要高精度的倒數。
  float hitMinR = min(mn4R, eR) * (1.0 / (4.0 * mx4R));
  float hitMinG = min(mn4G, eG) * (1.0 / (4.0 * mx4G));
  float hitMinB = min(mn4B, eB) * (1.0 / (4.0 * mx4B));
  float hitMaxR = (peakC.x - max(mx4R, eR)) * (1.0 / (4.0 * mn4R + peakC.y));
  float hitMaxG = (peakC.x - max(mx4G, eG)) * (1.0 / (4.0 * mn4G + peakC.y));
  float hitMaxB = (peakC.x - max(mx4B, eB)) * (1.0 / (4.0 * mn4B + peakC.y));
  float lobeR = max(-hitMinR, hitMaxR);
  float lobeG = max(-hitMinG, hitMaxG);
  float lobeB = max(-hitMinB, hitMaxB);
  float lobe = clamp(max(AMax3F1(lobeR, lobeG, lobeB), -FSR_RCAS_LIMIT), -FSR_RCAS_LIMIT, 0.0) * uCon.x;
  // 套用去雜訊（FSR_RCAS_DENOISE 預設關閉，因此原版的 lobe *= nz; 不啟用）。
  // Resolve，這裡需要中精度倒數近似以避免可見的色調斷層。
  float rcpL = APrxMedRcpF1(4.0 * lobe + 1.0);
  float pixR = (lobe * bR + lobe * dR + lobe * hR + lobe * fR + eR) * rcpL;
  float pixG = (lobe * bG + lobe * dG + lobe * hG + lobe * fG + eG) * rcpL;
  float pixB = (lobe * bB + lobe * dB + lobe * hB + lobe * fB + eB) * rcpL;
  fragColor = vec4(pixR, pixG, pixB, 1.0);
}
"""
}
