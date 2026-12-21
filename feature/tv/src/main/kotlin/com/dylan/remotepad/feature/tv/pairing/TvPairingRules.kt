package com.dylan.remotepad.feature.tv.pairing

import android.view.KeyEvent
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import com.dylan.remotepad.feature.hosts.wizard.WizardStep
import java.util.Locale

/** TV 帳號步的兩個選項（docs/11 D3）。 */
enum class TvAccountMethod {
    /** 照著手機帳號頁抄 Account ID；所有主機都能用。 */
    ACCOUNT_ID,

    /** Online ID 公開查詢；只有 8.0 以下的第四代能用，規則與手機相同。 */
    ONLINE_ID,
}

/** 數字盤目前輸入到哪一格。 */
enum class TvPinTarget {
    PAIRING_CODE,
    CONSOLE_PASSCODE,
}

/** 返回鍵在各步的行為。 */
enum class TvBackAction {
    /** 離開配對頁。 */
    EXIT,
    PREVIOUS_STEP,

    /** 先中止進行中的配對請求，留在配對步。 */
    CANCEL_PAIRING,

    /** 什麼都不做：請求還在跑、或主機正在寫入。 */
    IGNORE,
}

/** 數字盤上的一顆鍵。 */
sealed interface TvPadKey {
    data class Digit(val value: Char) : TvPadKey

    data object Delete : TvPadKey

    data object Clear : TvPadKey
}

/**
 * TV 配對頁的純邏輯，不碰 Compose，可在 JVM 單測。
 *
 * 步驟狀態機仍然是手機精靈那一套（[com.dylan.remotepad.feature.hosts.wizard.WizardFlowState]），
 * 這裡只補 TV 才有的部分：沒有歡迎頁與體檢步、數字盤、遙控器按鍵。
 */
object TvPairingRules {

    /** TV 只顯示四步：主機類型、帳號、找主機、配對。 */
    const val TOTAL_STEPS: Int = 4

    /**
     * 步驟序號（1 起算）；體檢步只是寫入中的過渡，併進最後一格。
     *
     * 手機的步驟自 docs/16 §5.1 起少了「主機類型」那一步（世代由候選主機自己帶），
     * TV 沒有那份合併清單、仍然要先問世代，所以把主機類型畫在 [WizardStep.WELCOME]
     * 這一格上——TV 本來就沒有歡迎頁，那一格是空的。
     */
    fun progressOf(step: WizardStep): Int = when (step) {
        WizardStep.WELCOME -> 1
        WizardStep.ACCOUNT -> 2
        WizardStep.CONSOLES -> 3
        WizardStep.REGISTER, WizardStep.CHECK -> 4
    }

    /**
     * 返回鍵的行為。
     *
     * 帳號查詢進行中不讓退：請求沒有中止的入口，退回上一步之後查詢成功會把人又推回帳號步的下一步，
     * 比等幾秒更讓人困惑（請求本身有逾時）。配對請求可以中止，就先中止。
     */
    fun backAction(step: WizardStep, pairingRunning: Boolean, accountBusy: Boolean): TvBackAction =
        when (step) {
            WizardStep.WELCOME -> TvBackAction.EXIT
            WizardStep.ACCOUNT -> if (accountBusy) TvBackAction.IGNORE else TvBackAction.PREVIOUS_STEP
            WizardStep.CONSOLES -> TvBackAction.PREVIOUS_STEP
            WizardStep.REGISTER ->
                if (pairingRunning) TvBackAction.CANCEL_PAIRING else TvBackAction.PREVIOUS_STEP
            WizardStep.CHECK -> TvBackAction.IGNORE
        }

    /**
     * 實際生效的帳號選項。
     *
     * 使用者先選了 Online ID、又退回去把主機改成不支援的型號時，要自動退回 Account ID，
     * 不能讓一個已停用的選項繼續生效。
     */
    fun effectiveAccountMethod(chosen: TvAccountMethod, allowsOnlineId: Boolean): TvAccountMethod =
        if (chosen == TvAccountMethod.ONLINE_ID && !allowsOnlineId) TvAccountMethod.ACCOUNT_ID else chosen

