package com.dylan.remotepad.core.live.video

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 合成器的 shader 與共用的四邊形（docs/28 §7.2）。全部 GLES 2.0／ESSL 1.00：合成器只要 2.0，
 * 跟要 3.1 的 FSR 路徑（`GlVideoRenderer`）分開。
 *
 * 所有 program 共用同一支頂點著色器：頂點是 0 到 1 的單位方塊，用 `uRect` 放到 NDC 上的位置，
 * `uUv` 是取樣範圍（裁切），`uTexMatrix` 是紋理座標的變換（SurfaceTexture 的矩陣、鏡頭的旋轉鏡像、
 * 點陣圖的上下翻）。位置不在頂點資料裡，所以整個合成器只要一個 VBO、而且 attribute 只設一次。
 *
 * 在 GL 執行緒上、context current 之後才能建。任何一支編不過就丟例外，[GlLiveCompositor] 的建立會回 null。
 */
internal class GlLivePrograms private constructor(
    val external: ExternalProgram,
    val camera: CameraProgram,
    val texture: TextureProgram,
    val downsample: DownsampleProgram,
    val blur: BlurProgram,
    private val vbo: Int,
) {

    /** 每個 program 都有的 uniform。 */
    open class BaseProgram(val id: Int) {
        val rect = GLES20.glGetUniformLocation(id, "uRect")
        val uv = GLES20.glGetUniformLocation(id, "uUv")
        val texMatrix = GLES20.glGetUniformLocation(id, "uTexMatrix")

        init {
            GLES20.glUseProgram(id)
            // 取樣器固定在 texture unit 0，連結後設一次就好（uniform 是 program 的狀態）
            GLES20.glUniform1i(GLES20.glGetUniformLocation(id, "uTexture"), 0)
        }
    }

    class ExternalProgram(id: Int) : BaseProgram(id) {
        val alpha = GLES20.glGetUniformLocation(id, "uAlpha")
    }

    class CameraProgram(id: Int) : BaseProgram(id) {
        val alpha = GLES20.glGetUniformLocation(id, "uAlpha")
        val sizePx = GLES20.glGetUniformLocation(id, "uSizePx")
        val radius = GLES20.glGetUniformLocation(id, "uRadius")
        val borderPx = GLES20.glGetUniformLocation(id, "uBorderPx")
        val borderColor = GLES20.glGetUniformLocation(id, "uBorderColor")
    }

    class TextureProgram(id: Int) : BaseProgram(id) {
        val alpha = GLES20.glGetUniformLocation(id, "uAlpha")
    }

    class DownsampleProgram(id: Int) : BaseProgram(id) {
        val offsetX = GLES20.glGetUniformLocation(id, "uOffsetX")
        val offsetY = GLES20.glGetUniformLocation(id, "uOffsetY")
    }

    class BlurProgram(id: Int) : BaseProgram(id) {
        val step = GLES20.glGetUniformLocation(id, "uStep")
    }

    /**
     * 把共用的四邊形綁上 attribute 0。ES 2.0 沒有 VAO，attribute 狀態是整個 context 共用的，
     * 而我們從頭到尾只有這一組頂點，所以建好之後設一次就一直有效。
     */
    private fun bindQuad() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glEnableVertexAttribArray(ATTRIB_POSITION)
        GLES20.glVertexAttribPointer(ATTRIB_POSITION, 2, GLES20.GL_FLOAT, false, 2 * Float.SIZE_BYTES, 0)
    }

    fun destroy() {
        GLES20.glDeleteProgram(external.id)
        GLES20.glDeleteProgram(camera.id)
        GLES20.glDeleteProgram(texture.id)
        GLES20.glDeleteProgram(downsample.id)
        GLES20.glDeleteProgram(blur.id)
        GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
    }

    companion object {
        const val ATTRIB_POSITION = 0
        const val VERTEX_COUNT = 4

        fun build(): GlLivePrograms {
            val created = ArrayList<Int>(5)
            try {
                val external = link(EXTERNAL_FRAGMENT, "external").also { created += it }
                val camera = link(CAMERA_FRAGMENT, "camera").also { created += it }
                val texture = link(TEXTURE_FRAGMENT, "texture").also { created += it }
                val downsample = link(DOWNSAMPLE_FRAGMENT, "downsample").also { created += it }
                val blur = link(BLUR_FRAGMENT, "blur").also { created += it }

                val buffers = IntArray(1)
                GLES20.glGenBuffers(1, buffers, 0)
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[0])
                val quad = ByteBuffer.allocateDirect(QUAD.size * Float.SIZE_BYTES)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .apply {
                        put(QUAD)
                        position(0)
                    }
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, QUAD.size * Float.SIZE_BYTES, quad, GLES20.GL_STATIC_DRAW)

                return GlLivePrograms(
                    external = ExternalProgram(external),
                    camera = CameraProgram(camera),
                    texture = TextureProgram(texture),
                    downsample = DownsampleProgram(downsample),
                    blur = BlurProgram(blur),
                    vbo = buffers[0],
                ).also { it.bindQuad() }
            } catch (e: RuntimeException) {
                created.forEach { GLES20.glDeleteProgram(it) }
                throw e
            }
        }

        private fun link(fragment: String, label: String): Int {
            val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX, "$label vertex")
            val fs = try {
                compile(GLES20.GL_FRAGMENT_SHADER, fragment, "$label fragment")
            } catch (e: RuntimeException) {
                GLES20.glDeleteShader(vs)
                throw e
            }
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            // ESSL 1.00 沒有 layout(location =)，連結前綁好，所有 program 的位置才會一致
            GLES20.glBindAttribLocation(program, ATTRIB_POSITION, "aPosition")
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(program)
                GLES20.glDeleteProgram(program)
                throw IllegalStateException("$label link failed: $log")
            }
            return program
        }

        private fun compile(type: Int, source: String, label: String): Int {
            val shader = GLES20.glCreateShader(type)
            if (shader == 0) throw IllegalStateException("$label glCreateShader failed")
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("$label compile failed: $log")
            }
            return shader
        }

        /** 三角形帶：左下、右下、左上、右上。 */
        private val QUAD = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

        /**
         * 片段著色器的精度：鏡頭遮罩要用像素座標算 1px 的抗鋸齒，1080p 的座標在 mediump（fp16，
         * 1024 以上只剩整數精度）下會出現鋸齒與邊框粗細跳動，所以有 highp 就用 highp。
         */
        private const val PRECISION = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
