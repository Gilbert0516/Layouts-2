package com.dylan.remotepad.core.net.local

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkFingerprintTest {

    private fun bytes(vararg octets: Int) = ByteArray(octets.size) { octets[it].toByte() }

    @Test
    fun `the network part ignores the host bits`() {
        // DHCP 換了位址，同一個網路要得到同一個 key
        assertEquals("192.168.31.0/24", NetworkFingerprint.ipv4Network(bytes(192, 168, 31, 57), 24))
        assertEquals("192.168.31.0/24", NetworkFingerprint.ipv4Network(bytes(192, 168, 31, 200), 24))
        assertEquals("10.20.0.0/14", NetworkFingerprint.ipv4Network(bytes(10, 22, 3, 4), 14))
        assertEquals("0.0.0.0/0", NetworkFingerprint.ipv4Network(bytes(8, 8, 8, 8), 0))
        assertEquals("8.8.8.8/32", NetworkFingerprint.ipv4Network(bytes(8, 8, 8, 8), 32))
    }

    @Test
    fun `invalid input gives no network`() {
        assertNull(NetworkFingerprint.ipv4Network(bytes(1, 2, 3), 24))
        assertNull(NetworkFingerprint.ipv4Network(bytes(1, 2, 3, 4), 33))
    }

    @Test
    fun `the same network gives the same hashed key and different ones differ`() {
        val home = NetworkFingerprint.build("wifi", "192.168.31.1", "192.168.31.0/24")
        assertEquals(home, NetworkFingerprint.build("wifi", "192.168.31.1", "192.168.31.0/24"))
        assertNotEquals(home, NetworkFingerprint.build("wifi", "192.168.1.1", "192.168.1.0/24"))
        assertNotEquals(home, NetworkFingerprint.build("ethernet", "192.168.31.1", "192.168.31.0/24"))
    }

    @Test
    fun `the key never contains the raw address`() {
        val key = NetworkFingerprint.build("wifi", "192.168.31.1", "192.168.31.0/24")!!
        assertEquals(16, key.length)
        assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `nothing to identify the network by gives no key`() {
        assertNull(NetworkFingerprint.build("wifi", null, null))
        assertNull(NetworkFingerprint.build("", "192.168.31.1", null))
    }
}
