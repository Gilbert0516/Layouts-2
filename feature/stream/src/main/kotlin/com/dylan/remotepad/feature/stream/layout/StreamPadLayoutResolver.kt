package com.dylan.remotepad.feature.stream.layout

import com.dylan.remotepad.core.data.prefs.StreamPadPreset
import com.dylan.remotepad.core.input.layout.BuiltInLayouts

/**
 * 串流頁這一刻要用的手柄佈局（15 §2.5、19 B2a）。
 *
 * @param preset 生效檔位，快捷面板照它打勾。[StreamPadPreset.CUSTOM] 解不開時這裡已經是退回後的值。
 * @param landscapeId 橫向（疊加與左右分割）要用的佈局 id；可能是內建，也可能是使用者的。
 * @param portraitId 直向（上下分割）要用的佈局 id，一律是內建的精簡或標準直向版。
 * @param customLayoutId 生效檔位是自訂時，用的是哪一份；其他檔位為 null。
 */
data class StreamPadSelection(
    val preset: StreamPadPreset,
    val landscapeId: String,
    val portraitId: String,
    val customLayoutId: String? = null,
)

/**
 * 檔位偏好 → 佈局 id 的純函式（19 B2a）。與 Android 無關，規則全在這裡、單測蓋得到。
 *
 * 規則：
 * 1. 自訂且 id 還在：用使用者的佈局。**小螢幕也尊重**——那是使用者自己調過的大小，
 *    硬退回標準反而會蓋掉他的決定。
 * 2. 自訂但 id 不在（被刪了、JSON 解不開、清單還沒載入）：退回精簡，再套第 3 條。
 * 3. 內建檔位照舊：小螢幕硬退回標準 > 使用者選的檔位 > 新預設（精簡）。
 *    小螢幕排最前面是因為它是「按不到」的問題，不是偏好問題。
 *
 * 直向那份不跟著自訂走：使用者的佈局都是在橫向編輯器做的（直向編輯另案，19 B2b），
 * 上下分割時手柄區仍用內建直向版，檔位由第 3 條決定。
 */
object StreamPadLayoutResolver {

    /**
     * @param preset 使用者存的檔位；null 代表從沒選過。
     * @param customLayoutId 存的自訂佈局 id；null 代表從沒選過。
     * @param availableCustomIds 目前讀得出來的使用者橫向佈局 id（不含內建）。
     * @param compactTooSmall 視窗是否小到精簡佈局按不準（[StreamWindow.compactTooSmall]）。
     */
    fun resolve(
        preset: StreamPadPreset?,
        customLayoutId: String?,
        availableCustomIds: Collection<String>,
        compactTooSmall: Boolean,
    ): StreamPadSelection {
        val builtIn = builtInPreset(preset, compactTooSmall)
        val portraitId = portraitIdOf(builtIn)
        if (preset == StreamPadPreset.CUSTOM && customLayoutId != null && customLayoutId in availableCustomIds) {
            return StreamPadSelection(
                preset = StreamPadPreset.CUSTOM,
                landscapeId = customLayoutId,
                portraitId = portraitId,
                customLayoutId = customLayoutId,
            )
        }
        return StreamPadSelection(
            preset = builtIn,
            landscapeId = landscapeIdOf(builtIn),
            portraitId = portraitId,
        )
    }

    /** 內建兩檔之間的選擇；自訂在這裡視為精簡（解不開時的退路）。 */
    private fun builtInPreset(preset: StreamPadPreset?, compactTooSmall: Boolean): StreamPadPreset = when {
        compactTooSmall -> StreamPadPreset.STANDARD
        preset == StreamPadPreset.STANDARD -> StreamPadPreset.STANDARD
        else -> StreamPadPreset.COMPACT
    }

    private fun landscapeIdOf(preset: StreamPadPreset): String =
        if (preset == StreamPadPreset.STANDARD) BuiltInLayouts.STANDARD_LANDSCAPE else BuiltInLayouts.STREAM_COMPACT_LANDSCAPE

    private fun portraitIdOf(preset: StreamPadPreset): String =
        if (preset == StreamPadPreset.STANDARD) BuiltInLayouts.STANDARD_PORTRAIT else BuiltInLayouts.STREAM_COMPACT_PORTRAIT
}
