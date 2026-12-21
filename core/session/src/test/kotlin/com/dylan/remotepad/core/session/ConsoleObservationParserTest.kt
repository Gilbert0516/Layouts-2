package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 從原生 VERBOSE 日誌解析主機端網路（[ConsoleObservationParser]）。
 *
 * 樣本是照 holepunch.c 的格式自己拼的（`print_candidate` 一行一則訊息、推播通知整段 pretty print），
 * 不是實機抓的原文——原文帶 token 與帳號，不能進版本庫。真機只能驗「上游的字句還是不是這樣」，
 * 這裡驗的是「字句是這樣時解析得對不對」。
 */
class ConsoleObservationParserTest {

    private fun block(header: String, address: String, mapped: String, port: Int, mappedPort: Int) = listOf(
        header,
        "Address: $address",
        "Mapped Address: $mapped",
        "Port: $port",
        "Mapped Port: $mappedPort",
    )

    private val localHeader = "--------------LOCAL CANDIDATE---------------------"
    private val remoteHeader = "--------------REMOTE CANDIDATE--------------------"
    private val stunHeader = "--------------STUN CANDIDATE--------------------"
    private val derivedHeader = "--------------DERIVED CANDIDATE--------------------"

    private fun ConsoleObservationParser.feed(lines: List<String>) = lines.forEach { accept(it) }

    @Test
    fun `candidate blocks become structured candidates`() {
        val parser = ConsoleObservationParser()
        parser.feed(block(localHeader, "192.168.1.20", "", 9295, 0))
        parser.feed(block(remoteHeader, "10.0.0.5", "", 9295, 9295))
        parser.feed(block(stunHeader, "203.0.113.7", "", 41000, 0))

        val observation = parser.snapshot(nowMillis = 123L)!!
        assertEquals(123L, observation.observedAtMillis)
        assertEquals(
            listOf(
                ConsoleCandidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", 9295, null, 0),
                // 上游把 STATIC 印成 REMOTE CANDIDATE
                ConsoleCandidate(ConsoleCandidate.Type.STATIC, "10.0.0.5", 9295, null, 9295),
                ConsoleCandidate(ConsoleCandidate.Type.STUN, "203.0.113.7", 41000, null, 0),
            ),
            observation.candidates,
        )
        // 串起來的判讀：STATIC 是私有位址 → 主機那邊有多層 NAT
        assertEquals(true, observation.assess().multiLayerNat)
    }

    @Test
    fun `the selected candidate reprint is not counted twice and nothing after it is taken`() {
        val parser = ConsoleObservationParser()
        parser.feed(block(localHeader, "192.168.1.20", "", 9295, 0))
        parser.feed(block(stunHeader, "203.0.113.7", "", 41000, 0))
        // check_candidates 選中之後先印 Selected Candidate，再把選中的那個印一次（holepunch.c:4503）
        parser.accept("Selected Candidate")
        parser.feed(block(stunHeader, "203.0.113.7", "", 41000, 0))
        // 之後的塊（如果有）不屬於這一輪
        parser.feed(block(derivedHeader, "198.51.100.9", "", 50000, 0))

        val candidates = parser.snapshot(0L)!!.candidates
        assertEquals(2, candidates.size)
        assertEquals(listOf(ConsoleCandidate.Type.LOCAL, ConsoleCandidate.Type.STUN), candidates.map { it.type })
    }

    @Test
    fun `identical candidates are kept once`() {
        val parser = ConsoleObservationParser()
        parser.feed(block(stunHeader, "203.0.113.7", "", 41000, 0))
        parser.feed(block(stunHeader, "203.0.113.7", "", 41000, 0))
        assertEquals(1, parser.snapshot(0L)!!.candidates.size)
    }

