package com.dylan.remotepad.core.copilot.guide

/** 行內片段。 */
sealed interface Inline {
    data class Text(val text: String) : Inline
    data class Bold(val text: String) : Inline
    data class Link(val text: String, val url: String) : Inline
}

/** 區塊。 */
sealed interface Block {
    data class Heading(val level: Int, val inlines: List<Inline>) : Block
    data class Paragraph(val inlines: List<Inline>) : Block
    data class Quote(val inlines: List<Inline>) : Block
    data class BulletList(val items: List<List<Inline>>) : Block
    data class OrderedList(val start: Int, val items: List<List<Inline>>) : Block
}

/**
 * 攻略版型用的極小 Markdown 解析器（docs/23/08 §3.5）。純 Kotlin，可單測。
 *
 * 支援 `#`～`######` 標題、`>` 引用、`-`／`*`／`+` 無序、`1.`／`1)` 有序、`**粗體**`、`[文字](url)`、段落。
 * 不支援表格、程式碼區塊、圖片：整行當段落文字。串流中會不斷重解析半截輸入，任何輸入都不丟例外：
 * 沒收尾的 `**粗` 當粗體、沒收尾的 `[文字](ht` 先只顯示文字、只有 `## ` 是空標題。
 *
 * 清單內縮排的子項目（例如步驟底下的 `   - 細節`）併進上一項、以換行隔開，不拆成新清單：
 * 步驟清單斷掉的話，勾選的步驟編號就會對不上。
 */
object GuideMarkdown {

    private val HEADING = Regex("^(#{1,6})(?:\\s+(.*))?$")
    private val BULLET = Regex("^[-*+](?:\\s+(.*))?$")
    private val ORDERED = Regex("^(\\d{1,9})[.)](?:\\s+(.*))?$")

    private enum class ListKind { BULLET, ORDERED }

