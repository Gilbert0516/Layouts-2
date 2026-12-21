package com.dylan.remotepad.core.live.chat

import kotlin.math.pow

/**
 * 聊天疊加裡作者名字的顏色（docs/28 §5.1）。純函式，用 ARGB Int 算，不碰 android.graphics.Color。
 *
 * - 平台有給（Twitch 的使用者自選色）就用平台的，觀眾在 Twitch 上看到什麼顏色這裡就是什麼顏色。
 * - 沒給（YouTube、Twitch 沒設定過的人）依作者 id 從 Twitch 預設的 15 色裡固定挑一個：同一個人每次同色。
 * - 底板是品牌深色（`BrandColors.BG`），太暗的顏色（深藍、純紅）往白色拉到讀得出來為止。
 */
internal object ChatColors {

    /** Twitch 給沒設定顏色的人用的預設色票。 */
    private val PALETTE = intArrayOf(
        0xFFFF0000.toInt(), 0xFF0000FF.toInt(), 0xFF008000.toInt(), 0xFFB22222.toInt(), 0xFFFF7F50.toInt(),
        0xFF9ACD32.toInt(), 0xFFFF4500.toInt(), 0xFF2E8B57.toInt(), 0xFFDAA520.toInt(), 0xFFD2691E.toInt(),
        0xFF5F9EA0.toInt(), 0xFF1E90FF.toInt(), 0xFFFF69B4.toInt(), 0xFF8A2BE2.toInt(), 0xFF00FF7F.toInt(),
    )

    /** 相對亮度下限：對 `#07090D` 的底大約是 4.5:1 的對比（WCAG AA 一般文字）。 */
    const val MIN_LUMINANCE = 0.2

    fun nameColor(platformColor: Int?, authorId: String): Int {
        val base = platformColor ?: PALETTE[Math.floorMod(stableHash(authorId), PALETTE.size)]
        return readable(base or 0xFF000000.toInt())
    }

    /** 往白色混，直到亮度夠；混的比例用二分逼近，最多 8 步。 */
    fun readable(argb: Int): Int {
        if (luminance(argb) >= MIN_LUMINANCE) return argb
        var lo = 0.0
        var hi = 1.0
        repeat(8) {
            val mid = (lo + hi) / 2
            if (luminance(mixWhite(argb, mid)) >= MIN_LUMINANCE) hi = mid else lo = mid
        }
        return mixWhite(argb, hi)
    }

    fun luminance(argb: Int): Double {
        fun channel(c: Int): Double {
            val v = c / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    private fun mixWhite(argb: Int, t: Double): Int {
        fun mix(c: Int) = (c + (255 - c) * t).toInt().coerceIn(0, 255)
        val r = mix((argb shr 16) and 0xFF)
        val g = mix((argb shr 8) and 0xFF)
        val b = mix(argb and 0xFF)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** String.hashCode 在各平台一致，夠用；不用密碼學雜湊。 */
    private fun stableHash(s: String): Int = s.hashCode()
}
