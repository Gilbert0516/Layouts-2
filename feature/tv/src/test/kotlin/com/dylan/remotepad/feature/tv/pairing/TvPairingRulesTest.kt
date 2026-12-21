package com.dylan.remotepad.feature.tv.pairing

import android.view.KeyEvent
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.feature.hosts.wizard.WizardStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvPairingRulesTest {

    @Test
    fun `back exits on the first step and walks back afterwards`() {
        // WELCOME 那一格畫的是 TV 自己的主機類型步（docs/16 §5.1 之後手機沒有這一步了）
        assertEquals(TvBackAction.EXIT, TvPairingRules.backAction(WizardStep.WELCOME, false, false))
        assertEquals(TvBackAction.PREVIOUS_STEP, TvPairingRules.backAction(WizardStep.ACCOUNT, false, false))
        assertEquals(TvBackAction.PREVIOUS_STEP, TvPairingRules.backAction(WizardStep.CONSOLES, false, false))
        assertEquals(TvBackAction.PREVIOUS_STEP, TvPairingRules.backAction(WizardStep.REGISTER, false, false))
    }

    @Test
    fun `back cancels a running pairing and waits for lookups and saving`() {
        assertEquals(TvBackAction.CANCEL_PAIRING, TvPairingRules.backAction(WizardStep.REGISTER, true, false))
        assertEquals(TvBackAction.IGNORE, TvPairingRules.backAction(WizardStep.ACCOUNT, false, true))
        assertEquals(TvBackAction.IGNORE, TvPairingRules.backAction(WizardStep.CHECK, false, false))
    }

    @Test
    fun `progress maps the wizard steps onto four`() {
        assertEquals(1, TvPairingRules.progressOf(WizardStep.WELCOME))
        assertEquals(2, TvPairingRules.progressOf(WizardStep.ACCOUNT))
        assertEquals(3, TvPairingRules.progressOf(WizardStep.CONSOLES))
        assertEquals(4, TvPairingRules.progressOf(WizardStep.REGISTER))
        assertEquals(4, TvPairingRules.progressOf(WizardStep.CHECK))
    }

    @Test
    fun `online id falls back to account id when the console does not allow it`() {
        assertEquals(
            TvAccountMethod.ACCOUNT_ID,
            TvPairingRules.effectiveAccountMethod(TvAccountMethod.ONLINE_ID, allowsOnlineId = false),
        )
        assertEquals(
            TvAccountMethod.ONLINE_ID,
            TvPairingRules.effectiveAccountMethod(TvAccountMethod.ONLINE_ID, allowsOnlineId = true),
        )
        assertEquals(
            TvAccountMethod.ACCOUNT_ID,
            TvPairingRules.effectiveAccountMethod(TvAccountMethod.ACCOUNT_ID, allowsOnlineId = true),
        )
    }

    @Test
    fun `digits stop at the field length`() {
        var pin = ""
        repeat(10) { pin = TvPairingRules.appendDigit(pin, '7', TvPinTarget.PAIRING_CODE) }
        assertEquals("77777777", pin)

        var passcode = ""
        repeat(6) { passcode = TvPairingRules.appendDigit(passcode, '1', TvPinTarget.CONSOLE_PASSCODE) }
        assertEquals("1111", passcode)

        assertEquals("12", TvPairingRules.appendDigit("12", 'x', TvPinTarget.PAIRING_CODE))
    }

    @Test
    fun `delete and clear edit the current field`() {
        assertEquals("123", TvPairingRules.applyKey("1234", TvPadKey.Delete, TvPinTarget.PAIRING_CODE))
        assertEquals("", TvPairingRules.applyKey("", TvPadKey.Delete, TvPinTarget.PAIRING_CODE))
        assertEquals("", TvPairingRules.applyKey("1234", TvPadKey.Clear, TvPinTarget.CONSOLE_PASSCODE))
        assertEquals("12345", TvPairingRules.applyKey("1234", TvPadKey.Digit('5'), TvPinTarget.PAIRING_CODE))
    }

    @Test
    fun `focus moves to pair only when the last digit lands`() {
        assertTrue(TvPairingRules.shouldFocusPairAction(TvPinTarget.PAIRING_CODE, "1234567", "12345678"))
        assertFalse(TvPairingRules.shouldFocusPairAction(TvPinTarget.PAIRING_CODE, "12345678", "12345678"))
        assertFalse(TvPairingRules.shouldFocusPairAction(TvPinTarget.PAIRING_CODE, "123456", "1234567"))
        assertTrue(TvPairingRules.shouldFocusPairAction(TvPinTarget.CONSOLE_PASSCODE, "123", "1234"))
    }

    @Test
    fun `number keys on the remote map to digits`() {
        assertEquals('0', TvPairingRules.digitForKeyCode(KeyEvent.KEYCODE_0))
        assertEquals('9', TvPairingRules.digitForKeyCode(KeyEvent.KEYCODE_9))
        assertEquals('5', TvPairingRules.digitForKeyCode(KeyEvent.KEYCODE_NUMPAD_5))
        assertNull(TvPairingRules.digitForKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(TvPairingRules.isDeleteKeyCode(KeyEvent.KEYCODE_DEL))
        assertFalse(TvPairingRules.isDeleteKeyCode(KeyEvent.KEYCODE_BACK))
    }

    @Test
    fun `pad has every digit exactly once plus delete and clear`() {
        val keys = TvPairingRules.padRows.flatten()
        val digits = keys.filterIsInstance<TvPadKey.Digit>().map { it.value }.sorted()
        assertEquals(('0'..'9').toList(), digits)
        assertEquals(1, keys.count { it == TvPadKey.Delete })
        assertEquals(1, keys.count { it == TvPadKey.Clear })
        assertTrue(TvPairingRules.padRows.all { it.size == 3 })
    }

    @Test
    fun `code displays keep fixed slots`() {
        assertEquals("–––– ––––", TvPairingRules.pairingCodeDisplay(""))
        assertEquals("1234 5–––", TvPairingRules.pairingCodeDisplay("12345"))
        assertEquals("1234 5678", TvPairingRules.pairingCodeDisplay("12345678"))
        assertEquals("••––", TvPairingRules.passcodeDisplay("12"))
        assertEquals("––––", TvPairingRules.passcodeDisplay(""))
    }

    @Test
    fun `countdown is mm ss and never negative`() {
        assertEquals("05:00", TvPairingRules.formatCountdown(300))
        assertEquals("00:09", TvPairingRules.formatCountdown(9))
        assertEquals("00:00", TvPairingRules.formatCountdown(-3))
    }

    @Test
    fun `only ready hosts advance on click`() {
        assertTrue(TvPairingRules.advanceOnHostClick(HostState.READY))
        assertFalse(TvPairingRules.advanceOnHostClick(HostState.STANDBY))
        assertFalse(TvPairingRules.advanceOnHostClick(HostState.UNKNOWN))
    }
}
