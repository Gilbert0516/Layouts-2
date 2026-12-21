package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 等待頁日誌的解讀規則。輸入盡量用 2026-09-17 實機（中國大陸網路、PS5 免 PIN 註冊）抓到的原文，
 * 其餘取自 chiaki-ng 原始碼裡的格式字串。
 */
class NativeLogInterpreterTest {

    private fun kind(line: String): ConnectLogKind? = NativeLogInterpreter.interpret(line)?.kind

    // ---- 實機那一輪的原文 ----

    @Test
    fun `lines that carry no user-facing progress are ignored`() {
        // 這幾句要嘛是 Kotlin 端已經有權威來源（UPnP、會話建立），要嘛對使用者沒有意義
        listOf(
            ">> Holepunch session created",
            "UPnP discovery timed out after 7000 ms, skipping",
            "Failed to discover internet gateway via UPnP: err=4",
            "Getting IPV6 stun servers from https://raw.githubusercontent.com/pradt2/always-online-stun/master/valid_hosts.txt failed with CURL error Timeout was reached",
            "Getting stun servers returned error Network error",
            "Calculating packet allocation based on 4 responses with the same address",
            "holepunch_session_create_offer: IPV6 NOT supported by your PlayStation console. Skipping IPV6 connection",
            "Regist successfully received response",
            "Session has quit",
            "chiaki_holepunch_session_fini: Holepunch session deleted.",
            "Using bundled STUN server list (10 servers)",
            "",
        ).forEach { assertNull(kind(it), it) }
    }

    @Test
    fun `customData1 means the console joined and we now wait for its offer`() {
        assertEquals(
            ConnectLogKind.WAITING_CONSOLE,
            kind("decode_customdata1: customData1 contains 1 extra byte(s); ignoring extras"),
        )
    }

    @Test
    fun `responding to the console becomes console answered with its lan address`() {
        assertEquals(NativeLogEvent(ConnectLogKind.CONSOLE_ANSWERED), NativeLogInterpreter.interpret("Responding to request"))
        assertEquals(
            NativeLogEvent(ConnectLogKind.CONSOLE_ANSWERED, "192.168.31.133"),
            NativeLogInterpreter.interpret("Sent response to 192.168.31.133:9303"),
        )
    }

    @Test
    fun `a public console address is masked`() {
        assertEquals(
            NativeLogEvent(ConnectLogKind.CONSOLE_ANSWERED, "113.87.*.*"),
            NativeLogInterpreter.interpret("check_candidates: Received new candidate at 113.87.12.34:9303"),
        )
    }

    @Test
    fun `registration lines map to registering and registered with the console name`() {
        assertEquals(ConnectLogKind.REGISTERING, kind("REGIST - Starting RUDP session"))
        assertEquals(
            NativeLogEvent(ConnectLogKind.REGISTERED, "PS5-101"),
            NativeLogInterpreter.interpret("PS5-101 successfully registered for Remote Play"),
        )
        assertEquals(ConnectLogKind.REGISTERED, kind("Console auto registered successfully"))
        assertEquals(ConnectLogKind.FAILED, kind("PSN regist failed, exiting..."))
    }

    // ---- 原始 log 篩選 ----

    @Test
    fun `verbose lines never reach the raw list`() {
        // VERBOSE 帶著 PSN JSON 與註冊封包的 hexdump
        assertTrue(NativeLogInterpreter.rawLines(LogLevel.VERBOSE, "chiaki_holepunch_session_create: Client joined.").isEmpty())
        assertTrue(NativeLogInterpreter.rawLines(LogLevel.DEBUG, "anything").isEmpty())
    }

    @Test
    fun `hexdump header and rows are dropped even at error level`() {
        val header = "offset 0  1  2  3  4  5  6  7  8  9  a  b  c  d  e  f  0123456789abcdef"
        val row = "     0 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f 10 ................"
        assertTrue(NativeLogInterpreter.rawLines(LogLevel.ERROR, header).isEmpty())
        assertTrue(NativeLogInterpreter.rawLines(LogLevel.ERROR, row).isEmpty())
    }

    @Test
    fun `multi-line messages are split and blank lines dropped`() {
        val lines = NativeLogInterpreter.rawLines(
            LogLevel.WARNING,
            "Got different allocation increment calculations from different ports.\nIncrement0: 1, Increment1: 2\n",
        )
        assertEquals(
            listOf(
                "Got different allocation increment calculations from different ports.",
                "Increment0: 1, Increment1: 2",
            ),
            lines,
        )
    }

    @Test
    fun `raw lines keep lan addresses and mask public ones`() {
        assertEquals(
            listOf("Sent response to 192.168.31.133:9303"),
            NativeLogInterpreter.rawLines(LogLevel.INFO, "Sent response to 192.168.31.133:9303"),
        )
        assertEquals(
            listOf("Sent response to 113.87.*.*:9303"),
            NativeLogInterpreter.rawLines(LogLevel.INFO, "Sent response to 113.87.200.1:9303"),
        )
    }

    // ---- 帳號資料不得外流（holepunch.c 在 ERROR 等級印會話資料）----

