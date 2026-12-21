package com.dylan.remotepad.feature.hosts.wizard

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.StepIndicator
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.rememberAnimationsEnabled
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.account.AccountActions
import com.dylan.remotepad.feature.hosts.common.PageTitle
import com.dylan.remotepad.feature.hosts.wizard.steps.AccountStep
import com.dylan.remotepad.feature.hosts.wizard.steps.CheckStep
import com.dylan.remotepad.feature.hosts.wizard.steps.ConsolesStep
import com.dylan.remotepad.feature.hosts.wizard.steps.RegisterStep
import com.dylan.remotepad.feature.hosts.wizard.steps.WelcomeStep

/**
 * 首次設定精靈（01 §4.1、§5.1；05 §9 精靈列）。
 *
 * 骨架固定：步驟指示、標題、可捲動內容、底部一顆主按鈕與一顆文字按鈕；
 * 每一步只換中間的內容，步驟切換用水平滑動（05 §8.2 精靈步驟 260ms）。
 *
 * @param onFinished 體檢步完成且狀態已標記完成後呼叫，只會觸發一次；帶上要去哪裡與主機 id
 *   （二-10：配對成功可以直接開控制器或串流，不是只能回首頁）。
 * @param onExit 歡迎頁按返回、或重新配對模式在起始步按返回時呼叫，由 NavHost 決定退到哪。
 * @param onNoConsole 帳號步選擇器底下的「我沒有 PlayStation 帳號或主機」（docs/38 B2）：
 *   離開精靈回首頁並打開「沒有主機」面板，由 NavHost 接線。
 */
