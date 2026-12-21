package com.dylan.remotepad.core.net.upnp

import com.dylan.remotepad.core.session.UpnpGateway
import com.dylan.remotepad.core.session.UpnpProtocol

/**
 * 這條埠在遠端連線裡扮演的角色（01 §4.4）。
 *
 * 與 [PortMapping.label] 的分工見 [PortMapping]：這個列舉是給 UI 查在地化字串用的，
 * 不會直接顯示。做成列舉而不是直接把 `label` 拿去翻，是因為 `label` 同時要寫進 UPnP 映射
 * 的 description，那個欄位必須維持英文（見下）——一個欄位服務不了兩個相反的需求。
 */
enum class UpnpPortRole {
    /** 喚醒主機用（PS5 UDP 9302、PS4 UDP 987）。 */
    WAKE,

    /** 控制通道（TCP 9295，PS5 另有 UDP 9295）。 */
    CONTROL,

    /** 影音資料通道（UDP 9296／9297）。 */
    DATA,
}

/**
 * 一條要映射的埠（01 §4.4）。
 *
 * @param port 對外與對內用同一個號碼：主機的埠是固定的，不重新編號能讓手動轉發的說明與
 *   UPnP 的結果一致，使用者比對路由器後台時不會混亂
 * @param role 這條埠是做什麼的。**給 UI 用**：埠轉發頁要顯示在地化的說明，就用它去查字串，
 *   不要把 [label] 直接印在畫面上（04 §5.6 使用者可見文字要全語言在地化）
 * @param label 寫進 UPnP 映射的 description，**給路由器後台看的**。刻意維持英文並且不翻：
 *   使用者是在路由器的管理網頁上看到它，那個介面的語言由韌體決定、通常也只有英文，
 *   而且他可能要拿這行字跟我們的說明或客服信對照。這一條不是「漏翻」，是不該翻
 */
data class PortMapping(
    val protocol: UpnpProtocol,
    val port: Int,
    val role: UpnpPortRole,
    val label: String,
)

/**
 * 各世代主機需要的埠（01 §4.4）。
 *
 * 抽成純資料是為了兩件事共用同一份：UPnP 一鍵映射，以及手動埠轉發的說明頁。
 * 兩邊各寫一份的話，改了其中一邊就會出現「照著說明設了卻連不上」。
 */
object UpnpPorts {

    /** PS5：UDP 9302（喚醒）、TCP／UDP 9295（控制）、UDP 9296／9297（資料）。 */
    val PS5: List<PortMapping> = listOf(
        PortMapping(UpnpProtocol.UDP, 9302, UpnpPortRole.WAKE, "Wake"),
        PortMapping(UpnpProtocol.TCP, 9295, UpnpPortRole.CONTROL, "Control"),
        PortMapping(UpnpProtocol.UDP, 9295, UpnpPortRole.CONTROL, "Control"),
        PortMapping(UpnpProtocol.UDP, 9296, UpnpPortRole.DATA, "Data"),
        PortMapping(UpnpProtocol.UDP, 9297, UpnpPortRole.DATA, "Data"),
    )

    /** PS4：UDP 987（喚醒）、TCP 9295、UDP 9296／9297。PS4 沒有 9302 與 UDP 9295。 */
    val PS4: List<PortMapping> = listOf(
        PortMapping(UpnpProtocol.UDP, 987, UpnpPortRole.WAKE, "Wake"),
        PortMapping(UpnpProtocol.TCP, 9295, UpnpPortRole.CONTROL, "Control"),
        PortMapping(UpnpProtocol.UDP, 9296, UpnpPortRole.DATA, "Data"),
        PortMapping(UpnpProtocol.UDP, 9297, UpnpPortRole.DATA, "Data"),
    )

    fun forConsole(isPs5: Boolean): List<PortMapping> = if (isPs5) PS5 else PS4

    /**
     * 平常在路由器管理頁常見的網址。
     *
     * 只列位址不列帳密：我們不該假裝知道使用者的路由器帳號，而且那些帳密印在機器背面。
     */
    val CommonRouterUrls: List<String> = listOf(
        "http://192.168.1.1",
        "http://192.168.0.1",
        "http://192.168.1.254",
        "http://10.0.0.1",
    )

    /**
     * 「複製設定摘要」的內容：手動埠轉發頁與客服信件都用這一段。
     *
     * 純文字、固定順序、每行一條，因為使用者要貼進路由器後台或寄給別人。
     *
     * 刻意**不寫主機型號**（10 §3 P2-5）：04 §5.6 不允許使用者可見的文字出現 PS4／PS5，
     * 而這段會進剪貼簿，是最容易被原樣貼到論壇或客服信裡的一段。型號也不是收信的人需要的
     * 資訊——真正要照著做的只有「把這幾個協定與埠號轉到這個位址」，型號只決定我們列哪幾條。
     *
     * 每一列也拿掉了 `(Wake)`／`(Control)` 這種括號註記：那是英文、不會在地化，
     * 而且對「照著填一張表」這件事沒有幫助。角色要給人看的話走 [PortMapping.role] 的在地化字串。
     */
    fun summary(isPs5: Boolean, internalAddress: String): String = buildString {
        appendLine("Internal address: ${internalAddress.ifBlank { "unknown" }}")
        appendLine("Forward these ports to that address:")
        forConsole(isPs5).forEach { mapping ->
            appendLine("  ${mapping.protocol.nativeValue} ${mapping.port}")
        }
    }
}
