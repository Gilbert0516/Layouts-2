package com.dylan.remotepad.core.live.chat

/**
 * 聊天疊加的排版（docs/28 §5.1）：「名字：內容」自動換行、由下往上排、放不下的往上擠掉。
 * 純邏輯：量字寬交給 [TextMeasurer]，Android 那邊用 Paint，測試用固定字寬。
 *
 * 換行規則：
 * - 拉丁類文字在空白處斷，一個字比整行還寬才在字中間斷（網址、一長串 emote 名）。
 * - 中日文、泰文、emoji 每個字都可以斷（StaticLayout 也是這樣斷 CJK）。
 * - 每則最多 [Spec.maxLinesPerMessage] 行，超過的最後一行補「…」：一則洗版長文不能把整個聊天框佔掉。
 * - 最新的一則放最下面；往上一則一則放，放不下的整則丟掉（不畫半則）。最新那一則自己就比框高時
 *   只留它最後幾行。
 */
internal fun interface TextMeasurer {
    /** @param name 名字用粗體，寬度不同 */
    fun width(text: String, name: Boolean): Float
}

internal data class OverlayEntry(val name: String, val nameColor: Int, val text: String)

internal data class ChatRun(val text: String, val x: Float, val name: Boolean)

/** @param top 這一行的上緣（像素，從點陣圖頂端算） */
internal data class ChatLine(val entryIndex: Int, val top: Float, val runs: List<ChatRun>)

/** @param contentTop 最上面那一行的上緣減掉內距，底板從這裡畫到點陣圖底部；沒有任何行時為 null */
internal data class ChatLayoutResult(val lines: List<ChatLine>, val contentTop: Float?)

internal object ChatLayout {

    data class Spec(
        val width: Float,
        val height: Float,
        val padding: Float,
        val lineHeight: Float,
        val messageGap: Float,
        val maxLinesPerMessage: Int = 4,
    )

    const val SEPARATOR = ": "
    const val ELLIPSIS = "…"

    /** [entries] 由舊到新。 */
    fun layout(entries: List<OverlayEntry>, spec: Spec, measurer: TextMeasurer): ChatLayoutResult {
        val maxWidth = spec.width - spec.padding * 2
        if (entries.isEmpty() || maxWidth <= 0f || spec.lineHeight <= 0f) return ChatLayoutResult(emptyList(), null)
        val bottomLimit = spec.height - spec.padding
        val topLimit = spec.padding
        var y = bottomLimit
        val placed = ArrayList<List<ChatLine>>()
        for (index in entries.indices.reversed()) {
            val lines = wrap(entries[index].name, entries[index].text, maxWidth, spec.maxLinesPerMessage, measurer)
            if (lines.isEmpty()) continue
            val blockHeight = lines.size * spec.lineHeight
            if (y - blockHeight < topLimit) {
                if (placed.isEmpty()) {
                    // 最新的一則自己就放不下：只留最後幾行
                    val fit = ((y - topLimit) / spec.lineHeight).toInt()
                    if (fit > 0) placed += place(index, lines.takeLast(fit), y, spec)
                }
                break
            }
            placed += place(index, lines, y, spec)
            y -= blockHeight + spec.messageGap
        }
        val ordered = placed.asReversed().flatten()
        val top = ordered.firstOrNull()?.top?.minus(spec.padding)
        return ChatLayoutResult(ordered, top)
    }

    private fun place(index: Int, lines: List<List<ChatRun>>, bottom: Float, spec: Spec): List<ChatLine> {
        val top = bottom - lines.size * spec.lineHeight
        return lines.mapIndexed { i, runs -> ChatLine(index, top + i * spec.lineHeight, runs) }
    }

    // ---- 換行 ----

    private data class Seg(val text: String, val name: Boolean, val space: Boolean, val width: Float)

    /** 一則訊息換成幾行，每行是幾段（名字段、內文段）與各段的 x。 */
    fun wrap(name: String, text: String, maxWidth: Float, maxLines: Int, measurer: TextMeasurer): List<List<ChatRun>> {
        val units = ArrayList<Seg>()
        if (name.isNotEmpty()) {
            // 冒號黏在名字最後一段上：不能讓冒號自己掉到下一行
            val pieces = tokenize(name).toMutableList()
            val last = pieces.indexOfLast { it.isNotBlank() }
            if (last >= 0) pieces[last] = pieces[last] + SEPARATOR.trimEnd() else pieces += SEPARATOR.trimEnd()
            pieces.forEach { units += unit(it, name = true, measurer) }
            units += unit(" ", name = false, measurer)
        }
        tokenize(text).forEach { units += unit(it, name = false, measurer) }

        val lines = ArrayList<MutableList<Seg>>()
        var line = ArrayList<Seg>()
        var lineWidth = 0f

        fun pushLine() {
            while (line.isNotEmpty() && line.last().space) line.removeAt(line.size - 1)
            if (line.isNotEmpty()) lines += line
            line = ArrayList()
            lineWidth = 0f
        }

        for (u in units) {
            if (u.space) {
                // 行首的空白不要
                if (line.isEmpty()) continue
                line += u
                lineWidth += u.width
                continue
            }
            if (lineWidth + u.width <= maxWidth) {
                line += u
                lineWidth += u.width
                continue
            }
            if (u.width <= maxWidth) {
                // 放到下一行；行尾的空白在 pushLine 裡拿掉
                pushLine()
                line += u
                lineWidth = u.width
                continue
            }
            // 一個字比整行還寬：先把目前這行收掉，再一個字元一個字元切
            if (line.isNotEmpty()) pushLine()
            for (piece in splitByWidth(u, maxWidth, measurer)) {
                if (lineWidth + piece.width > maxWidth && line.isNotEmpty()) pushLine()
                line += piece
                lineWidth += piece.width
            }
        }
        pushLine()

        if (lines.size > maxLines) {
            val kept = lines.take(maxLines).toMutableList()
            kept[kept.size - 1] = ellipsize(kept.last(), maxWidth, measurer)
            return kept.map(::toRuns)
        }
        return lines.map(::toRuns)
    }

