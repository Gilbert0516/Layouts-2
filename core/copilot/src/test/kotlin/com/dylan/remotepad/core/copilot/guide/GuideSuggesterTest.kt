package com.dylan.remotepad.core.copilot.guide

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GuideSuggesterTest {

    @Test
    fun parsesGameAndTopics() {
        val s = GuideSuggester.parse("""{"game":"Elden Ring","topics":["How to beat Margit","Stormveil Castle route"]}""")!!
        assertEquals("Elden Ring", s.game)
        assertEquals(listOf("How to beat Margit", "Stormveil Castle route"), s.topics)
    }

    @Test
    fun toleratesFencesAndExtraText() {
        val s = GuideSuggester.parse("Sure:\n```json\n{\"game\": null, \"topics\": [\"Boss tips\"]}\n```")!!
        assertNull(s.game)
        assertEquals(listOf("Boss tips"), s.topics)
    }

    @Test
    fun cleansTopicsAndDropsDuplicatesAndLongOnes() {
        val long = "x".repeat(60)
        val s = GuideSuggester.parse(
            """{"game":"unknown","topics":["- 瑪蓮妮亞打法。","瑪蓮妮亞打法","","$long",1,"a","b","c","d","e","f"]}""",
        )!!
        assertNull(s.game)
        assertEquals(listOf("瑪蓮妮亞打法", "a", "b", "c", "d", "e"), s.topics)
    }

    @Test
    fun rejectsEmptyOrBroken() {
        assertNull(GuideSuggester.parse("""{"game":null,"topics":[]}"""))
        assertNull(GuideSuggester.parse("no json here"))
        assertNull(GuideSuggester.parse("""{"game":"""))
    }
}