"""

        private val VERTEX = """
            attribute vec2 aPosition;
            uniform vec4 uRect;
            uniform vec4 uUv;
            uniform mat4 uTexMatrix;
            varying vec2 vUv;
            varying vec2 vTex;
            varying vec2 vLocal;
            void main() {
                vLocal = aPosition;
                vUv = mix(uUv.xy, uUv.zw, aPosition);
                vTex = (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy;
                gl_Position = vec4(mix(uRect.xy, uRect.zw, aPosition), 0.0, 1.0);
            }
        """.trimIndent()

        /** 遊戲畫面：外部紋理，不透明，輸出 premultiplied。 */
        private val EXTERNAL_FRAGMENT = """
#extension GL_OES_EGL_image_external : require
$PRECISION
uniform samplerExternalOES uTexture;
uniform float uAlpha;
varying vec2 vTex;
void main() {
    gl_FragColor = vec4(texture2D(uTexture, vTex).rgb * uAlpha, uAlpha);
}
"""

        /**
         * 鏡頭小窗：圓角矩形的 SDF 同時做形狀遮罩與邊框。RECT 的半徑是 0、CIRCLE 的半徑是短邊一半
         * （呼叫端已經把矩形縮成正方形）。邊緣用 ±0.5px 的 smoothstep，約 1px 的抗鋸齒。
         */
        private val CAMERA_FRAGMENT = """
#extension GL_OES_EGL_image_external : require
$PRECISION
uniform samplerExternalOES uTexture;
uniform float uAlpha;
uniform vec2 uSizePx;
uniform float uRadius;
uniform float uBorderPx;
uniform vec4 uBorderColor;
varying vec2 vTex;
varying vec2 vLocal;
void main() {
    vec2 halfSize = uSizePx * 0.5;
    vec2 p = vLocal * uSizePx - halfSize;
    vec2 q = abs(p) - (halfSize - vec2(uRadius));
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
    float coverage = 1.0 - smoothstep(-0.5, 0.5, d);
    vec3 color = texture2D(uTexture, vTex).rgb;
    if (uBorderPx > 0.0) {
        float border = smoothstep(-uBorderPx - 0.5, -uBorderPx + 0.5, d);
        color = mix(color, uBorderColor.rgb, border * uBorderColor.a);
    }
    float a = uAlpha * coverage;
    gl_FragColor = vec4(color * a, a);
}
"""

        /** 點陣圖與模糊結果：一般 2D 紋理，內容本來就是 premultiplied（Android 的 Bitmap 在記憶體裡就是）。 */
        private val TEXTURE_FRAGMENT = """
$PRECISION
uniform sampler2D uTexture;
uniform float uAlpha;
varying vec2 vTex;
void main() {
    gl_FragColor = texture2D(uTexture, vTex) * uAlpha;
}
"""

        /**
         * 模糊底圖的第一步：遊戲畫面縮到約 1/8。單一個 bilinear 取樣縮 8 倍只會吃到 64 個像素裡的 4 個，
         * 畫面一動就閃，所以取 4 個相距半個目標像素的點，涵蓋 16 個來源像素。
         *
         * 兩個偏移量是呼叫端先用 SurfaceTexture 的矩陣轉好的（只轉方向、不含位移）。不在這裡乘矩陣，
         * 是因為頂點與片段著色器宣告同名 uniform 時精度必須一致，沒有 highp 片段精度的 GPU 會連結失敗。
         */
        private val DOWNSAMPLE_FRAGMENT = """
#extension GL_OES_EGL_image_external : require
$PRECISION
uniform samplerExternalOES uTexture;
uniform vec2 uOffsetX;
uniform vec2 uOffsetY;
varying vec2 vTex;
void main() {
    vec4 sum = texture2D(uTexture, vTex + uOffsetX + uOffsetY);
    sum += texture2D(uTexture, vTex - uOffsetX + uOffsetY);
    sum += texture2D(uTexture, vTex + uOffsetX - uOffsetY);
    sum += texture2D(uTexture, vTex - uOffsetX - uOffsetY);
    gl_FragColor = vec4(sum.rgb * 0.25, 1.0);
}
"""

        /**
         * 可分離的 9-tap 高斯，用 bilinear 的線性內插壓成 5 次取樣（權重與偏移是常見的那組 σ≈2）。
         * 橫一趟、直一趟，[uStep] 是一個 texel 乘方向。
         */
        private val BLUR_FRAGMENT = """
$PRECISION
uniform sampler2D uTexture;
uniform vec2 uStep;
varying vec2 vTex;
void main() {
    vec2 o1 = uStep * 1.3846153846;
    vec2 o2 = uStep * 3.2307692308;
    vec4 sum = texture2D(uTexture, vTex) * 0.2270270270;
    sum += texture2D(uTexture, vTex + o1) * 0.3162162162;
    sum += texture2D(uTexture, vTex - o1) * 0.3162162162;
    sum += texture2D(uTexture, vTex + o2) * 0.0702702703;
    sum += texture2D(uTexture, vTex - o2) * 0.0702702703;
    gl_FragColor = sum;
}
"""
    }
}