    private fun ellipsize(line: List<Seg>, maxWidth: Float, measurer: TextMeasurer): MutableList<Seg> {
        val out = line.toMutableList()
        val name = out.lastOrNull()?.name ?: false
        val dots = unit(ELLIPSIS, name, measurer)
        while (out.isNotEmpty() && out.sumOf { it.width.toDouble() } + dots.width > maxWidth) out.removeAt(out.size - 1)
        while (out.isNotEmpty() && out.last().space) out.removeAt(out.size - 1)
        out += dots.copy(name = out.lastOrNull()?.name ?: name)
        return out
    }

    private fun toRuns(line: List<Seg>): List<ChatRun> {
        val runs = ArrayList<ChatRun>()
        var x = 0f
        val sb = StringBuilder()
        var runX = 0f
        var runName: Boolean? = null
        for (u in line) {
            if (runName != null && runName != u.name) {
                runs += ChatRun(sb.toString(), runX, runName)
                sb.setLength(0)
                runX = x
            }
            if (sb.isEmpty()) runX = x
            runName = u.name
            sb.append(u.text)
            x += u.width
        }
        if (runName != null && sb.isNotEmpty()) runs += ChatRun(sb.toString(), runX, runName)
        return runs
    }

    private fun splitByWidth(u: Seg, maxWidth: Float, measurer: TextMeasurer): List<Seg> {
        val out = ArrayList<Seg>()
        val sb = StringBuilder()
        var i = 0
        val s = u.text
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val candidate = sb.toString() + ch
            if (sb.isNotEmpty() && measurer.width(candidate, u.name) > maxWidth) {
                out += unit(sb.toString(), u.name, measurer)
                sb.setLength(0)
            }
            sb.append(ch)
            i += Character.charCount(cp)
        }
        if (sb.isNotEmpty()) out += unit(sb.toString(), u.name, measurer)
        return out
    }

    private fun unit(text: String, name: Boolean, measurer: TextMeasurer): Seg =
        Seg(text, name, text.isNotEmpty() && text.isBlank(), measurer.width(text, name))

    /** 切成「空白段、可隨處斷的單字元、其餘連續字元」三種片段。 */
    fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var mode = 0 // 0 = 無、1 = 空白、2 = 單字
        var i = 0
        fun flush() {
            if (sb.isNotEmpty()) out += sb.toString()
            sb.setLength(0)
            mode = 0
        }
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            when {
                // 換行與 tab 一律當空白：聊天疊加不保留使用者的換行
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> {
                    if (mode != 1) flush()
                    mode = 1
                    sb.append(' ')
                }
                // ZWJ、變體選擇符、膚色修飾要黏在前一個字上，不然 emoji 組合會被拆開量、拆開換行
                isJoiner(cp) -> {
                    val ch = String(Character.toChars(cp))
                    when {
                        sb.isNotEmpty() -> sb.append(ch)
                        out.isNotEmpty() -> out[out.size - 1] = out.last() + ch
                        else -> sb.append(ch)
                    }
                }
                breaksAnywhere(cp) -> {
                    flush()
                    val ch = String(Character.toChars(cp))
                    // 「emoji＋ZWJ＋emoji」的後半段接回前一段
                    if (out.isNotEmpty() && out.last().endsWith(ZWJ)) out[out.size - 1] = out.last() + ch else out += ch
                }
                else -> {
                    if (mode != 2) flush()
                    mode = 2
                    sb.appendCodePoint(cp)
                }
            }
            i += n
        }
        flush()
        return out
    }

    private const val ZWJ = "\u200D"

    private fun isJoiner(cp: Int): Boolean = cp == 0x200D || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF

    private fun breaksAnywhere(cp: Int): Boolean {
        if (cp >= 0x1F000) return !isJoiner(cp) // emoji 與符號
        if (cp in 0x2600..0x27BF) return true // 雜項符號、dingbats
        return when (Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.BOPOMOFO,
            // 泰文沒有空白斷詞，逐字斷不漂亮但不會溢出（StaticLayout 有字典可以斷，這裡沒有）
            Character.UnicodeScript.THAI,
            -> true
            else -> cp in 0x3000..0x303F || cp in 0xFF00..0xFFEF // CJK 標點與全形
        }
    }
}
