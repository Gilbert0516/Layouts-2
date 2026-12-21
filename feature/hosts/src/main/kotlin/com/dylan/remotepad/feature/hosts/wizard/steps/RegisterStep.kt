package com.dylan.remotepad.feature.hosts.wizard.steps

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dylan.remotepad.core.session.ConnectLogSnapshot
import com.dylan.remotepad.core.session.PsnRegistFailure
import com.dylan.remotepad.core.session.RemotePhaseStep
import com.dylan.remotepad.core.session.textArgument
import com.dylan.remotepad.core.session.textRes
import com.dylan.remotepad.core.ui.components.ConnectLogDetails
import com.dylan.remotepad.core.ui.components.ConnectWaitLine
import com.dylan.remotepad.core.ui.components.ConnectWaitPanel
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.connectWaitTips
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.ChoiceCard
import com.dylan.remotepad.feature.hosts.common.ErrorText
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.wizard.PairingUiState
import com.dylan.remotepad.feature.hosts.wizard.PinReason
import com.dylan.remotepad.feature.hosts.wizard.RegisterChoices
import com.dylan.remotepad.feature.hosts.wizard.RegisterMode
import com.dylan.remotepad.feature.hosts.wizard.RegisterStepProgress
import com.dylan.remotepad.feature.hosts.wizard.RegisterStepStatus
import com.dylan.remotepad.feature.hosts.wizard.RegisterUiState
import com.dylan.remotepad.feature.hosts.wizard.WizardFlowState

/**
 * 步 3 註冊（16 §5.4）：同一頁四種型態。
 *
 * - 確認中：重新配對直接跳進來時，要先補拉帳號主機清單才知道免 PIN 能不能走。
 * - 方式選擇：免 PIN 能走時，把「配對碼」與「免配對碼」並排讓使用者自己選（[RegisterChoices]）。
 *   以前是自動開始免 PIN，但它實測要等半分鐘以上，主機已經開著的人抄碼幾秒就好（實機回饋）。
 *   免 PIN 失敗或取消後也回到這裡，上方說明原因，兩條路都還在。
 * - 免 PIN 進度：四段進度跑完就存檔進體檢步。
 * - PIN：8 位配對碼表單。只有 PIN 一條路時直接落在這裡，上方說明為什麼沒有免配對碼。
 */
@Composable
fun RegisterStep(
    flow: WizardFlowState,
    register: RegisterUiState,
    pairing: PairingUiState,
    choices: RegisterChoices,
    onChoosePin: () -> Unit,
    onChoosePsn: () -> Unit,
    onCancelPsn: () -> Unit,
    onPinChange: (String) -> Unit,
    onConsolePinChange: (String) -> Unit,
    onRetryPairing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        when {
            register.checking -> CheckingRow()

            register.running -> {
                // 限制條件放在等待面板上方：「主機沒開機／沒開遠端遊玩／韌體太舊」在畫面上長得完全一樣
                // （都是等很久然後失敗），等的時候看得到比事後解釋有用
                HintText(text = stringResource(R.string.hosts_wizard_register_limits))
                PsnRegisterProgress(register = register, onCancel = onCancelPsn)
            }

            register.picking -> MethodPicker(
                register = register,
                choices = choices,
                isGen4 = flow.isGen4,
                onChoosePin = onChoosePin,
                onChoosePsn = onChoosePsn,
            )

            else -> PinBranch(
                flow = flow,
                register = register,
                pairing = pairing,
                onPinChange = onPinChange,
                onConsolePinChange = onConsolePinChange,
                onRetryPairing = onRetryPairing,
            )
        }
    }
}

@Composable
private fun CheckingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(RemotePadDimens.iconCard),
            color = RemotePadTheme.colors.primary,
        )
        BodyText(text = stringResource(R.string.hosts_wizard_consoles_psn_loading))
    }
}

/**
 * 配對碼／免配對碼二選一。
 *
 * 兩張卡的說明只講使用者做決定需要的三件事：要不要走到主機前、大概要等多久、主機要滿足什麼條件。
 * 卡片順序固定不隨建議變動，建議只掛標籤：順序跟著狀態跳，重試時點到的會是另一張。
 */
