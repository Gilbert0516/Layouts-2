package com.dylan.remotepad.feature.doctor.portforward

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 埠轉發頁兩個判定的單測（07 §4.1、10 §2 P1-4）。
 *
 * 這兩個判斷不能靠真機驗：要湊出「租期過了、記錄還在、換了一台路由器」這些組合，
 * 得等 24 小時再換一次 Wi-Fi。判錯的代價是實打實的——要嘛每次進頁都對別人家的路由器
 * 偷加映射，要嘛使用者永遠找不到把洞關掉的按鈕。
 */
class PortForwardRulesTest {

    private val host = "CONSOLE-A"

    @Test
    fun `auto renew only when the record belongs to this console`() {
        assertTrue(
            PortForwardRules.shouldAutoRenew(
                recordHostId = host,
                currentHostId = host,
                upnpEnabled = true,
                gatewayAvailable = true,
                sameLan = true,
            ),
        )
        // 記錄是別台的：對這台自動續期等於把埠指到錯的機器上
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = "CONSOLE-B",
                currentHostId = host,
                upnpEnabled = true,
                gatewayAvailable = true,
                sameLan = true,
            ),
        )
        // 從沒映射過：進頁不該擅自在路由器上開洞
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = null,
                currentHostId = host,
                upnpEnabled = true,
                gatewayAvailable = true,
                sameLan = true,
            ),
        )
    }

    /** 兩邊都沒有主機 id 時 `null == null` 會成立，但那不是「同一台」。 */
    @Test
    fun `two unknown consoles are not the same console`() {
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = null,
                currentHostId = null,
                upnpEnabled = true,
                gatewayAvailable = true,
                sameLan = true,
            ),
        )
    }

    @Test
    fun `the remote switch and a missing gateway both stop the auto renew`() {
        // Remote Config 關掉 UPnP（04 §4.6、10 §2 P1-11）：連探索都不該做，更不該自動映射
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = host,
                currentHostId = host,
                upnpEnabled = false,
                gatewayAvailable = true,
                sameLan = true,
            ),
        )
        // 換了網路、這裡沒有會回話的 IGD：在別人家的路由器上加映射是不能做的事
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = host,
                currentHostId = host,
                upnpEnabled = true,
                gatewayAvailable = false,
                sameLan = true,
            ),
        )
    }

    /**
     * 別人家的路由器也會回應 UPnP 探索：只看「找到閘道」會在咖啡店的路由器上加一組映射。
     * 判斷不出來是不是同一個區網時也不續，寧可讓使用者回家再按一次。
     *
     * `sameLan` 在有主機時來自 `checkOnHostLan`：主機沒回區網探索就是 false（咖啡店同網段的情況），
     * 那條規則本身的單測在 core-net 的 `HostLanTest`。
     */
    @Test
    fun `auto renew needs the phone on the console network`() {
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = host,
                currentHostId = host,
                upnpEnabled = true,
                gatewayAvailable = true,
                sameLan = false,
            ),
        )
        assertFalse(
            PortForwardRules.shouldAutoRenew(
                recordHostId = host,
                currentHostId = host,
                upnpEnabled = true,
                gatewayAvailable = true,
                sameLan = null,
            ),
        )
    }

    /**
     * 「移除映射」只要本機記得映射過就顯示。
     *
     * 原本只看本次動作的 `entries`（10 §2 P1-4），於是重開 app 之後按鈕消失，
     * 路由器上那組洞就再也關不掉了。
     */
    @Test
    fun `remove stays reachable after the page is reopened`() {
        assertTrue(PortForwardRules.showRemove(hasRecord = true, hasEntries = false))
        assertTrue(PortForwardRules.showRemove(hasRecord = false, hasEntries = true))
        assertTrue(PortForwardRules.showRemove(hasRecord = true, hasEntries = true))
        // 從沒映射過、這次也沒動作：沒有東西可以移除
        assertFalse(PortForwardRules.showRemove(hasRecord = false, hasEntries = false))
    }
}
