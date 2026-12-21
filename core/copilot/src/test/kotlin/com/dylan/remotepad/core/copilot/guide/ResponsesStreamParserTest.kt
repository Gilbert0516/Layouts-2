package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResponsesStreamParserTest {

    @Test
    fun searchQueryEmittedOnceAnnotationsAndUsage() {
        val events = ArrayList<GuideEvent>()
        val parser = ResponsesStreamParser { events += it }
        parser.onEvent("response.created", """{"type":"response.created","response":{"id":"resp_1","status":"in_progress"}}""")
        parser.onEvent(
            "response.output_item.added",
            """{"type":"response.output_item.added","output_index":0,"item":{"id":"ws_1","type":"web_search_call","status":"in_progress"}}""",
        )
        assertTrue(events.isEmpty())
        parser.onEvent(
            "response.output_item.done",
            """{"type":"response.output_item.done","output_index":0,"item":{"id":"ws_1","type":"web_search_call","status":"completed","action":{"type":"search","query":"malenia guide"}}}""",
        )
        // 同一個 id 再來一次不重發
        parser.onEvent(
            "response.output_item.done",
            """{"type":"response.output_item.done","output_index":0,"item":{"id":"ws_1","type":"web_search_call","status":"completed","action":{"type":"search","query":"malenia guide"}}}""",
        )
        parser.onEvent("response.output_text.delta", """{"type":"response.output_text.delta","item_id":"msg_1","delta":"# Malenia"}""")
        parser.onEvent(
            "response.output_text.annotation.added",
            """{"type":"response.output_text.annotation.added","annotation_index":0,"annotation":{"type":"url_citation","url":"https://wiki.example/m","title":"Wiki","start_index":0,"end_index":5}}""",
        )
        parser.onEvent(
            "response.completed",
            """{"type":"response.completed","response":{"id":"resp_1","status":"completed",
               "output":[{"id":"ws_1","type":"web_search_call","status":"completed","action":{"type":"search","query":"malenia guide"}},
                         {"id":"msg_1","type":"message","content":[{"type":"output_text","text":"# Malenia","annotations":[{"type":"url_citation","url":"https://wiki.example/m","title":"Wiki"},{"type":"url_citation","url":"https://other.example/z","title":"Other"}]}]}],
               "usage":{"input_tokens":3000,"output_tokens":420}}}""",
        )
        assertEquals(listOf(GuideEvent.Searching("malenia guide"), GuideEvent.Text("# Malenia")), events)
        assertTrue(parser.completed)
        assertNull(parser.finalError)
        val result = parser.finish()
        assertEquals(1, result.searchCount)
        assertEquals(listOf("https://wiki.example/m", "https://other.example/z"), result.sources.map { it.url })
        assertEquals(CopilotUsage(3000, 420), result.usage)
    }

    @Test
    fun failedAndRateLimit() {
        val parser = ResponsesStreamParser { }
        parser.onEvent(null, """{"type":"error","code":"rate_limit_exceeded","message":"slow down"}""")
        assertEquals(CopilotError.RateLimited, parser.finalError)

        val failed = ResponsesStreamParser { }
        failed.onEvent(null, """{"type":"response.failed","response":{"error":{"code":"server_error","message":"x"}}}""")
        assertEquals(CopilotError.Server(500), failed.finalError)
    }

    @Test
    fun incompleteByTokenLimitWithTextIsDone() {
        val parser = ResponsesStreamParser { }
        parser.onEvent(null, """{"type":"response.output_text.delta","delta":"partial"}""")
        parser.onEvent(null, """{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}""")
        assertNull(parser.finalError)
        assertTrue(parser.completed)
    }
}