@Composable
fun WizardScreen(
    onFinished: (destination: WizardFinish, hostId: String?) -> Unit,
    onExit: () -> Unit,
    onNoConsole: () -> Unit = onExit,
    viewModel: WizardViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val flow = state.flow
    val step = flow.step
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    val stepMillis = if (rememberAnimationsEnabled()) motion.stepMillis else 0

    /** 重新配對是從主機管理進來的，起始步返回等於離開精靈，不讓它退回改主機與帳號。 */
    val repairEntry = flow.repairHostId != null && step.ordinal <= WizardStep.CONSOLES.ordinal

    /** 直接從選主機步開始的（新增主機、有帳號時的設定主機）：沒經過歡迎頁與帳號步，返回就是離開。 */
    val consolesEntry = flow.entryAtConsoles && step == WizardStep.CONSOLES
    val canExit = step == WizardStep.WELCOME || repairEntry || consolesEntry

    /** 帳號步已經進到某一條路徑裡：返回要先回到三選一，不是整步退掉。 */
    val inAccountPath = step == WizardStep.ACCOUNT && state.account.path != null
    val pairingRunning = step == WizardStep.REGISTER && state.pairing.running
    /** 免 PIN 進行中：返回是「取消這一次註冊」，不是退回上一步（16 §5.4）。 */
    val psnRegisterRunning = step == WizardStep.REGISTER && state.register.running
    /** 從方式選擇點進的 PIN 表單：返回先回到二選一，不是整步退掉。 */
    val inPinForm = state.inPinFormFromPicker
    val showBack = (flow.canGoBack && !canExit) || inAccountPath || pairingRunning || psnRegisterRunning

    /*
     * 底部只留「語意和頂部返回不一樣」的那兩種（實機回饋 四-1、09 §4-2 已定案）：
     * 「選擇其他方式」是退出登入路徑、「取消配對」是中止進行中的請求，兩者都不是「上一步」。
     * PIN 表單的「換一種方式」同理，是回到註冊步裡的二選一。
     * 一般步驟的返回只留頂部那一顆，兩顆同字同行為正是回饋說的重複。
     */
    val showBottomBack = inAccountPath || pairingRunning || psnRegisterRunning || inPinForm

    LaunchedEffect(state.finished) {
        if (state.finished) onFinished(state.finishDestination, state.savedHostId)
    }

    /**
     * 返回一律走這裡：先退子狀態（登入路徑、進行中的配對），再退步驟，最後才離開精靈。
     * 內嵌登入頁自己還有一層 [BackHandler]，網頁能回退時會先被它接走。
     */
    val handleBack: () -> Unit = {
        when {
            inAccountPath -> viewModel.selectAccountPath(null)
            psnRegisterRunning -> viewModel.cancelPsnRegister()
            pairingRunning -> viewModel.cancelPairing()
            inPinForm -> viewModel.backToRegisterMethods()
            flow.canGoBack && !canExit -> viewModel.goBack()
            canExit -> onExit()
            step == WizardStep.CHECK -> viewModel.finish()
            else -> onExit()
        }
    }
    BackHandler(onBack = handleBack)

    // 起始步還沒決定（HostsRoutes.setupHost）：只鋪底色，不先畫歡迎頁再滑走
    if (state.entryPending) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .skyGradient()
                .gridTexture(),
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsetsWithIme()
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        if (step != WizardStep.WELCOME) {
            // 頂部固定一個返回入口：底部那顆文字按鈕不像返回，實機上找不到（回報）。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 體檢步已經配好、退不回上一步：這一格改成「回首頁」，否則只剩一顆灰掉的返回，
                // 畫面上找不到離開的路，只能靠系統返回鍵（實機回饋）
                val atCheck = step == WizardStep.CHECK && !showBack && !canExit
                TextActionButton(
                    text = stringResource(
                        if (atCheck) R.string.hosts_wizard_check_home else R.string.hosts_wizard_back,
                    ),
                    onClick = handleBack,
                    enabled = showBack || canExit || atCheck,
                )
                StepIndicator(
                    currentStep = step.indicator,
                    totalSteps = WizardStep.TOTAL_STEPS,
                )
            }
        }

        PageTitle(text = stringResource(titleOf(step)))

        AnimatedContent(
            targetState = step,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            transitionSpec = {
                val forward = targetState.ordinal >= initialState.ordinal
                val slide = tween<IntOffset>(stepMillis, easing = motion.standardEasing)
                val fade = tween<Float>(stepMillis, easing = motion.standardEasing)
                if (forward) {
                    (slideInHorizontally(slide) { it } + fadeIn(fade)) togetherWith
                        (slideOutHorizontally(slide) { -it } + fadeOut(fade))
                } else {
                    (slideInHorizontally(slide) { -it } + fadeIn(fade)) togetherWith
                        (slideOutHorizontally(slide) { it } + fadeOut(fade))
                }
            },
            label = "wizardStep",
        ) { target ->
            when (target) {
                WizardStep.WELCOME -> WelcomeStep()

                WizardStep.ACCOUNT -> AccountStep(
                    state = state.account,
                    actions = rememberAccountActions(viewModel),
                    // 帳號步卸載率高（19%）：沒有 PSN 帳號、手上也沒有主機的人在這裡只看得到兩種登入，
                    // 給一條離開的路，帶去首頁的「沒有主機」面板（docs/38 B2）。
                    // 只畫在選擇器上（還沒進任何路徑）；重新配對是從已有的主機進來的，不需要這條
                    pickerFooter = if (flow.repairHostId == null) {
                        {
                            TextActionButton(
                                text = stringResource(R.string.hosts_account_no_account_exit),
                                onClick = onNoConsole,
                            )
                        }
                    } else {
                        null
                    },
                )

                WizardStep.CONSOLES -> ConsolesStep(
                    flow = flow,
                    discovery = state.discovery,
                    account = state.selectedAccount,
                    canWake = state.canWake,
                    onPickCandidate = viewModel::pickCandidate,
                    onRescan = viewModel::rescanConsoles,
                    onToggleManual = viewModel::toggleManualAddress,
                    onManualAddressChange = viewModel::onManualAddressChange,
                    onUseManualAddress = viewModel::useManualAddressAndContinue,
                    onSelectGeneration = viewModel::selectGeneration,
                    onSelectFirmware = viewModel::selectFirmware,
                    onWake = viewModel::wakeSelectedHost,
                )

                WizardStep.REGISTER -> RegisterStep(
                    flow = flow,
                    register = state.register,
                    pairing = state.pairing,
                    choices = state.registerChoices,
                    onChoosePin = viewModel::choosePinMethod,
                    onChoosePsn = viewModel::choosePsnMethod,
                    onCancelPsn = viewModel::cancelPsnRegister,
                    onPinChange = viewModel::onPinChange,
                    onConsolePinChange = viewModel::onConsolePinChange,
                    onRetryPairing = viewModel::retryPairing,
                )

                WizardStep.CHECK -> CheckStep(
                    check = state.check,
                    paired = flow.paired,
                    registerMode = flow.registerMode,
                    onToggleRow = viewModel::toggleCheckRow,
                    canWake = state.canWake,
                    waking = state.discovery.waking,
                    onWake = viewModel::wakeSelectedHost,
                )
            }
        }

        val messageRes = state.discovery.messageRes
        // 體檢步的喚醒鈕（19 C2）與選主機步共用同一條回饋
        if ((step == WizardStep.CONSOLES || step == WizardStep.CHECK) && messageRes != null) {
            RpSnackbar(text = stringResource(messageRes))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = RemotePadDimens.sectionGap),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                showBottomBack -> TextActionButton(
                    text = stringResource(
                        when {
                            inAccountPath -> R.string.hosts_account_back_to_paths
                            psnRegisterRunning -> R.string.hosts_wizard_register_cancel
                            pairingRunning -> R.string.hosts_wizard_pair_cancel
                            else -> R.string.hosts_wizard_register_change_method
                        },
                    ),
                    onClick = handleBack,
                )
                // 首次進來的歡迎步給一顆跳過：沒主機也能先進首頁把 app 看一遍，
                // 之後再從首頁的設定入口回到這裡（01 §5.1）。重新配對是從主機管理
                // 進來的，那裡沒有「跳過」這回事，維持空位、用返回鍵離開。
                step == WizardStep.WELCOME && flow.repairHostId == null -> TextActionButton(
                    text = stringResource(R.string.hosts_wizard_skip),
                    onClick = onExit,
                )
                else -> Spacer(modifier = Modifier)
            }

            when (step) {
                // 免 PIN 進行中時右下角不給任何鈕：那一頁自己有進度與取消，
                // 多一顆「配對」只會讓人以為還要再按一次（實機回饋 二-2 的同一種重複）
                // 方式選擇與確認中也一樣：點卡片就是動作，右下角沒有東西可以按
                WizardStep.REGISTER if state.register.running || state.register.picking || state.register.checking ->
                    Spacer(modifier = Modifier)

                WizardStep.REGISTER -> PrimaryButton(
                    text = if (state.pairing.running) {
                        stringResource(R.string.hosts_wizard_pair_running)
                    } else {
                        stringResource(R.string.hosts_wizard_pair_action)
                    },
                    onClick = viewModel::startPairing,
                    enabled = flow.canStartPairing && !state.pairing.running,
                )

                // 配對完成後直接給兩個去處：使用者剛配好主機，下一步就是用它，
                // 不該只能回首頁再自己找一次（實機回饋 二-10）。回首頁在左上角與系統返回鍵。
                WizardStep.CHECK -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 兩顆各佔一半：德語／俄語這類長譯文才不會把按鈕擠出畫面
                    PrimaryButton(
                        text = stringResource(R.string.hosts_wizard_check_controller),
                        onClick = { viewModel.finish(WizardFinish.CONTROLLER) },
                        modifier = Modifier.weight(1f),
                        enabled = state.savedHostId != null,
                    )
                    SecondaryButton(
                        text = stringResource(R.string.hosts_wizard_check_stream),
                        onClick = { viewModel.finish(WizardFinish.STREAM) },
                        modifier = Modifier.weight(1f),
                        enabled = state.savedHostId != null,
                    )
                }

                // 已經進到帳號的某一條路徑裡時，右下角不再給 Next：那一頁自己有一顆
                // （挑帳號、開登入頁、查 Online ID），兩顆並存正是實機回饋 二-2 的重複。
                WizardStep.ACCOUNT if inAccountPath -> Spacer(modifier = Modifier)

                // 選主機步點卡片就直接走，手動位址也有自己的「使用這個位址」，右下角不給 Next：
                // 以前選中後還要再按一次，而且回到這一步會留著打勾，看起來像已經選好卻不動（實機回饋）
                WizardStep.CONSOLES -> Spacer(modifier = Modifier)

                else -> PrimaryButton(
                    text = stringResource(
                        if (step == WizardStep.WELCOME) {
                            R.string.hosts_wizard_welcome_action
                        } else {
                            R.string.hosts_wizard_next
                        },
                    ),
                    onClick = viewModel::goNext,
                    enabled = flow.canGoNext,
                )
            }
        }
    }
}

