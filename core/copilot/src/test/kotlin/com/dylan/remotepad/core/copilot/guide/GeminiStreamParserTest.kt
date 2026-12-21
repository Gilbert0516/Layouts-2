package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GeminiStreamParserTest {

    @Test
    fun twoChunksLastHasGrounding() {
        val events = ArrayList<GuideEvent>()
        val parser = GeminiStreamParser { events += it }
        parser.onEvent(null, """{"candidates":[{"content":{"parts":[{"text":"# Boss\n"}],"role":"model"},"index":0}]}""")
        parser.onEvent(
            null,
            """{"candidates":[{"content":{"parts":[{"text":"thinking","thought":true},{"text":"1. Roll"}],"role":"model"},"finishReason":"STOP","index":0,
               "groundingMetadata":{"webSearchQueries":["boss guide","boss weakness"],
               "searchEntryPoint":{"renderedContent":"<div>chips</div>"},
               "groundingChunks":[{"web":{"uri":"https://vertexaisearch.example/r1","title":"wiki.example"}},{"web":{"uri":"https://vertexaisearch.example/r2","title":"guide.example"}},{"web":{"uri":"https://vertexaisearch.example/r1","title":"wiki.example"}}]}}],
               "usageMetadata":{"promptTokenCount":900,"candidatesTokenCount":200,"thoughtsTokenCount":50,"totalTokenCount":1150}}""",
        )
        assertEquals(listOf<GuideEvent>(GuideEvent.Text("# Boss\n"), GuideEvent.Text("1. Roll")), events)
        assertNull(parser.error)
        val result = parser.finish()
        assertEquals("# Boss\n1. Roll", result.markdown)
        assertEquals(2, result.sources.size)
        assertEquals("wiki.example", result.sources[0].title)
        assertEquals(2, result.searchCount)
        assertEquals("<div>chips</div>", result.searchSuggestionsHtml)
        assertEquals(CopilotUsage(900, 250), result.usage)
    }

    @Test
    fun safetyBlockIsRefused() {
        val parser = GeminiStreamParser { }
        parser.onEvent(null, """{"promptFeedback":{"blockReason":"SAFETY"}}""")
        assertEquals(CopilotError.Refused, parser.error)
    }
}
