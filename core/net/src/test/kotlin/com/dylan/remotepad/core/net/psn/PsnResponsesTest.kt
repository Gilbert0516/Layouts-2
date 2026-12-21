package com.dylan.remotepad.core.net.psn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 回應狀態碼與內容的分流（27 A2）：Online ID 查詢的服務掛掉時要報 HTTP，不是 PARSE。 */
class PsnResponsesTest {

    @Test
    fun `server error is http even when error body is allowed`() {
        // 2026-11-15 實測的樣子：任何 ID 都回 500 加空內容
        val e = assertFailsWith<PsnException> {
            PsnResponses.bodyOrThrow(status = 500, text = "", allowErrorBody = true)
        }
        assertEquals(PsnException.Kind.HTTP, e.kind)
        assertEquals(500, e.status)
        val withBody = assertFailsWith<PsnException> {
            PsnResponses.bodyOrThrow(status = 503, text = """{"error":"down"}""", allowErrorBody = true)
        }
        assertEquals(PsnException.Kind.HTTP, withBody.kind)
        assertEquals(503, withBody.status)
    }

    @Test
    fun `client error body is handed back when allowed`() {
        // 服務用 4xx 回「查無此人」，內容要交給呼叫端判讀成 NOT_FOUND
        val body = """{"error":"User not found"}"""
        assertEquals(body, PsnResponses.bodyOrThrow(status = 404, text = body, allowErrorBody = true))
    }

    @Test
    fun `client error is http when error body is not allowed`() {
        // token 端點的 400 要原樣往上丟，exchangeCode 靠它的 status 判斷授權碼過期
        val e = assertFailsWith<PsnException> {
            PsnResponses.bodyOrThrow(status = 400, text = """{"error":"invalid_grant"}""", allowErrorBody = false)
        }
        assertEquals(PsnException.Kind.HTTP, e.kind)
        assertEquals(400, e.status)
    }

    @Test
    fun `empty body is parse`() {
        listOf(200 to false, 200 to true, 404 to true).forEach { (status, allow) ->
            val e = assertFailsWith<PsnException> {
                PsnResponses.bodyOrThrow(status = status, text = "  ", allowErrorBody = allow)
            }
            assertEquals(PsnException.Kind.PARSE, e.kind, "HTTP $status allowErrorBody=$allow")
        }
    }

    @Test
    fun `success body passes through`() {
        val body = """{"encoded_id":"CAcGBQQDAgE="}"""
        assertEquals(body, PsnResponses.bodyOrThrow(status = 200, text = body, allowErrorBody = false))
        assertEquals(body, PsnResponses.bodyOrThrow(status = 200, text = body, allowErrorBody = true))
    }
}
