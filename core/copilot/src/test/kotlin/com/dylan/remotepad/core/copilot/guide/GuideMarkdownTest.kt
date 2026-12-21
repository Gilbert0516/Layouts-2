package com.dylan.remotepad.core.copilot.guide

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuideMarkdownTest {

    private fun text(s: String) = listOf(Inline.Text(s))

    @Test
    fun headingsOfEachLevel() {
        val blocks = GuideMarkdown.parse("# Title\n## Prep\n### Sub")
        assertEquals(
            listOf(Block.Heading(1, text("Title")), Block.Heading(2, text("Prep")), Block.Heading(3, text("Sub"))),
            blocks,
        )
    }

    @Test
    fun hashWithoutSpaceIsParagraph() {
        assertEquals(listOf(Block.Paragraph(text("#hashtag"))), GuideMarkdown.parse("#hashtag"))
    }

    @Test
    fun quoteLinesMerge() {
        val blocks = GuideMarkdown.parse("> First line\n> second line")
        assertEquals(listOf(Block.Quote(text("First line\nsecond line"))), blocks)
    }

    @Test
    fun bulletListWithBothMarkers() {
        val blocks = GuideMarkdown.parse("- one\n* two\n+ three")
        assertEquals(listOf(Block.BulletList(listOf(text("one"), text("two"), text("three")))), blocks)
    }

    @Test
    fun orderedListKeepsStartAndMergesContinuation() {
        val blocks = GuideMarkdown.parse("3. Go left\n   and keep going\n4) Jump")
        assertEquals(listOf(Block.OrderedList(3, listOf(text("Go left and keep going"), text("Jump")))), blocks)
    }

    @Test
    fun indentedSubItemFoldsIntoStep() {
        val blocks = GuideMarkdown.parse("1. Equip shield\n   - Greatshield works\n2. Block")
        assertEquals(
            listOf(Block.OrderedList(1, listOf(text("Equip shield\nGreatshield works"), text("Block")))),
            blocks,
        )
    }

    @Test
    fun paragraphsSplitByBlankLine() {
        val blocks = GuideMarkdown.parse("Line a\nline b\n\nLine c")
        assertEquals(listOf(Block.Paragraph(text("Line a\nline b")), Block.Paragraph(text("Line c"))), blocks)
    }

    @Test
    fun boldAndLinkInline() {
        val inlines = GuideMarkdown.inlines("Press **R2** then see [wiki](https://w.example/a) now")
        assertEquals(
            listOf(
                Inline.Text("Press "),
                Inline.Bold("R2"),
                Inline.Text(" then see "),
                Inline.Link("wiki", "https://w.example/a"),
                Inline.Text(" now"),
            ),
            inlines,
        )
    }

    @Test
    fun halfInputNeverThrows() {
        val partials = listOf("**粗", "## ", "#", "- ", "1.", "[文字](ht", "[文字", "**", "> ", "**a** **b", "[](", "***")
        for (p in partials) GuideMarkdown.parse(p)
        assertEquals(listOf(Block.Paragraph(listOf(Inline.Bold("粗")))), GuideMarkdown.parse("**粗"))
        assertEquals(listOf(Block.Heading(2, emptyList())), GuideMarkdown.parse("## "))
        assertEquals(listOf(Block.Paragraph(text("文字"))), GuideMarkdown.parse("[文字](ht"))
    }

    @Test
    fun tablesAndCodeFallBackToParagraph() {
        val blocks = GuideMarkdown.parse("| a | b |\n```kotlin")
        assertEquals(listOf(Block.Paragraph(text("| a | b |\n```kotlin"))), blocks)
    }

    private val template = """
        # Elden Ring: Malenia
        > Beat her with bleed build on PS5.
        ## Prep
        - Level 120
        - **Bleed** katana
        ## Steps
        1. Summon Mimic Tear
        2. Dodge Waterfowl Dance
        3. Heal after phase two
        ## Pitfalls
        - Dying to Waterfowl → run away first
    """.trimIndent()

    @Test
    fun stepsListIndexFindsStepsSection() {
        val blocks = GuideMarkdown.parse(template)
        val index = GuideMarkdown.stepsListIndex(blocks)
        val list = blocks[index] as Block.OrderedList
        assertEquals(3, list.items.size)
        assertEquals(text("Summon Mimic Tear"), list.items[0])
    }

    @Test
    fun stepsListIndexPrefersSecondSectionWhenPrepIsNumbered() {
        val md = "# T\n## Prep\n1. Level up\n2. Buy items\n## Steps\n1. Go\n2. Fight\n3. Win\n## Pitfalls\n- x"
        val blocks = GuideMarkdown.parse(md)
        val list = blocks[GuideMarkdown.stepsListIndex(blocks)] as Block.OrderedList
        assertEquals(text("Go"), list.items[0])
    }

    @Test
    fun stepsListIndexMissing() {
        assertEquals(-1, GuideMarkdown.stepsListIndex(GuideMarkdown.parse("Just a short answer.")))
        assertEquals(-1, GuideMarkdown.stepsListIndex(GuideMarkdown.parse("1. no heading\n2. list")))
        assertEquals(-1, GuideMarkdown.stepsListIndex(GuideMarkdown.parse("## Prep\n- a\n- b")))
    }

    @Test
    fun plainTextForCopy() {
        val plain = GuideMarkdown.plainText(GuideMarkdown.parse("## Steps\n1. Press **R2**\n2. Read [wiki](https://w.example)"))
        assertEquals("Steps\n\n1. Press R2\n2. Read wiki (https://w.example)", plain)
    }

    @Test
    fun fullTemplateBlockShapes() {
        val kinds = GuideMarkdown.parse(template).map { it::class.simpleName }
        assertEquals(
            listOf("Heading", "Quote", "Heading", "BulletList", "Heading", "OrderedList", "Heading", "BulletList"),
            kinds,
        )
        assertTrue(GuidePrompts.isRevision(template))
    }
}