    fun maxLength(target: TvPinTarget): Int = when (target) {
        TvPinTarget.PAIRING_CODE -> WizardRules.PIN_LENGTH
        TvPinTarget.CONSOLE_PASSCODE -> WizardRules.CONSOLE_PIN_LENGTH
    }

    /** 數字盤按一個數字；滿格後不再變。 */
    fun appendDigit(current: String, digit: Char, target: TvPinTarget): String {
        if (!digit.isDigit()) return current
        if (current.length >= maxLength(target)) return current
        return WizardRules.digits(current + digit, maxLength(target))
    }

    fun deleteLast(current: String): String = current.dropLast(1)

    /** 按鍵之後的新值。 */
    fun applyKey(current: String, key: TvPadKey, target: TvPinTarget): String = when (key) {
        is TvPadKey.Digit -> appendDigit(current, key.value, target)
        TvPadKey.Delete -> deleteLast(current)
        TvPadKey.Clear -> ""
    }

    fun isComplete(target: TvPinTarget, value: String): Boolean = value.length == maxLength(target)

    /**
     * 剛打完最後一碼：焦點該移到「配對」鍵。
     *
     * 只看這一次按鍵有沒有讓欄位從未滿變成滿格；在滿格狀態下再按數字不算，否則焦點會一直被搶走。
     */
    fun shouldFocusPairAction(target: TvPinTarget, before: String, after: String): Boolean =
        before != after && isComplete(target, after)

    /** 遙控器或鍵盤的數字鍵（上排與數字鍵盤區）。不是數字鍵回 null。 */
    fun digitForKeyCode(keyCode: Int): Char? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (keyCode - KeyEvent.KEYCODE_0)
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> '0' + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)
        else -> null
    }

    fun isDeleteKeyCode(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL

    /** 3×4 數字盤：電話式排列，最下排是清除、0、刪除。 */
    val padRows: List<List<TvPadKey>> = listOf(
        listOf(TvPadKey.Digit('1'), TvPadKey.Digit('2'), TvPadKey.Digit('3')),
        listOf(TvPadKey.Digit('4'), TvPadKey.Digit('5'), TvPadKey.Digit('6')),
        listOf(TvPadKey.Digit('7'), TvPadKey.Digit('8'), TvPadKey.Digit('9')),
        listOf(TvPadKey.Clear, TvPadKey.Digit('0'), TvPadKey.Delete),
    )

    /** 未填的格位符號。 */
    const val EMPTY_SLOT: Char = '–'

    /** 已填的主機密碼遮罩符號。 */
    const val MASK_SLOT: Char = '•'

    /**
     * 配對碼的顯示：固定 8 格、4+4 分組，未填的用 [EMPTY_SLOT]。
     * 照著主機畫面抄的時候，看得出「抄到第幾碼」比游標好用。
     */
    fun pairingCodeDisplay(pin: String): String {
        val slots = (0 until WizardRules.PIN_LENGTH).map { index -> pin.getOrNull(index) ?: EMPTY_SLOT }
        val half = WizardRules.PIN_LENGTH / 2
        return slots.take(half).joinToString("") + " " + slots.drop(half).joinToString("")
    }

    /** 主機密碼的顯示：固定 4 格，已填的遮罩。 */
    fun passcodeDisplay(passcode: String): String =
        (0 until WizardRules.CONSOLE_PIN_LENGTH)
            .map { index -> if (index < passcode.length) MASK_SLOT else EMPTY_SLOT }
            .joinToString("")

    /** mm:ss；計時值固定用 [Locale.US] 排版（05 §4.3 number 樣式）。 */
    fun formatCountdown(secondsLeft: Int): String {
        val safe = secondsLeft.coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", safe / SECONDS_PER_MINUTE, safe % SECONDS_PER_MINUTE)
    }

    /**
     * 點了清單上的主機要不要直接前進。
     *
     * 開著的主機點了就走，少按一次「下一步」；待機或沒回應的先停在這頁，
     * 使用者才有機會按喚醒或改用手動位址。
     */
    fun advanceOnHostClick(state: HostState): Boolean = state == HostState.READY

    private const val SECONDS_PER_MINUTE = 60
}
