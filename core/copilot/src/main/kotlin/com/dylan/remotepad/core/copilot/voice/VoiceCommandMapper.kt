package com.dylan.remotepad.core.copilot.voice

import java.text.Normalizer

/**
 * 把一句辨識結果對到語音指令（docs/23/06 §3.8「比對」）。純 Kotlin，不碰 Android。
 *
 * 1. 正規化：NFKC（全形轉半形）、小寫、去掉標點與空白（保留文字、數字與組合記號，泰文與天城文的母音記號不能丟）。
 * 2. 整句等於任一關鍵詞或使用者同義詞 → 命中。
 * 3. 否則「包含關鍵詞，且整句長度 ≤ 關鍵詞長度 + [SLACK]」→ 命中。
 *
 * [VoiceBindings.isEnabled] 為 false 的指令整條跳過；同一階段多條命中時取關鍵詞最長的那條
 * （「取消靜音」優先於「靜音」），一樣長時取 [VoiceCommandId] 宣告順序前面的。
 * 不命中回 null，呼叫端把整句當成問題送模型。
 *
 * @param keywords 內建關鍵詞（[VoiceCommandTable.load] 讀 `strings_voice.xml`）。
 * @param bindings 使用者的自訂表：停用與同義詞在這裡生效。
 */
class VoiceCommandMapper(
    keywords: Map<VoiceCommandId, List<String>>,
    bindings: VoiceBindings,
) {
    private class Phrase(val id: VoiceCommandId, val text: String)

    /** 已正規化、去重、按長度由長到短排好的說法。 */
    private val phrases: List<Phrase> = VoiceCommandId.entries
        .filter { bindings.isEnabled(it) }
        .flatMap { id ->
            (keywords[id].orEmpty() + bindings.synonyms(id))
                .map(::normalize)
                .filter { it.isNotEmpty() }
                .distinct()
                .map { Phrase(id, it) }
        }
        // sortedByDescending 是穩定排序：一樣長時保留 enum 順序
        .sortedByDescending { it.text.length }

    fun match(utterance: String): VoiceCommandId? {
        val said = normalize(utterance)
        if (said.isEmpty()) return null
        phrases.firstOrNull { it.text == said }?.let { return it.id }
        return phrases.firstOrNull { said.length <= it.text.length + SLACK && said.contains(it.text) }?.id
    }

    companion object {
        /** 「包含關鍵詞」時整句最多比關鍵詞多幾個字元。 */
        const val SLACK: Int = 4

        fun normalize(text: String): String {
            // lowercase() 用 Locale.ROOT：土耳其語大寫 İ 會變成 i 加 U+0307 組合點，和關鍵詞的 i 對不上，所以把那個點去掉
            val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().replace("\u0307", "")
            val out = StringBuilder(folded.length)
            for (c in folded) {
                if (c.isLetterOrDigit() || c.isCombiningMark()) out.append(c)
            }
            return out.toString()
        }

        private fun Char.isCombiningMark(): Boolean = when (Character.getType(this).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
            else -> false
        }
    }
}
