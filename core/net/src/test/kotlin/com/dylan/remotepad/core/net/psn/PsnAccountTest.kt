package com.dylan.remotepad.core.net.psn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PsnAccountTest {

    @Test
    fun `user id becomes little endian base64`() {
        // 0x0102030405060708 → bytes 08 07 06 05 04 03 02 01
        val encoded = PsnAccount.accountIdFromUserId(0x0102030405060708L)
        assertEquals("CAcGBQQDAgE=", encoded)
        assertEquals(12, encoded.length)
    }

    @Test
    fun `zero user id is eight zero bytes`() {
        assertEquals("AAAAAAAAAAA=", PsnAccount.accountIdFromUserId(0L))
    }

    @Test
    fun `code is extracted from redirect url`() {
        val url = "${PsnConstants.REDIRECT_URL}?code=abc123&cid=xyz"
        assertEquals("abc123", PsnAccount.extractCode(url))
    }

    @Test
    fun `code is extracted from pasted text with surrounding noise`() {
        val text = "  here: ${PsnConstants.REDIRECT_URL}?cid=1&code=Q%2Fw%3D%3D \n"
        assertEquals("Q/w==", PsnAccount.extractCode(text))
    }

    @Test
    fun `missing code returns null`() {
        assertNull(PsnAccount.extractCode("${PsnConstants.REDIRECT_URL}?cid=1"))
        assertNull(PsnAccount.extractCode("not a url"))
        assertNull(PsnAccount.extractCode(""))
    }

    @Test
    fun `redirect url detection`() {
        assertTrue(PsnAccount.isRedirectUrl("${PsnConstants.REDIRECT_URL}?code=1"))
        assertFalse(PsnAccount.isRedirectUrl("https://auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize"))
    }

    @Test
    fun `login url carries client id redirect scope and duid`() {
        val duid = PsnDeviceUid.generate()
        val url = PsnConstants.loginUrl(duid)
        assertTrue(url.contains("client_id=${PsnConstants.CLIENT_ID}"))
        assertTrue(url.contains("redirect_uri=${PsnConstants.REDIRECT_URL}"))
        assertTrue(url.contains("scope=psn:clientapp%20"))
        assertTrue(url.contains("prompt=always"))
        // duid 緊接在 scope 之後，與 chiaki-ng 的取 token 腳本一致
        assertTrue(url.contains("&duid=$duid&request_locale="))
    }
}
