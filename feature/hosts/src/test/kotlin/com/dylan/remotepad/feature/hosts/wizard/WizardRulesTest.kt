package com.dylan.remotepad.feature.hosts.wizard

import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.session.ConsoleTarget
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.PsnConsoleDevice
import com.dylan.remotepad.feature.hosts.account.AccountPath
import com.dylan.remotepad.feature.hosts.psn.HostCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WizardRulesTest {

    @Test
    fun `target follows generation and firmware band`() {
        assertEquals(ConsoleTarget.PS5_UNKNOWN, WizardRules.targetOf(ConsoleGeneration.GEN5, null))
        assertEquals(ConsoleTarget.PS5_UNKNOWN, WizardRules.targetOf(ConsoleGeneration.GEN5, ConsoleFirmware.MODERN))
        assertEquals(ConsoleTarget.PS4_10, WizardRules.targetOf(ConsoleGeneration.GEN4, ConsoleFirmware.MODERN))
        assertEquals(ConsoleTarget.PS4_9, WizardRules.targetOf(ConsoleGeneration.GEN4, ConsoleFirmware.LEGACY))
        assertEquals(ConsoleTarget.PS4_8, WizardRules.targetOf(ConsoleGeneration.GEN4, ConsoleFirmware.ANCIENT))
        assertNull(WizardRules.targetOf(ConsoleGeneration.GEN4, null))
        assertNull(WizardRules.targetOf(null, ConsoleFirmware.MODERN))
    }

    @Test
    fun `online id only allowed on fourth generation below 8_0`() {
        assertTrue(WizardRules.allowsOnlineId(ConsoleTarget.PS4_9))
        assertTrue(WizardRules.allowsOnlineId(ConsoleTarget.PS4_8))
        assertFalse(WizardRules.allowsOnlineId(ConsoleTarget.PS4_10))
        assertFalse(WizardRules.allowsOnlineId(ConsoleTarget.PS5_UNKNOWN))
        assertFalse(WizardRules.allowsOnlineId(null))
    }

    @Test
    fun `pin must be eight digits and console pin four or empty`() {
        assertTrue(WizardRules.isPinValid("12345678"))
        assertFalse(WizardRules.isPinValid("1234567"))
        assertFalse(WizardRules.isPinValid("1234567a"))
        assertTrue(WizardRules.isConsolePinValid(""))
        assertTrue(WizardRules.isConsolePinValid("0000"))
        assertFalse(WizardRules.isConsolePinValid("123"))
        assertFalse(WizardRules.isConsolePinValid("12345"))
    }

    @Test
    fun `digits filter keeps only digits up to max`() {
        assertEquals("12345678", WizardRules.digits("1234-5678-90", WizardRules.PIN_LENGTH))
        assertEquals("", WizardRules.digits("abc", WizardRules.PIN_LENGTH))
    }

    @Test
    fun `address must be dotted ipv4`() {
        assertTrue(WizardRules.isAddressValid("192.168.1.24"))
        assertTrue(WizardRules.isAddressValid(" 10.0.0.1 "))
        assertFalse(WizardRules.isAddressValid("192.168.1"))
        assertFalse(WizardRules.isAddressValid("192.168.1.256"))
        assertFalse(WizardRules.isAddressValid("console.local"))
        assertFalse(WizardRules.isAddressValid(""))
    }

    @Test
    fun `online id is offered while the console is unknown and gated once it is known`() {
        assertTrue(WizardRules.offersOnlineId(null))
        assertTrue(WizardRules.offersOnlineId(ConsoleTarget.PS4_9))
        assertFalse(WizardRules.offersOnlineId(ConsoleTarget.PS5_UNKNOWN))
        assertFalse(WizardRules.offersOnlineId(ConsoleTarget.PS4_10))
    }

    // ---- 註冊方式二選一 ----

    @Test
    fun `both methods offered and pairing code recommended when the console is on this network and awake`() {
        val choices = WizardRules.registerChoicesFor(psnCandidate(), signedIn, "192.168.1.24")
        assertTrue(choices.psn)
        assertTrue(choices.pin)
        assertTrue(choices.needsPicker)
        assertEquals(RegisterMode.PIN, choices.recommended)
    }

    @Test
    fun `setup without a code recommended when the console is in rest mode`() {
        val resting = psnCandidate().copy(discovered = host("192.168.1.24", HostState.STANDBY))
        assertEquals(
            RegisterMode.PSN,
            WizardRules.registerChoicesFor(resting, signedIn, "192.168.1.24").recommended,
        )
    }

    @Test
    fun `account only console still asks but has no pairing code option`() {
        val remote = psnCandidate().copy(discovered = null)
        val choices = WizardRules.registerChoicesFor(remote, signedIn, null)
        assertTrue(choices.needsPicker)
        assertFalse(choices.pin)
        assertNull(choices.recommended)
    }

    @Test
    fun `no picker when only the pairing code works`() {
        val noToken = WizardRules.registerChoicesFor(psnCandidate(), account("a", hasToken = true), "192.168.1.24")
        assertFalse(noToken.needsPicker)
        assertTrue(noToken.pin)
        assertNull(noToken.recommended)
        assertFalse(WizardRules.registerChoicesFor(null, signedIn, "10.0.0.2").needsPicker)
        assertFalse(WizardRules.registerChoicesFor(lanCandidate(), signedIn, "192.168.1.24").needsPicker)
    }

    // ---- 落到 PIN 的原因（16 §5.4） ----

    @Test
    fun `no pin reason when setup without a code is possible`() {
        assertNull(WizardRules.pinReasonFor(psnCandidate(), signedIn, null))
    }

    @Test
    fun `pin reasons that no fix can change come first`() {
        assertEquals(PinReason.MANUAL_ADDRESS, WizardRules.pinReasonFor(null, signedIn, null))
        assertEquals(
            PinReason.NOT_SIGNED_IN,
            WizardRules.pinReasonFor(psnCandidate(), account("a", hasToken = true), null),
        )
        assertEquals(
            PinReason.GEN4,
            WizardRules.pinReasonFor(lanCandidate(isPs5 = false), signedIn, PsnListError.UNREACHABLE),
        )
    }

    @Test
    fun `pin reasons for a console missing from the account list`() {
        assertEquals(PinReason.SIGN_IN_EXPIRED, WizardRules.pinReasonFor(lanCandidate(), signedIn, PsnListError.RELOGIN))
        assertEquals(
            PinReason.PSN_UNREACHABLE,
            WizardRules.pinReasonFor(lanCandidate(), signedIn, PsnListError.UNREACHABLE),
        )
        assertEquals(PinReason.NOT_ON_ACCOUNT, WizardRules.pinReasonFor(lanCandidate(), signedIn, null))
        assertEquals(
            PinReason.AMBIGUOUS_NAME,
            WizardRules.pinReasonFor(lanCandidate().copy(ambiguousName = true), signedIn, null),
        )
        assertEquals(
            PinReason.REMOTE_PLAY_OFF,
            WizardRules.pinReasonFor(psnCandidate(remotePlayEnabled = false), signedIn, null),
        )
    }

    // ---- 登入失敗後的路徑處置（二-4） ----

    @Test
    fun `web login keeps its path and expired never suggests another way`() {
        assertTrue(WizardRules.keepAccountPath(AccountPath.BROWSER))
        assertTrue(WizardRules.keepAccountPath(AccountPath.EMBEDDED))
        // 授權碼過期只要重開登入頁拿新碼
        assertFalse(WizardRules.suggestFallback(WizardRules.EXPIRED_REASON, AccountPath.EMBEDDED))
    }

    @Test
    fun `online id lookup falls back to the picker`() {
        assertFalse(WizardRules.keepAccountPath(AccountPath.ONLINE_ID))
        assertFalse(WizardRules.suggestFallback("not_found", AccountPath.ONLINE_ID))
        // 其他失敗原因（網路、服務）仍然建議換一條路
        assertTrue(WizardRules.suggestFallback("network", AccountPath.BROWSER))
    }

    // ---- Online ID 查詢的失敗引導（27 A2） ----

    @Test
    fun `online id service failures suggest signing in and open the sign in card`() {
        listOf(WizardRules.PARSE_REASON, WizardRules.HTTP_REASON, WizardRules.NETWORK_REASON).forEach { reason ->
            assertTrue(WizardRules.isServiceFailure(reason), reason)
            assertTrue(WizardRules.suggestFallback(reason, AccountPath.ONLINE_ID), reason)
            assertTrue(WizardRules.opensSignInAfterFailure(reason, AccountPath.ONLINE_ID), reason)
        }
    }

    @Test
    fun `online id input failures keep the user on the input`() {
        listOf(WizardRules.NOT_FOUND_REASON, WizardRules.ACCOUNT_ID_FORMAT_REASON).forEach { reason ->
            assertFalse(WizardRules.isServiceFailure(reason), reason)
            assertFalse(WizardRules.suggestFallback(reason, AccountPath.ONLINE_ID), reason)
            assertFalse(WizardRules.opensSignInAfterFailure(reason, AccountPath.ONLINE_ID), reason)
        }
    }

    @Test
    fun `only online id opens the sign in card`() {
        // 手打 Account ID 沒有服務可言；登入那兩條本來就留在原路徑，不會回到選擇器
        listOf(AccountPath.ACCOUNT_ID, AccountPath.EMBEDDED, AccountPath.BROWSER).forEach { path ->
            assertFalse(WizardRules.opensSignInAfterFailure(WizardRules.HTTP_REASON, path), "$path")
        }
        assertFalse(WizardRules.suggestFallback(WizardRules.ACCOUNT_ID_FORMAT_REASON, AccountPath.ACCOUNT_ID))
        // 登入路徑的既有規則不受影響
        assertTrue(WizardRules.suggestFallback(WizardRules.HTTP_REASON, AccountPath.BROWSER))
        assertFalse(WizardRules.suggestFallback(WizardRules.EXPIRED_REASON, AccountPath.EMBEDDED))
    }

    // ---- 帳號步的預設人選（二-8） ----

    @Test
    fun `default account prefers the selected one then a remote ready one`() {
        val plain = account("aaaa", hasToken = false, hasDuid = false)
        val ready = account("bbbb", hasToken = true, hasDuid = true)
        assertEquals("cccc", WizardRules.defaultAccountId("cccc", listOf(plain, ready)))
        assertEquals("bbbb", WizardRules.defaultAccountId(null, listOf(plain, ready)))
    }

    @Test
    fun `default account falls back to the first one and gives up on an empty list`() {
        // 沒有任何一個能遠端連線也要選：至少本機配對可用，Next 才不是灰的
        val plain = account("aaaa", hasToken = false, hasDuid = false)
        assertEquals("aaaa", WizardRules.defaultAccountId(null, listOf(plain, account("dddd"))))
        assertNull(WizardRules.defaultAccountId(null, emptyList()))
    }

    @Test
    fun `access token running out is not expired while refresh token is kept`() {
        // 19 A2：以前這一條會判過期，登入一小時後帳號清單與精靈就一起喊「登入已過期」
        val stale = account("aaaa", hasToken = true, hasDuid = true, expiresAt = NOW - 1, hasRefresh = true)
        assertFalse(WizardRules.isAccountExpired(stale))
    }

    @Test
    fun `account without refresh token is expired`() {
        // v1.0 沒存到，或 PSN 拒絕刷新後被清掉：access token 還沒到期也救不回來
        val rejected = account("aaaa", hasToken = true, hasDuid = true, expiresAt = NOW + 1, hasRefresh = false)
        assertTrue(WizardRules.isAccountExpired(rejected))
        // 從來沒有 token 的帳號（Online ID 查出來的）不算過期，只是不能遠端連線
        assertFalse(WizardRules.isAccountExpired(account("cccc", expiresAt = NOW - 1)))
    }

    // ---- 瀏覽器登入貼錯網址（19 A3） ----

    @Test
    fun `pasted url without code never suggests another way`() {
        // 貼錯網址換一條路也一樣要複製對的網址，建議換路只會把人帶偏
        assertFalse(WizardRules.suggestFallback(WizardRules.NO_CODE_REASON, AccountPath.BROWSER))
        assertTrue(WizardRules.suggestFallback("network", AccountPath.BROWSER))
    }

    // ---- 體檢步的 VPN 列（19 C3） ----

    @Test
    fun `vpn row is green when no vpn is on`() {
        assertEquals(VpnCheck.CLEAR, WizardRules.vpnCheckOf(isVpn = false, consoleAnswered = false))
        assertEquals(VpnCheck.CLEAR, WizardRules.vpnCheckOf(isVpn = false, consoleAnswered = true))
    }

    @Test
    fun `vpn row is green when the console answers through the vpn`() {
        // 自建 VPN／Tailscale 是推薦的出門玩法，和連線醫生 DoctorRules.vpnStatus 同一個口徑
        assertEquals(VpnCheck.TUNNEL, WizardRules.vpnCheckOf(isVpn = true, consoleAnswered = true))
        // 網路狀態沒量到，但主機應答了：路是通的
        assertEquals(VpnCheck.CLEAR, WizardRules.vpnCheckOf(isVpn = null, consoleAnswered = true))
    }

    @Test
    fun `vpn row is red when vpn is on and the console is silent`() {
        assertEquals(VpnCheck.BLOCKED, WizardRules.vpnCheckOf(isVpn = true, consoleAnswered = false))
        // 沒量到網路又沒應答：維持舊行為，照紅燈處理
        assertEquals(VpnCheck.BLOCKED, WizardRules.vpnCheckOf(isVpn = null, consoleAnswered = false))
    }

    private fun candidate(discovered: DiscoveredHost) = HostCandidate(
        key = discovered.address,
        name = discovered.name,
        isPs5 = discovered.isPs5,
        discovered = discovered,
        psn = null,
        stored = null,
    )

    private fun host(address: String, state: HostState) = DiscoveredHost(
        state = state,
        address = address,
        name = "console",
        hostId = null,
        hostType = null,
        systemVersion = "10000000",
        isPs5 = true,
        runningAppTitleId = null,
        runningAppName = null,
        requestPort = 9295,
    )

    private fun account(
        accountId: String,
        hasToken: Boolean = false,
        hasDuid: Boolean = false,
        expiresAt: Long? = null,
        hasRefresh: Boolean = hasToken,
    ) = StoredAccountSummary(
        accountId = accountId,
        onlineId = "",
        hasToken = hasToken,
        tokenExpiresAt = expiresAt,
        tokenHasDuid = hasDuid,
        hasRefreshToken = hasRefresh,
        createdAt = 0L,
    )

    private val signedIn = account("a", hasToken = true, hasDuid = true)

    private fun lanCandidate(isPs5: Boolean = true) = candidate(host("192.168.1.24", HostState.READY))
        .copy(isPs5 = isPs5)

    private fun psnCandidate(remotePlayEnabled: Boolean = true) = lanCandidate().copy(
        psn = PsnConsoleDevice(
            type = HolepunchConsoleType.PS5,
            name = "console",
            uid = ByteArray(32),
            remotePlayEnabled = remotePlayEnabled,
        ),
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
