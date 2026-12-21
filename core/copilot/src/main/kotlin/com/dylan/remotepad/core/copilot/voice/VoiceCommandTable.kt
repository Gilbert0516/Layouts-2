package com.dylan.remotepad.core.copilot.voice

import android.content.Context
import com.dylan.remotepad.core.copilot.R

/**
 * 內建語音指令關鍵詞（docs/23/06 §3.8）：每條指令一個 `<string-array name="voice_cmd_<id>">`，
 * 放在 `core/copilot/res/values-xx/strings_voice.xml`，跟系統語系走。
 *
 * 用 `when` 直接對 `R.array`，不用 `getIdentifier`：漏一條編譯就會失敗，資源壓縮也不會誤刪。
 */
object VoiceCommandTable {

    fun load(context: Context): Map<VoiceCommandId, List<String>> {
        val res = context.resources
        return VoiceCommandId.entries.associateWith { id ->
            runCatching { res.getStringArray(arrayRes(id)).toList() }.getOrDefault(emptyList())
        }
    }

    private fun arrayRes(id: VoiceCommandId): Int = when (id) {
        VoiceCommandId.MAP -> R.array.voice_cmd_map
        VoiceCommandId.PAUSE -> R.array.voice_cmd_pause
        VoiceCommandId.SCREENSHOT -> R.array.voice_cmd_screenshot
        VoiceCommandId.SHARE -> R.array.voice_cmd_share
        VoiceCommandId.HOME -> R.array.voice_cmd_home
        VoiceCommandId.TOUCHPAD -> R.array.voice_cmd_touchpad
        VoiceCommandId.MIC -> R.array.voice_cmd_mic
        VoiceCommandId.DESCRIBE -> R.array.voice_cmd_describe
    }
}