    fun parse(markdown: String): List<Block> {
        val blocks = ArrayList<Block>()
        val paragraph = ArrayList<String>()
        val quote = ArrayList<String>()
        var listKind: ListKind? = null
        var listStart = 1
        val items = ArrayList<StringBuilder>()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) blocks += Block.Paragraph(inlines(paragraph.joinToString("\n")))
            paragraph.clear()
        }

        fun flushQuote() {
            if (quote.isNotEmpty()) blocks += Block.Quote(inlines(quote.joinToString("\n")))
            quote.clear()
        }

        fun flushList() {
            when (listKind) {
                ListKind.BULLET -> blocks += Block.BulletList(items.map { inlines(it.toString()) })
                ListKind.ORDERED -> blocks += Block.OrderedList(listStart, items.map { inlines(it.toString()) })
                null -> Unit
            }
            listKind = null
            items.clear()
        }

        fun flushAll() {
            flushParagraph()
            flushQuote()
            flushList()
        }

        for (raw in markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = raw.trim()
            if (line.isEmpty()) {
                flushAll()
                continue
            }
            val indented = raw.length - raw.trimStart().length >= 2

            val heading = HEADING.matchEntire(line)
            if (heading != null) {
                flushAll()
                blocks += Block.Heading(heading.groupValues[1].length, inlines(heading.groupValues[2].trim()))
                continue
            }

            if (line.startsWith(">")) {
                flushParagraph()
                flushList()
                quote += line.removePrefix(">").trimStart('>', ' ')
                continue
            }

            val bullet = BULLET.matchEntire(line)
            val ordered = if (bullet == null) ORDERED.matchEntire(line) else null
            if (bullet != null || ordered != null) {
                val content = (bullet?.groupValues?.get(1) ?: ordered?.groupValues?.get(2)).orEmpty().trim()
                val kind = if (bullet != null) ListKind.BULLET else ListKind.ORDERED
                // 清單內的縮排子項目：併進上一項
                if (listKind != null && indented && items.isNotEmpty()) {
                    if (content.isNotEmpty()) items.last().append('\n').append(content)
                    continue
                }
                flushParagraph()
                flushQuote()
                if (listKind != kind) {
                    flushList()
                    listKind = kind
                    listStart = ordered?.groupValues?.get(1)?.toIntOrNull() ?: 1
                }
                items += StringBuilder(content)
                continue
            }

            // 一般文字行：清單或引用裡的續行併進去，否則是段落
            when {
                listKind != null && items.isNotEmpty() -> items.last().let {
                    if (it.isNotEmpty()) it.append(' ')
                    it.append(line)
                }

                quote.isNotEmpty() -> quote += line
                else -> paragraph += line
            }
        }
        flushAll()
        return blocks
    }

    /** 行內解析：`**粗體**` 與 `[文字](url)`；其餘原樣。 */
    fun inlines(text: String): List<Inline> {
        val out = ArrayList<Inline>()
        val buffer = StringBuilder()

        fun flushText() {
            if (buffer.isNotEmpty()) {
                val last = out.lastOrNull()
                if (last is Inline.Text) out[out.lastIndex] = Inline.Text(last.text + buffer)
                else out += Inline.Text(buffer.toString())
                buffer.setLength(0)
            }
        }

        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c == '*' && i + 1 < n && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close < 0) {
                    // 串流中還沒收尾：剩下的當粗體，不把星號露出來
                    val rest = text.substring(i + 2)
                    flushText()
                    if (rest.isNotEmpty()) out += Inline.Bold(rest)
                    return out
                }
                if (close > i + 2) {
                    flushText()
                    out += Inline.Bold(text.substring(i + 2, close))
                }
                i = close + 2
                continue
            }
            if (c == '[') {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                    val label = text.substring(i + 1, closeBracket).replace("**", "")
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen < 0) {
                        // 網址還沒來齊：先只顯示文字
                        buffer.append(label)
                        flushText()
                        return out
                    }
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    flushText()
                    out += if (url.isEmpty()) Inline.Text(label) else Inline.Link(label, url)
                    i = closeParen + 1
                    continue
                }
            }
            buffer.append(c)
            i++
        }
        flushText()
        return mergeText(out)
    }

    private fun mergeText(list: List<Inline>): List<Inline> {
        if (list.size < 2) return list
        val out = ArrayList<Inline>(list.size)
        for (item in list) {
            val last = out.lastOrNull()
            if (item is Inline.Text && last is Inline.Text) out[out.lastIndex] = Inline.Text(last.text + item.text)
            else out += item
        }
        return out
    }

    /**
     * 「步驟」節＝第一個 `##` 節中、主體是 OrderedList 的那個；回傳該 OrderedList 在 blocks 裡的 index，找不到回 -1。
     *
     * 「主體」：這節的有序項目數不少於無序項目數。版型的第二個 `##` 就是步驟節，它合格時優先選它
     * （準備節偶爾也寫成編號清單，不能只看誰先出現）。
     */
    fun stepsListIndex(blocks: List<Block>): Int {
        data class Section(val firstOrdered: Int, val orderedItems: Int, val bulletItems: Int)

        val sections = ArrayList<Section>()
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i]
            if (b is Block.Heading && b.level == 2) {
                var firstOrdered = -1
                var ordered = 0
                var bullets = 0
                var j = i + 1
                while (j < blocks.size) {
                    val inner = blocks[j]
                    if (inner is Block.Heading && inner.level <= 2) break
                    when (inner) {
                        is Block.OrderedList -> {
                            if (firstOrdered < 0) firstOrdered = j
                            ordered += inner.items.size
                        }

                        is Block.BulletList -> bullets += inner.items.size
                        else -> Unit
                    }
                    j++
                }
                sections += Section(firstOrdered, ordered, bullets)
                i = j
            } else {
                i++
            }
        }
        val qualified = sections.filter { it.firstOrdered >= 0 && it.orderedItems >= it.bulletItems }
        if (qualified.isEmpty()) return -1
        val second = sections.getOrNull(1)
        return if (second != null && second in qualified) second.firstOrdered else qualified.first().firstOrdered
    }

    /** 複製用的純文字：粗體去星號、連結寫成「文字 (url)」，區塊之間空一行。 */
    fun plainText(blocks: List<Block>): String = blocks.joinToString("\n\n") { block ->
        when (block) {
            is Block.Heading -> plain(block.inlines)
            is Block.Paragraph -> plain(block.inlines)
            is Block.Quote -> plain(block.inlines)
            is Block.BulletList -> block.items.joinToString("\n") { "• " + plain(it) }
            is Block.OrderedList -> block.items.withIndex().joinToString("\n") { (k, item) -> "${block.start + k}. " + plain(item) }
        }
    }.trim()

    private fun plain(inlines: List<Inline>): String = inlines.joinToString("") {
        when (it) {
            is Inline.Text -> it.text
            is Inline.Bold -> it.text
            is Inline.Link -> if (it.text.isBlank() || it.text == it.url) it.url else "${it.text} (${it.url})"
        }
    }
}