/** 各條路徑的回呼都轉給 ViewModel（01 §4.1 步 2、docs/16 §1.2）。 */
@Composable
private fun rememberAccountActions(viewModel: WizardViewModel): AccountActions =
    remember(viewModel) {
        AccountActions(
            onSelectPath = viewModel::selectAccountPath,
            onSelectGroup = viewModel::selectAccountGroup,
            onToggleAdvanced = viewModel::toggleAccountAdvanced,
            onCode = viewModel::submitCode,
            onPastedChange = viewModel::onPastedChange,
            onSubmitPasted = viewModel::submitPasted,
            onOnlineIdChange = viewModel::onOnlineIdChange,
            onSubmitOnlineId = viewModel::submitOnlineId,
            onAccountIdChange = viewModel::onAccountIdChange,
            onSubmitAccountId = viewModel::submitAccountId,
            onSelectExisting = viewModel::selectExistingAccount,
            onWebFailure = viewModel::onWebFailure,
            onRetryEmbedded = viewModel::retryEmbeddedLogin,
            onWebStage = viewModel::onWebStage,
        )
    }

@StringRes
private fun titleOf(step: WizardStep): Int = when (step) {
    WizardStep.WELCOME -> R.string.hosts_wizard_welcome_title
    WizardStep.ACCOUNT -> R.string.hosts_wizard_account_title
    WizardStep.CONSOLES -> R.string.hosts_wizard_consoles_title
    WizardStep.REGISTER -> R.string.hosts_wizard_register_title
    WizardStep.CHECK -> R.string.hosts_wizard_check_title
}
