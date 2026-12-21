package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 建立會話看門狗靠這一行提早放棄（[HolepunchSession] 檔頭「看門狗」）。
 * 認錯的代價很不對稱：漏認只是退回等滿 65 秒；誤認會把一個好好的會話放掉、漏一條原生執行緒，
 * 所以成功連上那一句一定不能算。
 */
class PushWebSocketFailureLineTest {

    @Test
    fun `curl error variant is recognised`() {
        // holepunch.c:2118
        assertTrue(
            HolepunchSession.isPushWebSocketFailureLine(
                "websocket_thread_func: Connecting to push notification WebSocket " +
                    "wss://ab-1.np.communication.playstation.net/np/pushNotification failed with CURL error Timeout was reached",
            ),
        )
    }

    @Test
    fun `http code variant is recognised`() {
        // holepunch.c:2116
        assertTrue(
            HolepunchSession.isPushWebSocketFailureLine(
                "websocket_thread_func: Connecting to push notification WebSocket " +
                    "wss://ab-1.np.communication.playstation.net/np/pushNotification failed with HTTP code 403",
            ),
        )
    }

    @Test
    fun `successful connect and unrelated failures are not`() {
        listOf(
            // holepunch.c:2123（VERBOSE，正常情況根本收不到，但收到也不能算）
            "websocket_thread_func: Connected to push notification WebSocket wss://ab-1.np.communication.playstation.net/np/pushNotification",
            // 同一個函式的其他失敗不代表連線失敗
            "websocket_thread_func: CURL setopt CURLOPT_TIMEOUT failed with CURL error Unknown option",
            "get_websocket_fqdn: Fetching websocket FQDN from https://mobile-pushcl.np.communication.playstation.net/np/serveraddr failed with HTTP code 500",
            "",
        ).forEach { line ->
            assertFalse(HolepunchSession.isPushWebSocketFailureLine(line), "不該算：$line")
        }
    }
}
