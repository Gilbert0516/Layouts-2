package com.dylan.remotepad.core.copilot.voice

import com.dylan.remotepad.core.session.ControllerButton

/** 語音指令命中後要做的事（docs/23/06 §3.8）。 */
sealed interface VoiceAction {
    /** 按鍵脈衝；[buttons] 是 [ControllerButton] 的位元遮罩，可以是組合鍵。 */
    data class Buttons(val buttons: Int) : VoiceAction

    /** app 自己截圖，不送主機。 */
    data object Screenshot : VoiceAction

    /** PS 鍵回首頁（走 RemoteSession.goHome）。 */
    data object Home : VoiceAction

    /** 主機麥克風靜音切換。 */
    data object MicToggle : VoiceAction

    /** 口述畫面（進 DESCRIBE 模式提問）。 */
    data object Describe : VoiceAction
}

/**
 * 預設 8 條指令。`id` 同時是字串資源名的後綴（`voice_cmd_<id>` 是 string-array 的同義詞表）
 * 與埋點值，上線後不能改。
 */
enum class VoiceCommandId(val id: String, val defaultAction: VoiceAction) {
    MAP("map", VoiceAction.Buttons(ControllerButton.OPTIONS)),
    PAUSE("pause", VoiceAction.Buttons(ControllerButton.OPTIONS)),
    SCREENSHOT("screenshot", VoiceAction.Screenshot),
    SHARE("share", VoiceAction.Buttons(ControllerButton.SHARE)),
    HOME("home", VoiceAction.Home),
    TOUCHPAD("touchpad", VoiceAction.Buttons(ControllerButton.TOUCHPAD)),
    MIC("mic", VoiceAction.MicToggle),
    DESCRIBE("describe", VoiceAction.Describe);

    companion object {
        fun fromId(id: String): VoiceCommandId? = entries.firstOrNull { it.id == id }
    }
}
