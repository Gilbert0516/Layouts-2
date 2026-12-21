package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MessagesStreamParserTest {

    private fun run(parser: MessagesStreamParser, sse: String) {
        val sseParser = SseParser()
        (sseParser.feed(sse) + sseParser.finish()).forEach { parser.onEvent(it.event, it.data) }
    }

    private fun sse(type: String, json: String) = "event: $type\ndata: $json\n\n"

    private val searchRound = buildString {
        append(sse("message_start", """{"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","content":[],"usage":{"input_tokens":1200,"output_tokens":3}}}"""))
        append(sse("content_block_start", """{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{}}}"""))
        append(sse("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"query\": \"elden"}}"""))
        append(sse("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":" ring malenia\"}"}}"""))
        append(sse("content_block_stop", """{"type":"content_block_stop","index":0}"""))
        append(sse("content_block_start", """{"type":"content_block_start","index":1,"content_block":{"type":"web_search_tool_result","tool_use_id":"srvtoolu_1","content":[{"type":"web_search_result","url":"https://a.wiki/malenia","title":"Malenia - Wiki","encrypted_content":"EC1","page_age":null},{"type":"web_search_result","url":"https://b.guide/x","title":"B guide","encrypted_content":"EC2"}]}}"""))
        append(sse("content_block_stop", """{"type":"content_block_stop","index":1}"""))
    }

    @Test
    fun fullStreamSearchesTextSourcesUsage() {
        val events = ArrayList<GuideEvent>()
        val parser = MessagesStreamParser { events += it }
        run(
            parser,
            searchRound +
                sse("content_block_start", """{"type":"content_block_start","index":2,"content_block":{"type":"text","text":""}}""") +
                sse("content_block_delta", """{"type":"content_block_delta","index":2,"delta":{"type":"text_delta","text":"# Malenia\n"}}""") +
                sse("content_block_delta", """{"type":"content_block_delta","index":2,"delta":{"type":"citations_delta","citation":{"type":"web_search_result_location","url":"https://b.guide/x","title":"B guide","cited_text":"dodge","encrypted_index":"E"}}}""") +
                sse("content_block_delta", """{"type":"content_block_delta","index":2,"delta":{"type":"text_delta","text":"1. Dodge"}}""") +
                sse("content_block_stop", """{"type":"content_block_stop","index":2}""") +
                sse("ping", """{"type":"ping"}""") +
                sse("message_delta", """{"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"output_tokens":350,"server_tool_use":{"web_search_requests":1}}}""") +
                sse("message_stop", """{"type":"message_stop"}"""),
        )
        assertEquals(
            listOf(GuideEvent.Searching("elden ring malenia"), GuideEvent.Text("# Malenia\n"), GuideEvent.Text("1. Dodge")),
            events,
        )
        assertNull(parser.error)
        assertEquals("end_turn", parser.stopReason)
        val result = parser.finish()
        assertEquals("# Malenia\n1. Dodge", result.markdown)
        // 引用的排前面，搜尋結果去重後在後
        assertEquals(listOf("https://b.guide/x", "https://a.wiki/malenia"), result.sources.map { it.url })
        assertEquals("Malenia - Wiki", result.sources[1].title)
        assertEquals(1, result.searchCount)
        assertEquals(CopilotUsage(1200, 350), result.usage)
        assertTrue(result.searched)
    }

    @Test
    fun pauseTurnRebuildsAssistantContentWithRawSearchResult() {
        val events = ArrayList<GuideEvent>()
        val parser = MessagesStreamParser { events += it }
        parser.beginRound()
        run(
            parser,
            searchRound +
                sse("message_delta", """{"type":"message_delta","delta":{"stop_reason":"pause_turn"},"usage":{"output_tokens":40,"server_tool_use":{"web_search_requests":1}}}"""),
        )
        assertEquals("pause_turn", parser.stopReason)
        val content = parser.roundContent().map { it as JsonObject }
        assertEquals(listOf("server_tool_use", "web_search_tool_result"), content.map { it["type"]!!.jsonPrimitive.content })
        val toolUse = content[0]
        assertEquals("srvtoolu_1", toolUse["id"]!!.jsonPrimitive.content)
        assertEquals("elden ring malenia", (toolUse["input"] as JsonObject)["query"]!!.jsonPrimitive.content)
        // 原樣保留 encrypted_content
        assertTrue(content[1].toString().contains("\"encrypted_content\":\"EC1\""))

        parser.beginRound()
        run(
            parser,
            sse("message_start", """{"type":"message_start","message":{"usage":{"input_tokens":2000,"output_tokens":1}}}""") +
                sse("content_block_start", """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""") +
                sse("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Done"}}""") +
                sse("message_delta", """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":60,"server_tool_use":{"web_search_requests":2}}}"""),
        )
        val result = parser.finish()
        assertEquals("Done", result.markdown)
        assertEquals(3, result.searchCount)
        assertEquals(CopilotUsage(3200, 100), result.usage)
    }

    @Test
    fun searchToolErrorIsNotFailure() {
        val events = ArrayList<GuideEvent>()
        val parser = MessagesStreamParser { events += it }
        run(
            parser,
            sse("content_block_start", """{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"s1","name":"web_search","input":{"query":"boss"}}}""") +
                sse("content_block_stop", """{"type":"content_block_stop","index":0}""") +
                sse("content_block_start", """{"type":"content_block_start","index":1,"content_block":{"type":"web_search_tool_result","tool_use_id":"s1","content":{"type":"web_search_tool_result_error","error_code":"max_uses_exceeded"}}}""") +
                sse("content_block_start", """{"type":"content_block_start","index":2,"content_block":{"type":"text","text":""}}""") +
                sse("content_block_delta", """{"type":"content_block_delta","index":2,"delta":{"type":"text_delta","text":"From memory"}}""") +
                sse("message_delta", """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":5}}"""),
        )
        assertNull(parser.error)
        assertEquals(GuideEvent.Searching("boss"), events.first())
        val result = parser.finish()
        assertEquals("From memory", result.markdown)
        assertTrue(result.searchIncomplete)
        assertTrue(result.sources.isEmpty())
    }

    @Test
    fun errorEventMapsOverloaded() {
        val parser = MessagesStreamParser { }
        run(parser, sse("error", """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""))
        assertEquals(CopilotError.Server(529), parser.error)
    }

    @Test
    fun httpErrorMapping() {
        assertEquals(CopilotError.SearchDisabled, httpError(400, """{"error":{"type":"invalid_request_error","message":"Web search is not enabled for your organization"}}"""))
        assertTrue(httpError(400, "bad") is CopilotError.Malformed)
        assertEquals(CopilotError.Unauthorized, httpError(401, ""))
        assertEquals(CopilotError.RateLimited, httpError(402, ""))
        assertEquals(CopilotError.Server(503), httpError(503, ""))
    }
}