@Composable
private fun MethodPicker(
    register: RegisterUiState,
    choices: RegisterChoices,
    isGen4: Boolean,
    onChoosePin: () -> Unit,
    onChoosePsn: () -> Unit,
) {
    val failure = register.failure
    if (failure != null) {
        ErrorText(text = stringResource(failureText(failure, isGen4 = isGen4)))
    } else if (register.cancelled) {
        HintText(text = stringResource(R.string.hosts_wizard_register_cancelled))
    }
    // 剛跑完一輪免 PIN（失敗或取消）時留一個收合的日誌入口：失敗文案只講結論，
    // 想知道卡在哪一段、或要回報問題的人得看得到過程
    val log = register.log
    if (log != null && (failure != null || register.cancelled)) {
        ConnectLogDetails(
            lines = localizedWaitLines(log),
            rawLines = log.raw.map { ConnectWaitLine(it.elapsedMs, it.text) },
        )
    }

    BodyText(text = stringResource(R.string.hosts_wizard_register_method_intro))
    val recommended = stringResource(R.string.hosts_account_recommended)
    ChoiceCard(
        title = stringResource(R.string.hosts_wizard_register_method_pin_title),
        description = stringResource(
            if (choices.pin) {
                R.string.hosts_wizard_register_method_pin_desc
            } else {
                R.string.hosts_wizard_register_method_pin_unavailable
            },
        ),
        tagText = recommended.takeIf { choices.recommended == RegisterMode.PIN },
        enabled = choices.pin,
        onClick = onChoosePin.takeIf { choices.pin },
    )
    val triedPsn = failure != null || register.cancelled
    ChoiceCard(
        title = stringResource(R.string.hosts_wizard_register_method_psn_title),
        description = stringResource(R.string.hosts_wizard_register_method_psn_desc),
        tagText = when {
            // 打洞失敗常常是「這一次」的網路不行，換個網路再試一次就過
            triedPsn -> stringResource(R.string.hosts_wizard_pair_retry)
            choices.recommended == RegisterMode.PSN -> recommended
            else -> null
        },
        onClick = onChoosePsn,
    )
}

/** PIN 表單，上方先講清楚為什麼這台只能用配對碼（沒有的話不講）。 */
@Composable
private fun PinBranch(
    flow: WizardFlowState,
    register: RegisterUiState,
    pairing: PairingUiState,
    onPinChange: (String) -> Unit,
    onConsolePinChange: (String) -> Unit,
    onRetryPairing: () -> Unit,
) {
    val pinReason = register.pinReason
    if (pinReason != null) {
        // 登入成功卻直接要抄碼，使用者會以為免 PIN 是假的（實機回饋）。
        // 修得好的用錯誤色，本來就只能用碼的用提示色。
        val text = stringResource(pinReasonText(pinReason))
        if (pinReason.fixable) ErrorText(text = text) else HintText(text = text)
    }

    // 沒有區網位址時 PIN 表單填了也送不出去（07 §3.2 的配對走的是直連），停在一個永遠灰的
    // 「配對」鈕上比直接講清楚要糟得多
    if (flow.address.isNullOrBlank()) {
        HintText(text = stringResource(R.string.hosts_wizard_register_needs_address))
        return
    }

    PairStep(
        flow = flow,
        pairing = pairing,
        onPinChange = onPinChange,
        onConsolePinChange = onConsolePinChange,
        onRetry = onRetryPairing,
        // 外層 Column 已經在捲動，內層不能再捲（見 PairStep 的參數說明）
        scrollable = false,
    )
}

/**
 * 免 PIN 的等待面板（16 §5.4、§9）。
 *
 * 和遠端連線頁是同一組階段（core-session 的 [RemotePhaseStep]），只有最後一段
 * 的文案不同：那邊打通了是要開始串流，這邊打通了是要送註冊請求。
 * 一跑二三十秒，所以除了分段進度，還把背景在做的事一行一行刷出來。
 */
@Composable
private fun PsnRegisterProgress(register: RegisterUiState, onCancel: () -> Unit) {
    val steps = listOf(
        stringResource(R.string.hosts_wizard_register_step_token),
        stringResource(R.string.hosts_wizard_register_step_session),
        stringResource(R.string.hosts_wizard_register_step_addresses),
        stringResource(R.string.hosts_wizard_register_step_register),
    )
    val log = register.log
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap)) {
        ConnectWaitPanel(
            steps = steps,
            // READY 在這一頁代表「正在向主機註冊」，還沒結束，停在最後一段繼續脈動
            currentStep = currentStepIndex(register.step).coerceAtMost(PanelSteps.lastIndex),
            running = register.running,
            startedAtMs = log?.startedAtMs,
            lines = if (log != null) localizedWaitLines(log) else emptyList(),
            rawLines = log?.raw.orEmpty().map { ConnectWaitLine(it.elapsedMs, it.text) },
            tips = connectWaitTips(forSetup = true),
        )
        SecondaryButton(
            text = stringResource(R.string.hosts_wizard_register_cancel),
            onClick = onCancel,
        )
    }
}

