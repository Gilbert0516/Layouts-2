package com.dylan.remotepad.settings.copilot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.copilot.voice.VoiceBindingEntry
import com.dylan.remotepad.core.copilot.voice.VoiceBindings
import com.dylan.remotepad.core.copilot.voice.VoiceCommandId
import com.dylan.remotepad.core.data.prefs.CopilotPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 語音指令表（docs/23/06 §3.8）：開關、改鍵、加減同義詞，存成 [VoiceBindings] 的 JSON。
 *
 * 表本身以這裡的 [bindings] 為準、改完再寫回偏好：每次都從 DataStore 回流讀的話，
 * 連點兩下開關時第二下會拿到第一下還沒寫完的舊表，把第一下蓋掉。
 */
@HiltViewModel
class VoiceCommandsViewModel @Inject constructor(
    private val prefs: CopilotPreferences,
) : ViewModel() {

    private val _bindings = MutableStateFlow(VoiceBindings.DEFAULT)
    val bindings: StateFlow<VoiceBindings> = _bindings.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    init {
        viewModelScope.launch {
            _bindings.value = VoiceBindings.parse(prefs.settings.first().voiceBindingsJson)
            _loaded.value = true
        }
    }

    fun setEnabled(id: VoiceCommandId, enabled: Boolean) = edit(id) { it.copy(enabled = enabled) }

    /** [buttons] 為 null 表示回到預設動作。 */
    fun setButtons(id: VoiceCommandId, buttons: Int?) = edit(id) { it.copy(buttons = buttons?.takeIf { b -> b != 0 }) }

    /** 去頭尾空白、不分大小寫去重；空字串與過長的說法不收。 */
    fun addSynonym(id: VoiceCommandId, text: String): Boolean {
        val phrase = text.trim().replace(WHITESPACE, " ")
        if (phrase.isEmpty() || phrase.length > MAX_SYNONYM_CHARS) return false
        val current = _bindings.value.synonyms(id)
        if (current.size >= MAX_SYNONYMS) return false
        if (current.any { it.equals(phrase, ignoreCase = true) }) return true
        edit(id) { it.copy(synonyms = it.synonyms + phrase) }
        return true
    }

    fun removeSynonym(id: VoiceCommandId, phrase: String) = edit(id) { it.copy(synonyms = it.synonyms - phrase) }

    private fun edit(id: VoiceCommandId, transform: (VoiceBindingEntry) -> VoiceBindingEntry) {
        val current = _bindings.value
        val next = current.withEntry(id, transform(current.entry(id)))
        if (next == current) return
        _bindings.value = next
        viewModelScope.launch { prefs.setVoiceBindings(next.encode()) }
    }

    companion object {
        /** 一條指令最多幾個自訂說法；再多比對只會更容易誤命中。 */
        const val MAX_SYNONYMS: Int = 8
        const val MAX_SYNONYM_CHARS: Int = 30
        private val WHITESPACE = Regex("\\s+")
    }
}