    @Test
    fun `other threads' lines interleaved inside a block do not break it`() {
        val parser = ConsoleObservationParser()
        parser.feed(
            listOf(
                localHeader,
                "Address: 192.168.1.20",
                "websocket_thread_func: Received WebSocket frame with 312 bytes of payload.",
                "Mapped Address: ",
                "Port: 9295",
                "Received notification of type 4",
                "Mapped Port: 0",
            ),
        )
        assertEquals(
            listOf(ConsoleCandidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", 9295, null, 0)),
            parser.snapshot(0L)!!.candidates,
        )
    }

    @Test
    fun `an unknown candidate type swallows its own fields`() {
        val parser = ConsoleObservationParser()
        parser.feed(block(localHeader, "192.168.1.20", "", 9295, 0))
        // 不認得的類型：它的欄位不能掛到上一塊或下一塊上
        parser.feed(block("--------------CANDIDATE TYPE UNKNOWN--------------", "1.2.3.4", "", 1, 1))
        assertEquals(1, parser.snapshot(0L)!!.candidates.size)
    }

    @Test
    fun `a block cut short by a new header is dropped`() {
        val parser = ConsoleObservationParser()
        parser.feed(listOf(localHeader, "Address: 192.168.1.20", "Mapped Address: "))
        parser.feed(block(stunHeader, "203.0.113.7", "", 41000, 0))
        assertEquals(listOf(ConsoleCandidate.Type.STUN), parser.snapshot(0L)!!.candidates.map { it.type })
    }

    @Test
    fun `a multi-line message is split into lines`() {
        val parser = ConsoleObservationParser()
        parser.accept(block(stunHeader, "203.0.113.7", "", 41000, 0).joinToString("\n"))
        assertEquals(1, parser.snapshot(0L)!!.candidates.size)
    }

    @Test
    fun `nothing seen means no observation`() {
        val parser = ConsoleObservationParser()
        parser.accept("chiaki_holepunch_session_create: Waiting for websocket to open...")
        assertNull(parser.snapshot(0L))
    }

    // ---- natType ----

    /** 推播通知 pretty print 之後的樣子：payload 是字串，內層 JSON 的引號跳脫一層。 */
    private fun offerNotification(platform: String?, natType: Int, action: String = "OFFER"): String {
        val localPeer = if (platform == null) {
            "\\\"localPeerAddr\\\":\\\"\\\""
        } else {
            "\\\"localPeerAddr\\\":{\\\"accountId\\\":\\\"1234567890\\\",\\\"platform\\\":\\\"$platform\\\"}"
        }
        val body = "{\\\"action\\\":\\\"$action\\\",\\\"reqId\\\":1,\\\"error\\\":0," +
            "\\\"connRequest\\\":{\\\"sid\\\":1,\\\"peerSid\\\":2,\\\"skey\\\":\\\"AAAA\\\"," +
            "\\\"natType\\\":$natType,\\\"candidate\\\":[],\\\"defaultRouteMacAddr\\\":\\\"aa:bb:cc:dd:ee:ff\\\"," +
            "$localPeer,\\\"localHashedId\\\":\\\"BBBB\\\"}}"
        return """
            {
              "dataType": "psn:sessionManager:sys:rps:sessionMessage:created",
              "body": {
                "data": {
                  "sessionMessage": {
                    "payload": "ver=1.0, type=text, body=$body"
                  }
                }
              }
            }
        """.trimIndent()
    }

    @Test
    fun `the console offer's nat type is taken from a ps5`() {
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = "PROSPERO", natType = 2))
        assertEquals(2, parser.snapshot(0L)!!.natType)
    }

    @Test
    fun `the console offer's nat type is taken from a ps4`() {
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = "ORBIS", natType = 3))
        assertEquals(3, parser.snapshot(0L)!!.natType)
    }

    @Test
    fun `deeper escaping is tolerated`() {
        // 再多包一層字串（例如 Payload was:\n%s 那條，或上游換了包法）時，引號前的反斜線更多
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = "PROSPERO", natType = 1).replace("\\\"", "\\\\\\\""))
        assertEquals(1, parser.snapshot(0L)!!.natType)
    }

    @Test
    fun `our own offer is never taken`() {
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = "REMOTE_PLAY", natType = 0))
        assertNull(parser.snapshot(0L))
    }

    @Test
    fun `an offer without a platform is not trusted`() {
        // 判斷不了是誰發的就不採：錯的 natType 比沒有更糟
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = null, natType = 2))
        assertNull(parser.snapshot(0L))
    }

    @Test
    fun `non-offer messages do not carry a nat type`() {
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = "PROSPERO", natType = 2, action = "ACCEPT"))
        assertNull(parser.snapshot(0L))
    }

    @Test
    fun `the first console offer wins`() {
        val parser = ConsoleObservationParser()
        parser.accept(offerNotification(platform = "PROSPERO", natType = 2))
        parser.accept(offerNotification(platform = "PROSPERO", natType = 3))
        assertEquals(2, parser.snapshot(0L)!!.natType)
    }

    @Test
    fun `a json notification is never mistaken for candidate lines`() {
        val parser = ConsoleObservationParser()
        parser.accept(localHeader)
        // pretty print 的 JSON 裡碰巧有像欄位的字串，也不能被當成候選的一部分
        parser.accept(
            offerNotification(platform = "PROSPERO", natType = 2) +
                "\nAddress: 9.9.9.9\nMapped Address: \nPort: 1\nMapped Port: 7",
        )
        parser.feed(listOf("Address: 192.168.1.20", "Mapped Address: ", "Port: 9295", "Mapped Port: 0"))
        assertEquals(
            listOf(ConsoleCandidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", 9295, null, 0)),
            parser.snapshot(0L)!!.candidates,
        )
    }
}