/** 面板上的四段，順序與 [PsnRegisterProgress] 的標籤一致。 */
private val PanelSteps = listOf(
    RemotePhaseStep.REFRESHING_TOKEN,
    RemotePhaseStep.OPENING_SESSION,
    RemotePhaseStep.SWAPPING_ADDRESSES,
    RemotePhaseStep.PUNCHING,
)

/**
 * 目前在跑第幾段：第一個還沒完成的那段。沿用 [RegisterStepProgress] 的判定，
 * 準備階段落在第 0 段、全部完成時等於段數。
 */
private fun currentStepIndex(step: RemotePhaseStep?): Int =
    PanelSteps.indexOfFirst { RegisterStepProgress.statusOf(step, it) != RegisterStepStatus.DONE }
        .let { if (it < 0) PanelSteps.size else it }

/** 日誌事件翻成在地化的一行；佔位符由 core-session 決定要不要填。 */
@Composable
private fun localizedWaitLines(log: ConnectLogSnapshot): List<ConnectWaitLine> =
    log.entries.map { entry ->
        val res = entry.textRes()
        val text = entry.textArgument?.let { stringResource(res, it) } ?: stringResource(res)
        ConnectWaitLine(entry.elapsedMs, text)
    }

/** 沒有嘗試免 PIN 的原因，一種一條文案；過期與連不上沿用免 PIN 失敗那兩條，說法本來就一樣。 */
@StringRes
private fun pinReasonText(reason: PinReason): Int = when (reason) {
    PinReason.MANUAL_ADDRESS -> R.string.hosts_wizard_register_pin_manual
    PinReason.NOT_SIGNED_IN -> R.string.hosts_wizard_register_pin_not_signed_in
    PinReason.GEN4 -> R.string.hosts_wizard_register_pin_gen4
    PinReason.SIGN_IN_EXPIRED -> R.string.hosts_wizard_register_failed_relogin
    PinReason.PSN_UNREACHABLE -> R.string.hosts_wizard_register_failed_psn
    PinReason.AMBIGUOUS_NAME -> R.string.hosts_wizard_register_pin_ambiguous
    PinReason.NOT_ON_ACCOUNT -> R.string.hosts_wizard_register_pin_not_on_account
    PinReason.REMOTE_PLAY_OFF -> R.string.hosts_wizard_register_pin_remote_off
}

/** 使用者處理之後就能改走免 PIN 的原因。 */
private val PinReason.fixable: Boolean
    get() = this in setOf(
        PinReason.SIGN_IN_EXPIRED,
        PinReason.PSN_UNREACHABLE,
        PinReason.AMBIGUOUS_NAME,
        PinReason.NOT_ON_ACCOUNT,
        PinReason.REMOTE_PLAY_OFF,
    )

/**
 * 每一種失敗一條文案（16 §5.4）。
 *
 * [PsnRegistFailure.REGIST_REJECTED] 在第四代主機上幾乎都是同一個原因：這台不是該 PSN 帳號的
 * 主要主機（16 §4.2 最後一段）。第五代沒有「主要主機」這回事，講成那樣只會讓人去找一個
 * 不存在的設定，所以兩種分開。
 */
@StringRes
private fun failureText(failure: PsnRegistFailure, isGen4: Boolean): Int = when (failure) {
    PsnRegistFailure.DISABLED -> R.string.hosts_wizard_register_failed_disabled
    PsnRegistFailure.NEEDS_ACCOUNT -> R.string.hosts_wizard_register_failed_account
    PsnRegistFailure.NEEDS_RELOGIN -> R.string.hosts_wizard_register_failed_relogin
    PsnRegistFailure.PSN_UNREACHABLE -> R.string.hosts_wizard_register_failed_psn
    PsnRegistFailure.HOST_OFFLINE -> R.string.hosts_wizard_register_failed_offline
    PsnRegistFailure.PUNCH_FAILED -> R.string.hosts_wizard_register_failed_punch
    PsnRegistFailure.REGIST_REJECTED -> if (isGen4) {
        R.string.hosts_wizard_register_failed_not_primary
    } else {
        R.string.hosts_wizard_register_failed_rejected
    }

    PsnRegistFailure.TIMEOUT -> R.string.hosts_wizard_register_failed_timeout
    PsnRegistFailure.UNKNOWN -> R.string.hosts_wizard_register_failed_unknown
}
