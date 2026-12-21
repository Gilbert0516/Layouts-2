package com.dylan.remotepad.feature.hosts.wizard

import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.session.PsnConsoleDevice
import com.dylan.remotepad.feature.hosts.HostsRoutes
import com.dylan.remotepad.feature.hosts.psn.HostCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WizardFlowStateTest {

    @Test
    fun `welcome always advances and never goes back`() {
        val state = WizardFlowState()
        assertTrue(state.canGoNext)
        assertFalse(state.canGoBack)
        assertEquals(WizardStep.ACCOUNT, state.next().step)
        assertEquals(WizardStep.WELCOME, state.back().step)
    }

    @Test
    fun `manual branch derives the target from generation and firmware`() {
        // 16 §5.1 之後世代只在「手動輸入 IP」那條分支上問，它不再是自己一步
        val base = WizardFlowState(step = WizardStep.CONSOLES)
        assertNull(base.target)

        val gen4 = base.selectGeneration(ConsoleGeneration.GEN4)
        assertNull(gen4.target)
        val gen4Legacy = gen4.selectFirmware(ConsoleFirmware.LEGACY)
        assertTrue(gen4Legacy.allowsOnlineId)
        assertTrue(gen4Legacy.isGen4)

        val gen5 = gen4Legacy.selectGeneration(ConsoleGeneration.GEN5)
        assertNull(gen5.firmware)
        assertFalse(gen5.allowsOnlineId)
        assertFalse(gen5.isGen4)
    }

    @Test
    fun `a chosen candidate wins over the manual generation`() {
        val ps5 = candidate(isPs5 = true, address = "192.168.1.24")
        val state = WizardFlowState(step = WizardStep.CONSOLES)
            .selectFirmware(ConsoleFirmware.LEGACY)
            .copy(candidate = ps5)
        assertFalse(state.isGen4)
        assertFalse(state.allowsOnlineId)
    }

    @Test
    fun `online id is offered while the console is still unknown`() {
        // 帳號步排在選主機前面：這時灰掉等於這條路徑在手機上永遠不存在（16 §1.2 的 B2）
        val account = WizardFlowState(step = WizardStep.ACCOUNT)
        assertNull(account.target)
        assertTrue(account.offersOnlineId)
        assertFalse(account.allowsOnlineId)
        assertFalse(account.copy(candidate = candidate(isPs5 = true)).offersOnlineId)
    }

    @Test
    fun `register mode needs both a psn console and a remote ready account`() {
        val psn = candidate(isPs5 = true, psn = device())
        val lanOnly = candidate(isPs5 = true, address = "192.168.1.24")
        assertEquals(RegisterMode.PSN, WizardRules.registerModeFor(psn, account(remoteReady = true)))
        assertEquals(RegisterMode.PIN, WizardRules.registerModeFor(psn, account(remoteReady = false)))
        assertEquals(RegisterMode.PIN, WizardRules.registerModeFor(lanOnly, account(remoteReady = true)))
        assertEquals(RegisterMode.PIN, WizardRules.registerModeFor(null, account(remoteReady = true)))
    }

    @Test
    fun `a psn only console without a token cannot be picked`() {
        val psnOnly = candidate(isPs5 = true, psn = device())
        assertTrue(WizardRules.isCandidateSelectable(psnOnly, account(remoteReady = true)))
        // 免 PIN 走不了（沒 token）、PIN 也走不了（沒有位址）
        assertFalse(WizardRules.isCandidateSelectable(psnOnly, account(remoteReady = false)))
        // 主機關掉遠端遊玩：免 PIN 沒得走，但區網位址還在，PIN 可以
        val offButLocal = candidate(
            isPs5 = true,
            address = "192.168.1.24",
            psn = device(remotePlayEnabled = false),
        )
        assertTrue(WizardRules.isCandidateSelectable(offButLocal, account(remoteReady = true)))
        assertEquals(RegisterMode.PIN, WizardRules.registerModeFor(offButLocal, account(remoteReady = true)))
    }

    @Test
    fun `selecting firmware implies fourth generation`() {
        val state = WizardFlowState().selectFirmware(ConsoleFirmware.MODERN)
        assertEquals(ConsoleGeneration.GEN4, state.generation)
        assertEquals(ConsoleFirmware.MODERN, state.firmware)
    }

    @Test
    fun `account and console steps gate on their data`() {
        val account = WizardFlowState(step = WizardStep.ACCOUNT)
        assertFalse(account.canGoNext)
        assertTrue(account.copy(accountId = "AAAAAAAAAAA=").canGoNext)

        val consoles = WizardFlowState(step = WizardStep.CONSOLES)
        assertFalse(consoles.canGoNext)
        // 清單上選一台，或手動輸入一個位址，兩種都算選好了
        assertTrue(consoles.copy(candidate = candidate(isPs5 = true, psn = device())).canGoNext)
        assertTrue(consoles.copy(address = "192.168.1.24").canGoNext)
    }

    @Test
    fun `pairing needs pin console pin and address`() {
        val base = WizardFlowState(step = WizardStep.REGISTER, address = "192.168.1.24")
        assertFalse(base.canStartPairing)
        assertTrue(base.copy(pin = "12345678").canStartPairing)
        assertTrue(base.copy(pin = "12345678", consolePin = "1234").canStartPairing)
        assertFalse(base.copy(pin = "12345678", consolePin = "12").canStartPairing)
        assertFalse(base.copy(pin = "12345678", address = null).canStartPairing)
    }

    @Test
    fun `paired state locks the back navigation and advances to check`() {
        val pair = WizardFlowState(step = WizardStep.REGISTER, address = "1.2.3.4")
        assertTrue(pair.canGoBack)
        assertFalse(pair.canGoNext)
        val paired = pair.copy(paired = true)
        assertFalse(paired.canGoBack)
        assertEquals(WizardStep.CHECK, paired.next().step)
        assertFalse(paired.next().canGoBack)
    }

    @Test
    fun `countdown ticks down and reports expiry`() {
        var state = WizardFlowState(step = WizardStep.REGISTER).startCountdown()
        assertEquals(WizardRules.PAIR_SECONDS, state.secondsLeft)
        assertFalse(state.countdownExpired)
        repeat(WizardRules.PAIR_SECONDS) { state = state.tick() }
        assertEquals(0, state.secondsLeft)
        assertTrue(state.countdownExpired)
        assertEquals(0, state.tick().secondsLeft)
        assertFalse(WizardFlowState().tick().countdownExpired)
    }

    @Test
    fun `step indicator maps back to steps with welcome as fallback`() {
        assertEquals(0, WizardStep.WELCOME.indicator)
        assertEquals(4, WizardStep.CHECK.indicator)
        assertEquals(WizardStep.REGISTER, WizardStep.ofIndicator(3))
        assertEquals(WizardStep.WELCOME, WizardStep.ofIndicator(9))
        assertEquals(WizardStep.TOTAL_STEPS, WizardStep.entries.size - 1)
        // 路由上的兩個入口（HostsRoutes）都是照 indicator 寫死的常數
        assertEquals(WizardStep.REGISTER.indicator, HostsRoutes.REPAIR_STEP)
        assertEquals(WizardStep.CONSOLES.indicator, HostsRoutes.ADD_HOST_STEP)
    }

    private fun candidate(
        isPs5: Boolean,
        address: String? = null,
        psn: PsnConsoleDevice? = null,
    ) = HostCandidate(
        key = "key",
        name = "Living room",
        isPs5 = isPs5,
        discovered = address?.let { discovered(it, isPs5) },
        psn = psn,
        stored = null,
    )

    private fun discovered(address: String, isPs5: Boolean) = DiscoveredHost(
        state = HostState.READY,
        address = address,
        name = "Living room",
        hostId = "host-1",
        hostType = null,
        systemVersion = if (isPs5) "10000000" else "7000000",
        isPs5 = isPs5,
        runningAppTitleId = null,
        runningAppName = null,
        requestPort = 9295,
    )

    private fun device(remotePlayEnabled: Boolean = true) = PsnConsoleDevice(
        type = HolepunchConsoleType.PS5,
        name = "Living room",
        uid = ByteArray(32),
        remotePlayEnabled = remotePlayEnabled,
    )

    private fun account(remoteReady: Boolean) = StoredAccountSummary(
        accountId = "AAAAAAAAAAA=",
        onlineId = "",
        hasToken = remoteReady,
        tokenExpiresAt = null,
        tokenHasDuid = remoteReady,
        createdAt = 0L,
    )
}
