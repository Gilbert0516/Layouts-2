package com.dylan.remotepad.core.live.platform

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DefaultStreamInputParserTest {

    private val parser = DefaultStreamInputParser {
        listOf(
            "rtmps://ingest.global-contribute.live-video.net/app",
            "rtmps://a.rtmps.youtube.com:443/live2",
            "rtmp://liveorigin.dlive.nicovideo.jp/live/input",
            "rtmp://global-rtmp.lip2.navercorp.com:8080/relay",
        )
    }

    private fun assertParsed(raw: String, url: String?, key: String?) {
        val p = parser.parse(raw)
        assertEquals(url, p.url, "url of <$raw>")
        assertEquals(key, p.streamKey, "key of <$raw>")
    }

    // ---- 只有位址 ----

    @Test
    fun serverOnly() {
        assertParsed("rtmp://live.twitch.tv/app", "rtmp://live.twitch.tv/app", null)
        assertParsed("  rtmp://live.twitch.tv/app/  \n", "rtmp://live.twitch.tv/app", null)
        assertParsed("rtmps://live-api-s.facebook.com:443/rtmp/", "rtmps://live-api-s.facebook.com:443/rtmp", null)
        assertParsed("RTMPS://a.rtmps.youtube.com:443/live2", "rtmps://a.rtmps.youtube.com:443/live2", null)
        assertParsed("rtmp://b.rtmp.youtube.com/live2?backup=1", "rtmp://b.rtmp.youtube.com/live2?backup=1", null)
        assertParsed("rtmp://rtmp03.twitcasting.tv/live?key=abc123&games=1", "rtmp://rtmp03.twitcasting.tv/live?key=abc123&games=1", null)
    }

    @Test
    fun multiLevelAppIsNotMistakenForKey() {
        assertParsed("rtmp://liveorigin.dlive.nicovideo.jp/live/input", "rtmp://liveorigin.dlive.nicovideo.jp/live/input", null)
        // 不在目錄裡的多層 app，最後一段短而且沒有數字，也不當金鑰
        assertParsed("rtmp://ingest.example.com/live/stream", "rtmp://ingest.example.com/live/stream", null)
    }

    // ---- 位址＋金鑰連成一條 ----

    @Test
    fun joinedUrlAndKey() {
        assertParsed(
            "rtmp://live.twitch.tv/app/live_123456789_AbCdEfGhIjKlMn",
            "rtmp://live.twitch.tv/app", "live_123456789_AbCdEfGhIjKlMn",
        )
        assertParsed(
            "rtmp://a.rtmp.youtube.com/live2/abcd-efgh-ijkl-mnop-qrst",
            "rtmp://a.rtmp.youtube.com/live2", "abcd-efgh-ijkl-mnop-qrst",
        )
        assertParsed(
            "rtmps://live-api-s.facebook.com:443/rtmp/FB-1234567890-0-AbcDef_123",
            "rtmps://live-api-s.facebook.com:443/rtmp", "FB-1234567890-0-AbcDef_123",
        )
        assertParsed(
            "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app/sk_us-west-2_AbCd1234EfGh",
            "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app", "sk_us-west-2_AbCd1234EfGh",
        )
    }

    @Test
    fun joinedKeyWithQueryString() {
        assertParsed(
            "rtmp://live-push.bilivideo.com/live-bvc/?streamname=live_1234_5678&key=abcdef0123&schedule=rtmp&pflag=1",
            "rtmp://live-push.bilivideo.com/live-bvc", "?streamname=live_1234_5678&key=abcdef0123&schedule=rtmp&pflag=1",
        )
        assertParsed(
            "rtmp://al.direct.huya.com/huyalive/1234567-1234567-abcdef?seq=1700000000&type=simple",
            "rtmp://al.direct.huya.com/huyalive", "1234567-1234567-abcdef?seq=1700000000&type=simple",
        )
    }

    @Test
    fun knownIngestSplitsExactlyEvenForShortKeys() {
        assertParsed(
            "rtmp://liveorigin.dlive.nicovideo.jp/live/input/abc",
            "rtmp://liveorigin.dlive.nicovideo.jp/live/input", "abc",
        )
        assertParsed(
            "rtmp://global-rtmp.lip2.navercorp.com:8080/relay/xyz",
            "rtmp://global-rtmp.lip2.navercorp.com:8080/relay", "xyz",
        )
    }

    // ---- 位址和金鑰分開貼 ----

    @Test
    fun urlAndKeyOnSeparateLines() {
        assertParsed(
            "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app/\nsk_us-west-2_AbCd1234EfGh",
            "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app", "sk_us-west-2_AbCd1234EfGh",
        )
        assertParsed(
            "Server URL: rtmp://live.restream.io/live\nStream key: re_1234567_abcdef0123456789",
            "rtmp://live.restream.io/live", "re_1234567_abcdef0123456789",
        )
        assertParsed(
            "Server:rtmp://live.restream.io/live  Key:\t\"xY9kQ2mN7pL4\"",
            "rtmp://live.restream.io/live", "xY9kQ2mN7pL4",
        )
    }

    @Test
    fun invisibleCharactersAndWideSpacesAreIgnored() {
        assertParsed(
            "﻿rtmp://live.twitch.tv/app​　live_123456789_AbCdEf",
            "rtmp://live.twitch.tv/app", "live_123456789_AbCdEf",
        )
    }

    // ---- 只有金鑰 ----

    @Test
    fun keyOnly() {
        assertParsed("live_123456789_AbCdEfGhIjKlMnOpQrStUvWxYz", null, "live_123456789_AbCdEfGhIjKlMnOpQrStUvWxYz")
        assertParsed("  abcd-efgh-ijkl-mnop-qrst\n", null, "abcd-efgh-ijkl-mnop-qrst")
        assertParsed("FB-1234567890-0-AbcDef", null, "FB-1234567890-0-AbcDef")
        assertParsed("?streamname=live_1_2&key=abc", null, "?streamname=live_1_2&key=abc")
        assertParsed("9f8e7d6c5b4a39281706", null, "9f8e7d6c5b4a39281706")
        assertParsed("1234567890:AbCdEfGhIjKl", null, "1234567890:AbCdEfGhIjKl")
    }

    // ---- 判斷不出來 ----

    @Test
    fun unrecognizedInputGivesNothing() {
        for (raw in listOf(
            "",
            "   \n\t",
            "hello world",
            "password",
            "https://www.twitch.tv/dashboard",
            "www.example.com",
            "srt://ingest.example.com:9000?streamid=abc",
            "rtmp://",
            "rtmp:///app",
            "rtmp://host name/app",
            "rtmp://host:99999/app",
            "今天晚上八點開台",
        )) {
            assertParsed(raw, null, null)
        }
    }

    @Test
    fun tooLongInputIsIgnored() {
        assertParsed("live_1_a" + "b".repeat(5000), null, null)
    }

    @Test
    fun ambiguousGenericKeysPickTheOneAfterKeyLabel() {
        assertParsed("id abc123def456 key zz9988yy7766", null, "zz9988yy7766")
        assertParsed("abc123def456 zz9988yy7766", null, null)
    }

    // ---- 掃碼連結（docs/33 §4.4） ----

    @Test
    fun relaypadLinkGivesServerAndKeyWithoutGuessing() {
        assertParsed(
            "relaypad://live-key?s=rtmp%3A%2F%2Flive-push.bilivideo.com%2Flive-bvc%2F&k=%3Fstreamname%3Dlive_1_2%26key%3Dabc",
            "rtmp://live-push.bilivideo.com/live-bvc", "?streamname=live_1_2&key=abc",
        )
        // 伺服器那一段就算最後一段長得像金鑰也不拆：s 就是伺服器
        assertParsed(
            "relaypad://live-key?k=sk_us-west-2_AbCd&s=rtmps%3A%2F%2Fhost.example.com%2Fapp%2Finstance123456",
            "rtmps://host.example.com/app/instance123456", "sk_us-west-2_AbCd",
        )
        // 大小寫、尾端斜線、`+` 照字面保留
        assertParsed("RELAYPAD://Live-Key/?k=a%2Bb+c", null, "a+b+c")
    }

    @Test
    fun relaypadLinkWithKeyOnly() {
        assertParsed("relaypad://live-key?k=live_123456789_AbCdEf", null, "live_123456789_AbCdEf")
        assertParsed("relaypad://live-key?s=&k=short", null, "short")
        assertParsed("  relaypad://live-key?k=%E9%87%91%E9%91%B0  ", null, "金鑰")
    }

    @Test
    fun relaypadLinkWithServerOnlyIsSplitLikeAPastedUrl() {
        // 電腦端頁面：整串貼在伺服器欄、金鑰欄空白時只給 s
        assertParsed(
            "relaypad://live-key?s=rtmp%3A%2F%2Flive.twitch.tv%2Fapp%2Flive_123456789_AbCdEf",
            "rtmp://live.twitch.tv/app", "live_123456789_AbCdEf",
        )
        assertParsed("relaypad://live-key?s=rtmp%3A%2F%2Fhost.example.com%2Fapp", "rtmp://host.example.com/app", null)
    }

    @Test
    fun brokenRelaypadLinksGiveNothing() {
        for (raw in listOf(
            "relaypad://live-key",
            "relaypad://live-key?s=https%3A%2F%2Fexample.com%2Flive",
            "relaypad://live-key?s=rtmp%3A%2F%2Fhost%2Fa%20b",
            "relaypad://live-key?k=",
            "relaypad://live-key?k=%20%20",
            "relaypad://live-key?k=abc%2",
            "relaypad://live-key?k=abc%zz",
            "relaypad://live-key?k=%FF%FE",
            "relaypad://live-key?k=a%0Ab",
            "relaypad://live-key?s=https%3A%2F%2Fexample.com%2Flive&k=abc",
            "relaypad://live-key?s=rtmp%3A%2F%2Fhost-only&k=abc",
            "relaypad://live-key?s=rtmp%3A%2F%2Fhost%2Fa%20b&k=abc",
            "relaypad://other?k=abc",
            "relaypad://live-key?k=abc extra",
            "relaypad://live-key?k=" + "a".repeat(600),
        )) {
            assertParsed(raw, null, null)
        }
    }

    @Test
    fun larixLinkIsSplitLikeAPastedUrl() {
        assertParsed(
            "larix://set/v1?conn[][url]=rtmp%3A%2F%2Flive.twitch.tv%2Fapp%2Flive_123456789_AbCdEf&conn[][name]=Twitch",
            "rtmp://live.twitch.tv/app", "live_123456789_AbCdEf",
        )
        // 參數名被編碼、多個 conn 時只取第一個
        assertParsed(
            "larix://set/v1?conn%5B%5D%5Burl%5D=rtmps%3A%2F%2Fa.rtmps.youtube.com%3A443%2Flive2%2Fabcd-efgh-ijkl-mnop-qrst" +
                "&conn%5B%5D%5Burl%5D=rtmp%3A%2F%2Fother.example.com%2Flive%2Fsecond123456",
            "rtmps://a.rtmps.youtube.com:443/live2", "abcd-efgh-ijkl-mnop-qrst",
        )
        // 只有伺服器位址的 conn：給位址、沒有金鑰
        assertParsed("larix://set/v1?conn[][url]=rtmp%3A%2F%2Flive.restream.io%2Flive", "rtmp://live.restream.io/live", null)
    }

    @Test
    fun brokenLarixLinksGiveNothing() {
        for (raw in listOf(
            "larix://set/v1",
            "larix://set/v1?conn[][name]=Twitch",
            "larix://set/v1?conn[][url]=srt%3A%2F%2Fingest.example.com%3A9000",
            "larix://set/v1?conn[][url]=rtmp%3A%2F%2Fhost%2Fapp%2",
            "larix://set/v2?conn[][url]=rtmp%3A%2F%2Flive.twitch.tv%2Fapp",
            "larix://set/v1?conn[][url]=" + "%41".repeat(2000),
        )) {
            assertParsed(raw, null, null)
        }
    }

    @Test
    fun clipboardDetectionAcceptsScanLinks() {
        assertTrue(parser.looksLikeStreamInput("relaypad://live-key?k=abc"))
        assertTrue(parser.looksLikeStreamInput("larix://set/v1?conn[][url]=rtmp%3A%2F%2Flive.twitch.tv%2Fapp"))
        assertFalse(parser.looksLikeStreamInput("relaypad://live-key"))
        assertFalse(parser.looksLikeStreamInput("larix://set/v1?conn[][name]=x"))
        assertFalse(parser.looksLikeStreamInput("relaypad://live-key?k=" + "a".repeat(3000)))
    }

    // ---- 剪貼簿偵測 ----

    @Test
    fun clipboardDetectionAcceptsStreamInputs() {
        assertTrue(parser.looksLikeStreamInput("rtmp://live.twitch.tv/app"))
        assertTrue(parser.looksLikeStreamInput("Server: rtmps://live-api-s.facebook.com:443/rtmp/"))
        assertTrue(parser.looksLikeStreamInput("live_123456789_AbCdEfGhIjKl"))
        assertTrue(parser.looksLikeStreamInput("abcd-efgh-ijkl-mnop-qrst"))
        assertTrue(parser.looksLikeStreamInput("FB-1234567890-0-AbcDef"))
        assertTrue(parser.looksLikeStreamInput("sk_us-west-2_AbCd1234EfGh"))
        assertTrue(parser.looksLikeStreamInput("?streamname=live_1_2&key=abc"))
        assertTrue(parser.looksLikeStreamInput("a8Kd93jfLq02mZx7Pw41"))
    }

    @Test
    fun clipboardDetectionIsConservative() {
        for (raw in listOf(
            "",
            "hello world",
            "Meet me at 8pm tomorrow, room 12345",
            "https://www.twitch.tv/videos/123456789",
            "http://example.com/live/abc123",
            "https://youtu.be/dQw4w9WgXcQ",
            "+1 (555) 123-4567",
            "0912345678",
            "Password123",
            "dQw4w9WgXcQ",
            "watch?v=dQw4w9WgXcQ",
            "my-project-name",
            "rtmp://",
            "rtmp://host",
            "srt://ingest.example.com:9000",
            "a8Kd93jfLq02mZx7Pw41 extra",
            "x".repeat(3000),
        )) {
            assertFalse(parser.looksLikeStreamInput(raw), "<$raw>")
        }
    }
}