    @Test
    fun `pretty printed session json is dropped line by line`() {
        // holepunch.c:4979／4987：CHIAKI_LOGE(json_object_to_json_string_ext(..., PRETTY))，一則訊息多行
        val pretty = """
            {
              "action":"session",
              "reqId":3,
              "connRequest":{
                "sid":1,
                "peerSid":2,
                "skey":"c2Vzc2lvbmtleQ==",
                "natType":2,
                "candidate":[
                  {
                    "type":"STATIC",
                    "addr":"203.0.113.7",
                    "port":9296
                  }
                ],
                "defaultRouteMacAddr":"aa:bb:cc:dd:ee:ff",
                "localHashedId":"bG9jYWxoYXNoZWQ="
              },
              "accountId":"1234567890123456789"
            }
        """.trimIndent()
        assertEquals(emptyList(), NativeLogInterpreter.rawLines(LogLevel.ERROR, pretty))
    }

    @Test
    fun `decode failures that echo identifiers are dropped`() {
        listOf(
            "session_message_parse: Failed to decode skey: 'c2Vzc2lvbmtleQ=='",
            "session_message_parse: Failed to decode localHashedId: 'bG9jYWxoYXNoZWQ='",
            "chiaki_holepunch_session_start: Failed to decode \"customData1\": 'abc' with error Invalid data",
            "something with accountId=1234567890",
            "mac defaultRouteMacAddr aa:bb:cc:dd:ee:ff",
        ).forEach { line ->
            assertTrue(NativeLogInterpreter.rawLines(LogLevel.ERROR, line).isEmpty(), "應該丟掉：$line")
        }
    }

    @Test
    fun `json embedded after a sentence is dropped`() {
        // holepunch.c:4978：Couldn't parse the following fixed json: %s，原文接在句子後面
        assertTrue(
            NativeLogInterpreter.rawLines(
                LogLevel.ERROR,
                "Couldn't parse the following fixed json: {\"action\":\"session\",\"peerSid\":2}",
            ).isEmpty(),
        )
        assertTrue(
            NativeLogInterpreter.rawLines(LogLevel.ERROR, "payload: {\\\"sid\\\":1}").isEmpty(),
        )
    }

    @Test
    fun `decode warnings without the value are kept`() {
        // 2026-09-17 實機抓到的原文，不帶任何值，留著對排查有用
        val line = "decode_customdata1: customData1 contains 1 extra byte(s); ignoring extras"
        assertEquals(listOf(line), NativeLogInterpreter.rawLines(LogLevel.WARNING, line))
    }

    @Test
    fun `ordinary error lines still come through`() {
        val line = "websocket_thread_func: Connecting to push notification WebSocket " +
            "wss://ab.np.communication.playstation.net/np/pushNotification failed with CURL error Timeout was reached"
        assertEquals(listOf(line), NativeLogInterpreter.rawLines(LogLevel.ERROR, line))
        assertEquals(
            listOf("chiaki_holepunch_list_devices: JSON does not contain \"clients\" field"),
            NativeLogInterpreter.rawLines(LogLevel.ERROR, "chiaki_holepunch_list_devices: JSON does not contain \"clients\" field"),
        )
    }

    // ---- 遮罩 ----

    @Test
    fun `private and special ranges are kept, public ones masked`() {
        listOf("10.0.0.2", "172.16.5.4", "172.31.0.1", "192.168.1.1", "127.0.0.1", "169.254.3.3", "100.64.1.1", "0.0.0.0")
            .forEach { assertEquals(it, IpMasking.maskAddress(it)) }
        assertEquals("172.32.*.*", IpMasking.maskAddress("172.32.0.1"))
        assertEquals("8.8.*.*", IpMasking.maskAddress("8.8.8.8"))
        assertEquals("stun.cloudflare.com", IpMasking.maskAddress("stun.cloudflare.com"))
    }

    @Test
    fun `things that only look like addresses are left alone`() {
        assertEquals("version 1.2.3.4.5", IpMasking.mask("version 1.2.3.4.5"))
        assertEquals("999.1.1.1", IpMasking.mask("999.1.1.1"))
    }

    // ---- 階段 → 事件 ----

    @Test
    fun `each stage entered emits its event`() {
        assertEquals(emptyList<ConnectLogKind>(), HolepunchLogSteps.between(HolepunchStage.IDLE, HolepunchStage.CREATING_SESSION))
        assertEquals(
            listOf(ConnectLogKind.SESSION_CREATED),
            HolepunchLogSteps.between(HolepunchStage.CREATING_SESSION, HolepunchStage.CREATING_OFFER),
        )
    }

    @Test
    fun `stages skipped by a conflated flow are back-filled in order`() {
        assertEquals(
            listOf(
                ConnectLogKind.SESSION_CREATED,
                ConnectLogKind.CONSOLE_NOTIFIED,
                ConnectLogKind.WAITING_CONSOLE,
                ConnectLogKind.CONNECTED,
            ),
            HolepunchLogSteps.between(HolepunchStage.IDLE, HolepunchStage.CONTROL_READY),
        )
    }

    @Test
    fun `going backwards or staying put emits nothing`() {
        assertEquals(emptyList<ConnectLogKind>(), HolepunchLogSteps.between(HolepunchStage.PUNCHING_CONTROL, HolepunchStage.PUNCHING_CONTROL))
        assertEquals(emptyList<ConnectLogKind>(), HolepunchLogSteps.between(HolepunchStage.PUNCHING_CONTROL, HolepunchStage.CREATING_OFFER))
    }
}
