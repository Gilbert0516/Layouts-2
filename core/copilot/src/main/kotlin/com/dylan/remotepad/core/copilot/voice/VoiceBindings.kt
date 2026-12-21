package com.dylan.remotepad.core.copilot.voice

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * 一條語音指令的使用者自訂（docs/23/06 §3.8）：改鍵、加同義詞、關掉。
 *
 * 全部欄位都有預設值，所以「沒改過」就是 `VoiceBindingEntry()`；[VoiceBindings.withEntry]
 * 會把這種條目整條拿掉，存下來的 JSON 只留真的改過的指令。
 *
 * @param buttons [com.dylan.remotepad.core.session.ControllerButton] 的位元遮罩；null 表示用預設動作。
 * @param synonyms 使用者自己加的說法，跟內建關鍵詞（`strings_voice.xml`）一起比對。
 */
@Serializable
data class VoiceBindingEntry(
    val buttons: Int? = null,
    val synonyms: List<String> = emptyList(),
    val enabled: Boolean = true,
)

/**
 * 語音指令的自訂表，key 是 [VoiceCommandId.id]（上線後不能改，所以存 id 字串而不是 enum 名）。
 * 存在 `CopilotPreferences.setVoiceBindings` 的 JSON 欄位裡。
 */
@Serializable
data class VoiceBindings(val entries: Map<String, VoiceBindingEntry> = emptyMap()) {

    fun entry(id: VoiceCommandId): VoiceBindingEntry = entries[id.id] ?: VoiceBindingEntry()

    fun isEnabled(id: VoiceCommandId): Boolean = entry(id).enabled

    fun synonyms(id: VoiceCommandId): List<String> = entry(id).synonyms

    /** 改過鍵就是按鍵脈衝；0 當成沒改（空遮罩按下去什麼都不會發生）。 */
    fun actionFor(id: VoiceCommandId): VoiceAction =
        entry(id).buttons?.takeIf { it != 0 }?.let { VoiceAction.Buttons(it) } ?: id.defaultAction

    /** 回一份換掉 [id] 條目的新表；條目等於預設值時整條移除。 */
    fun withEntry(id: VoiceCommandId, entry: VoiceBindingEntry): VoiceBindings {
        val next = entries.toMutableMap()
        if (entry == VoiceBindingEntry()) next.remove(id.id) else next[id.id] = entry
        return VoiceBindings(next)
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        val DEFAULT: VoiceBindings = VoiceBindings()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        /** 空字串或壞掉的 JSON 一律回預設表，不拋例外：自訂表壞了最多就是回到出廠值。 */
        fun parse(json: String): VoiceBindings {
            if (json.isBlank()) return DEFAULT
            return try {
                this.json.decodeFromString(serializer(), json)
            } catch (_: SerializationException) {
                DEFAULT
            } catch (_: IllegalArgumentException) {
                DEFAULT
            }
        }
    }
}
