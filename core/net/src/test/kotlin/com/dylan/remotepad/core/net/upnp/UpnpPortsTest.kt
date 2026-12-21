package com.dylan.remotepad.core.net.upnp

import com.dylan.remotepad.core.session.UpnpProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 要映射的埠與複製摘要（01 §4.4）。
 *
 * 這份清單有兩個消費端：UPnP 一鍵映射，以及手動埠轉發的說明頁。兩邊各寫一份的話，
 * 改了其中一邊就會出現「照著說明設了卻連不上」——那種問題客服最難查，因為使用者是照著
 * 我們自己寫的說明做的。
 */
class UpnpPortsTest {

    @Test
    fun `ps5 ports match the documented set`() {
        val expected = setOf(
            UpnpProtocol.UDP to 9302,
            UpnpProtocol.TCP to 9295,
            UpnpProtocol.UDP to 9295,
            UpnpProtocol.UDP to 9296,
            UpnpProtocol.UDP to 9297,
        )
        assertEquals(expected, UpnpPorts.PS5.map { it.protocol to it.port }.toSet())
        // 只比 toSet() 的話，同一條重複兩次或多出一條與既有重複的都驗不出來，而多映射一條
        // 就是在路由器上多開一個洞——數量要單獨釘（10 §3 P2-5）
        assertEquals(expected.size, UpnpPorts.PS5.size)
    }

    @Test
    fun `ps4 ports match the documented set`() {
        // PS4 沒有 9302，也沒有 UDP 9295：這兩條是 PS5 獨有的
        val expected = setOf(
            UpnpProtocol.UDP to 987,
            UpnpProtocol.TCP to 9295,
            UpnpProtocol.UDP to 9296,
            UpnpProtocol.UDP to 9297,
        )
        assertEquals(expected, UpnpPorts.PS4.map { it.protocol to it.port }.toSet())
        assertEquals(expected.size, UpnpPorts.PS4.size)
        assertTrue(UpnpPorts.PS4.none { it.port == 9302 })
        assertTrue(UpnpPorts.PS4.none { it.protocol == UpnpProtocol.UDP && it.port == 9295 })
    }

    @Test
    fun `every mapping declares the role the ui localises`() {
        // role 是 UI 拿去查在地化字串的鍵；配錯的話畫面會把資料埠講成喚醒埠
        assertEquals(
            listOf(
                UpnpPortRole.WAKE,
                UpnpPortRole.CONTROL,
                UpnpPortRole.CONTROL,
                UpnpPortRole.DATA,
                UpnpPortRole.DATA,
            ),
            UpnpPorts.PS5.map { it.role },
        )
        assertEquals(
            listOf(
                UpnpPortRole.WAKE,
                UpnpPortRole.CONTROL,
                UpnpPortRole.DATA,
                UpnpPortRole.DATA,
            ),
            UpnpPorts.PS4.map { it.role },
        )
    }

    @Test
    fun `console selection`() {
        assertEquals(UpnpPorts.PS5, UpnpPorts.forConsole(isPs5 = true))
        assertEquals(UpnpPorts.PS4, UpnpPorts.forConsole(isPs5 = false))
    }

    @Test
    fun `every mapping has a router readable label`() {
        // label 進的是 UPnP 映射的 description，使用者在路由器後台會看到它；
        // 空字串會讓後台列出一排沒有名字的規則，之後誰也不敢刪
        (UpnpPorts.PS5 + UpnpPorts.PS4).forEach { mapping ->
            assertTrue(mapping.label.isNotBlank(), "${mapping.protocol} ${mapping.port} 沒有說明")
        }
    }

    @Test
    fun `summary lists the address and every port`() {
        val summary = UpnpPorts.summary(isPs5 = true, internalAddress = "192.168.1.20")
        assertTrue(summary.contains("192.168.1.20"))
        UpnpPorts.PS5.forEach { mapping ->
            assertTrue(
                summary.contains("${mapping.protocol.nativeValue} ${mapping.port}"),
                "摘要少了 ${mapping.protocol} ${mapping.port}",
            )
        }
    }

    @Test
    fun `summary never claims an address it does not have`() {
        val summary = UpnpPorts.summary(isPs5 = false, internalAddress = "")
        assertTrue(summary.contains("unknown"))
    }

    @Test
    fun `summary never names the console model`() {
        // 這段會進剪貼簿，是最容易被原樣貼到論壇或客服信的一段；04 §5.6 不允許
        // 使用者可見的文字出現主機型號（10 §3 P2-5）
        listOf(
            UpnpPorts.summary(isPs5 = true, internalAddress = "192.168.1.20"),
            UpnpPorts.summary(isPs5 = false, internalAddress = ""),
        ).forEach { summary ->
            assertFalse(summary.contains("PS5"), "摘要不該出現主機型號：\n$summary")
            assertFalse(summary.contains("PS4"), "摘要不該出現主機型號：\n$summary")
            assertFalse(summary.contains("PlayStation"), "摘要不該出現主機型號：\n$summary")
        }
    }

    @Test
    fun `summary keeps the port lines to protocol and number only`() {
        // 括號裡的 (Wake)／(Control) 是英文、不會在地化，而且對「照著填一張表」沒有幫助
        val lines = UpnpPorts.summary(isPs5 = true, internalAddress = "192.168.1.20")
            .lines()
            .filter { it.startsWith("  ") }

        assertEquals(UpnpPorts.PS5.size, lines.size)
        lines.forEach { line ->
            assertFalse(line.contains("("), "埠那幾列不該有括號註記：$line")
        }
    }
}
