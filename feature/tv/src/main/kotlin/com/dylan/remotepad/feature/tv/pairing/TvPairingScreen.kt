package com.dylan.remotepad.feature.tv.pairing

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.WarningBanner
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.ErrorText
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.common.MonoBlock
import com.dylan.remotepad.feature.hosts.common.maskedAccountId
import com.dylan.remotepad.feature.hosts.wizard.ConsoleFirmware
import com.dylan.remotepad.feature.hosts.wizard.ConsoleGeneration
import com.dylan.remotepad.feature.hosts.wizard.WizardFlowState
import com.dylan.remotepad.feature.hosts.wizard.WizardRules
import com.dylan.remotepad.feature.hosts.wizard.WizardStep
import com.dylan.remotepad.feature.hosts.wizard.WizardUiState
import com.dylan.remotepad.feature.hosts.wizard.WizardViewModel
import com.dylan.remotepad.feature.tv.R
import com.dylan.remotepad.feature.tv.ui.TvButton
import com.dylan.remotepad.feature.tv.ui.TvFocusSurface
import com.dylan.remotepad.feature.tv.ui.TvPage
import com.dylan.remotepad.feature.hosts.R as HostsR

/**
 * TV 配對頁（M3b 批次 8，docs/11 D3）。
 *
 * 沿用手機精靈的 [WizardViewModel]：探索、喚醒、查詢、配對、寫入主機與帳號都是同一組動作，
 * 這裡只換成遙控器操作得了的畫面。和手機的差別：
 * - 沒有歡迎頁與精簡體檢，配對寫入後直接呼叫 [onPaired]。
 * - 帳號步不做網頁登入（TV 沒有 Custom Tabs，WebView 在遙控器上不能用），改成輸入 Account ID；
 *   Online ID 查詢仍只開放給 [WizardRules.allowsOnlineId] 允許的主機。手機精靈目前不擋（帳號步在選主機前），
 *   這條限制是否該放寬待 PS5 實測（docs/19 暫緩）。
 * - 配對碼用自繪的 D-Pad 數字盤輸入，遙控器有數字鍵時也能直接按。
 *
 * 每一步進入時把焦點放在該步第一個要操作的元件；返回鍵回上一步，第一步返回呼叫 [onBack]。
 */
@Composable
fun TvPairingScreen(onPaired: (hostId: String) -> Unit, onBack: () -> Unit) {
    val viewModel: WizardViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val flow = state.flow
    val step = flow.step
    val currentOnPaired by rememberUpdatedState(onPaired)

    // 配對成功時 ViewModel 已經寫入主機並前進到體檢步；TV 不做體檢，標記精靈完成後就交出主機 id
    val savedHostId = state.savedHostId
    LaunchedEffect(flow.paired, savedHostId) {
        if (flow.paired && savedHostId != null && !viewModel.uiState.value.finished) {
            viewModel.finish()
        }
    }
    var delivered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.finished, savedHostId) {
        if (state.finished && savedHostId != null && !delivered) {
            delivered = true
            currentOnPaired(savedHostId)
        }
    }

    BackHandler {
        when (TvPairingRules.backAction(step, state.pairing.running, state.account.busy)) {
            TvBackAction.EXIT -> onBack()
            TvBackAction.PREVIOUS_STEP -> viewModel.goBack()
            TvBackAction.CANCEL_PAIRING -> viewModel.cancelPairing()
            TvBackAction.IGNORE -> Unit
        }
    }

    TvPage(
        title = stringResource(titleOf(step)),
        subtitle = stringResource(
            R.string.tv_pairing_step_progress,
            TvPairingRules.progressOf(step),
            TvPairingRules.TOTAL_STEPS,
        ),
    ) {
        when (step) {
            // 手機的精靈自 docs/16 §5.1 起沒有獨立的主機類型步，TV 仍然需要它：
            // 這一頁不畫合併後的候選清單，世代沒有別的地方問得到。畫在 WELCOME 這一格上，
            // TV 本來就沒有歡迎頁（見 TvPairingRules.progressOf）。
            WizardStep.WELCOME -> ConsoleTypeStep(flow = flow, viewModel = viewModel)
            WizardStep.ACCOUNT -> AccountStep(state = state, viewModel = viewModel)
            WizardStep.CONSOLES -> DiscoverStep(state = state, viewModel = viewModel)
            WizardStep.REGISTER -> PairStep(state = state, viewModel = viewModel)
            WizardStep.CHECK -> SavingStep()
        }
    }
}

// ---- 步 1 主機類型 ------------------------------------------------------

@Composable
private fun ConsoleTypeStep(flow: WizardFlowState, viewModel: WizardViewModel) {
    val firstFocus = remember { FocusRequester() }
    val firmwareFocus = remember { FocusRequester() }
    var firmwareFocusTick by remember { mutableIntStateOf(0) }
    FocusOnEnter(firstFocus)
    LaunchedEffect(firmwareFocusTick) {
        if (firmwareFocusTick > 0) firmwareFocus.requestFocusNextFrame()
    }

    // TvPage 的內容區高度固定、不捲動；720p 盒子或長譯文放不下時由各步自己捲，焦點移動會帶著捲到可見處
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
        ) {
            TvChoiceCard(
                title = stringResource(HostsR.string.hosts_wizard_console_gen5_title),
                description = stringResource(HostsR.string.hosts_wizard_console_gen5_desc),
                selected = flow.generation == ConsoleGeneration.GEN5,
                onClick = {
                    viewModel.selectGeneration(ConsoleGeneration.GEN5)
                    advanceWhenConsoleChosen(viewModel)
                },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(firstFocus),
            )
            TvChoiceCard(
                title = stringResource(HostsR.string.hosts_wizard_console_gen4_title),
                description = stringResource(HostsR.string.hosts_wizard_console_gen4_desc),
                selected = flow.generation == ConsoleGeneration.GEN4,
                onClick = {
                    // 已經是第四代時不再呼叫 selectGeneration：上一輪選過的韌體區間還在，
                    // 會被當成「選完」直接跳到下一步，使用者就改不了韌體區間
                    if (flow.generation != ConsoleGeneration.GEN4) {
                        viewModel.selectGeneration(ConsoleGeneration.GEN4)
                    }
                    firmwareFocusTick++
                },
                modifier = Modifier.weight(1f),
            )
        }

        if (flow.generation == ConsoleGeneration.GEN4) {
            SectionLabel(text = stringResource(HostsR.string.hosts_wizard_console_firmware_label))
            HintText(text = stringResource(HostsR.string.hosts_wizard_console_firmware_hint))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
            ) {
                TvChoiceCard(
                    title = stringResource(HostsR.string.hosts_wizard_console_firmware_modern_title),
                    description = stringResource(HostsR.string.hosts_wizard_console_firmware_modern_desc),
                    selected = flow.firmware == ConsoleFirmware.MODERN,
                    onClick = {
                        viewModel.selectFirmware(ConsoleFirmware.MODERN)
                        advanceWhenConsoleChosen(viewModel)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(firmwareFocus),
                )
                TvChoiceCard(
                    title = stringResource(HostsR.string.hosts_wizard_console_firmware_legacy_title),
                    description = stringResource(HostsR.string.hosts_wizard_console_firmware_legacy_desc),
                    selected = flow.firmware == ConsoleFirmware.LEGACY,
                    onClick = {
                        viewModel.selectFirmware(ConsoleFirmware.LEGACY)
                        advanceWhenConsoleChosen(viewModel)
                    },
                    modifier = Modifier.weight(1f),
                )
                TvChoiceCard(
                    title = stringResource(HostsR.string.hosts_wizard_console_firmware_ancient_title),
                    description = stringResource(HostsR.string.hosts_wizard_console_firmware_ancient_desc),
                    selected = flow.firmware == ConsoleFirmware.ANCIENT,
                    onClick = {
                        viewModel.selectFirmware(ConsoleFirmware.ANCIENT)
                        advanceWhenConsoleChosen(viewModel)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 世代（第四代還要加上韌體區間）選完就直接前進（實機回饋 二-7）。
 *
 * 這一段以前在 `WizardRules.shouldAdvanceAfterConsoleChoice` 裡。docs/16 §5.1 把手機的
 * 主機類型步拿掉之後，手機唯一還會選世代的地方是「手動輸入 IP」的展開區，而那裡選完世代
 * 還要填位址，自動前進是錯的——所以規則搬到唯一還需要它的 TV 這一頁。
 */
private fun advanceWhenConsoleChosen(viewModel: WizardViewModel) {
    if (viewModel.uiState.value.flow.target != null) viewModel.goNext()
}

// ---- 步 2 帳號 ----------------------------------------------------------

@Composable
private fun AccountStep(state: WizardUiState, viewModel: WizardViewModel) {
    val account = state.account
    val allowsOnlineId = state.flow.allowsOnlineId
    // 查詢服務整個關掉時（Remote Config `online_id_lookup_enabled`，27 A2）這張卡不畫，和手機一致
    val onlineIdOffered = account.onlineIdLookupEnabled
    var chosen by rememberSaveable { mutableStateOf(TvAccountMethod.ACCOUNT_ID) }
    val method = TvPairingRules.effectiveAccountMethod(chosen, allowsOnlineId && onlineIdOffered)
    var accountIdText by rememberSaveable { mutableStateOf("") }
    var formatError by rememberSaveable { mutableStateOf(false) }

    val fieldFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    // 選項預設已經選好，要做的事是打字：焦點直接給輸入框（按確認才叫出鍵盤）
    FocusOnEnter(fieldFocus, key = method)
    LaunchedEffect(account.errorRes, method) {
        // 查詢失敗時輸入框內容多半沒錯（網路、服務），焦點給「再試一次」
        if (account.errorRes != null && method == TvAccountMethod.ONLINE_ID) retryFocus.requestFocusNextFrame()
    }

    val selectMethod: (TvAccountMethod) -> Unit = { next ->
        chosen = next
        formatError = false
        // 換選項時清掉上一條路徑留下的錯誤
        viewModel.selectAccountPath(null)
    }
    val submitAccountId: () -> Unit = {
        if (WizardRules.isAccountIdValid(accountIdText)) {
            formatError = false
            viewModel.submitAccountId(accountIdText)
        } else {
            formatError = true
        }
    }
    val submitOnlineId: () -> Unit = { viewModel.submitOnlineId() }
    val useSaved: (String) -> Unit = { accountId ->
        viewModel.selectExistingAccount(accountId)
        if (viewModel.uiState.value.flow.step == WizardStep.ACCOUNT) {
            // 過期帳號在手機上會被導去重新登入；TV 沒有登入頁，而本機配對只需要 Account ID，照樣往下走
            viewModel.selectAccountPath(null)
            viewModel.goNext()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            TvChoiceCard(
                title = stringResource(R.string.tv_pairing_method_account_id_title),
                description = stringResource(R.string.tv_pairing_method_account_id_desc),
                selected = method == TvAccountMethod.ACCOUNT_ID,
                onClick = { selectMethod(TvAccountMethod.ACCOUNT_ID) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (onlineIdOffered) {
                TvChoiceCard(
                    title = stringResource(HostsR.string.hosts_account_path_online_id_title),
                    description = stringResource(HostsR.string.hosts_account_online_id_limit),
                    selected = method == TvAccountMethod.ONLINE_ID,
                    enabled = allowsOnlineId,
                    onClick = { selectMethod(TvAccountMethod.ONLINE_ID) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!allowsOnlineId) {
                    HintText(text = stringResource(HostsR.string.hosts_wizard_account_online_id_blocked))
                }
            }

            if (account.accounts.isNotEmpty()) {
                SectionLabel(text = stringResource(HostsR.string.hosts_account_existing))
                account.accounts.take(MAX_SAVED_ACCOUNTS).forEach { saved ->
                    val masked = maskedAccountId(saved.accountId)
                    TvChoiceCard(
                        title = saved.onlineId.ifBlank { masked },
                        description = masked,
                        selected = saved.accountId == account.selectedAccountId,
                        onClick = { useSaved(saved.accountId) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(WIDE_COLUMN_WEIGHT),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
        ) {
            when (method) {
                TvAccountMethod.ACCOUNT_ID -> {
                    BodyText(text = stringResource(R.string.tv_pairing_account_id_where))
                    TvTextField(
                        value = accountIdText,
                        onValueChange = {
                            accountIdText = it
                            formatError = false
                        },
                        label = stringResource(HostsR.string.hosts_accounts_account_id_label),
                        placeholder = stringResource(R.string.tv_pairing_account_id_placeholder),
                        isError = formatError,
                        errorText = stringResource(HostsR.string.hosts_account_error_account_id_format),
                        keyboardType = KeyboardType.Ascii,
                        onDone = submitAccountId,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(fieldFocus),
                    )
                }

                TvAccountMethod.ONLINE_ID -> {
                    BodyText(text = stringResource(HostsR.string.hosts_account_online_id_steps))
                    TvTextField(
                        value = account.onlineId,
                        onValueChange = viewModel::onOnlineIdChange,
                        label = stringResource(HostsR.string.hosts_account_online_id_label),
                        keyboardType = KeyboardType.Ascii,
                        onDone = submitOnlineId,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(fieldFocus),
                    )
                }
            }

            if (account.busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(RemotePadDimens.iconCard),
                    color = RemotePadTheme.colors.primary,
                )
            }
            // 手機的「查詢沒回應，請改用登入 PSN」在 TV 上沒有下一步（這裡沒有登入頁），換回通用的服務錯誤
            val errorRes = account.errorRes?.let {
                if (it == HostsR.string.hosts_account_error_online_id_service) {
                    HostsR.string.hosts_account_error_service
                } else {
                    it
                }
            }
            if (errorRes != null) {
                ErrorText(text = stringResource(errorRes))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                val currentText = if (method == TvAccountMethod.ACCOUNT_ID) accountIdText else account.onlineId
                TvButton(
                    text = stringResource(HostsR.string.hosts_wizard_next),
                    onClick = if (method == TvAccountMethod.ACCOUNT_ID) submitAccountId else submitOnlineId,
                    enabled = !account.busy && currentText.isNotBlank(),
                    primary = true,
                )
                if (method == TvAccountMethod.ONLINE_ID && errorRes != null) {
                    TvButton(
                        text = stringResource(HostsR.string.hosts_wizard_pair_retry),
                        onClick = submitOnlineId,
                        enabled = !account.busy,
                        modifier = Modifier.focusRequester(retryFocus),
                    )
                }
            }
        }
    }
}

// ---- 步 3 找主機 --------------------------------------------------------

@Composable
private fun DiscoverStep(state: WizardUiState, viewModel: WizardViewModel) {
    val discovery = state.discovery
    val flow = state.flow
    val hasHosts = discovery.hosts.isNotEmpty()

    val manualFocus = remember { FocusRequester() }
    val firstHostFocus = remember { FocusRequester() }
    // 進來時清單通常還是空的，焦點先給手動輸入；清單第一次出現、而使用者還沒開始打字時，
    // 移到第一台主機一次就好，之後不再搶焦點
    var movedToHosts by remember { mutableStateOf(false) }
    FocusOnEnter(manualFocus)
    LaunchedEffect(hasHosts) {
        if (hasHosts && !movedToHosts && viewModel.uiState.value.discovery.manualAddress.isBlank()) {
            movedToHosts = true
            firstHostFocus.requestFocusNextFrame()
        }
    }

    val useManualAddress: () -> Unit = {
        viewModel.useManualAddress()
        val after = viewModel.uiState.value
        // 位址格式正確就直接前進，少按一次「下一步」
        if (!after.discovery.manualError && after.flow.address == after.discovery.manualAddress.trim()) {
            viewModel.goNext()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        val network = discovery.network
        if (network != null && network.isVpn) {
            WarningBanner(text = stringResource(HostsR.string.hosts_wizard_discover_vpn_warning))
        }
        if (network != null && !network.isLocal) {
            WarningBanner(text = stringResource(R.string.tv_pairing_discover_network_warning))
        }

        if (discovery.scanning) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(RemotePadDimens.iconCard),
                    color = RemotePadTheme.colors.primary,
                )
                BodyText(text = stringResource(HostsR.string.hosts_wizard_discover_scanning))
            }
        }

        if (hasHosts) {
            SectionLabel(text = stringResource(HostsR.string.hosts_wizard_discover_found_label))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                itemsIndexed(discovery.hosts, key = { _, host -> host.address }) { index, host ->
                    HostCard(
                        host = host,
                        selected = flow.address == host.address,
                        onClick = {
                            viewModel.selectDiscoveredHost(host)
                            if (TvPairingRules.advanceOnHostClick(host.state)) viewModel.goNext()
                        },
                        modifier = if (index == 0) Modifier.focusRequester(firstHostFocus) else Modifier,
                    )
                }
            }
        } else {
            EmptyState(
                title = stringResource(HostsR.string.hosts_wizard_discover_empty_title),
                description = stringResource(R.string.tv_pairing_discover_empty_desc),
            )
        }

        SectionLabel(text = stringResource(HostsR.string.hosts_wizard_discover_manual_label))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvTextField(
                value = discovery.manualAddress,
                onValueChange = viewModel::onManualAddressChange,
                label = stringResource(HostsR.string.hosts_wizard_discover_manual_field),
                placeholder = stringResource(HostsR.string.hosts_wizard_discover_manual_hint),
                isError = discovery.manualError,
                errorText = stringResource(HostsR.string.hosts_wizard_discover_manual_error),
                // TV 輸入法的純數字鍵盤常常沒有小數點，改用網址鍵盤：數字與「.」都在第一層
                keyboardType = KeyboardType.Uri,
                onDone = useManualAddress,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(manualFocus),
            )
            TvButton(
                text = stringResource(HostsR.string.hosts_wizard_discover_manual_action),
                onClick = useManualAddress,
                enabled = discovery.manualAddress.isNotBlank(),
            )
        }

        val messageRes = discovery.messageRes
        if (messageRes != null) {
            HintText(text = stringResource(messageRes))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
            TvButton(
                text = stringResource(HostsR.string.hosts_wizard_next),
                onClick = viewModel::goNext,
                enabled = flow.canGoNext,
                primary = true,
            )
            // 喚醒要用配對時拿到的金鑰，只有配對過的主機才有這顆（01 §4.1）
            if (state.canWake) {
                TvButton(
                    text = stringResource(
                        if (discovery.waking) {
                            HostsR.string.hosts_wizard_discover_waking
                        } else {
                            HostsR.string.hosts_wizard_discover_wake
                        },
                    ),
                    onClick = viewModel::wakeSelectedHost,
                    enabled = !discovery.waking,
                )
            }
        }
    }
}

@Composable
private fun HostCard(
    host: DiscoveredHost,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    TvFocusSurface(
        onClick = onClick,
        modifier = modifier.width(HOST_CARD_WIDTH),
        selected = selected,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base),
        ) {
            Text(
                text = host.name.ifBlank { host.address },
                style = RemotePadTheme.type.titleSmall.localized(),
                color = if (selected) colors.primaryBright else colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = host.address,
                style = RemotePadTheme.type.mono,
                color = colors.textSecondary,
            )
            Text(
                text = stringResource(hostStatusText(host.state)),
                style = RemotePadTheme.type.label.localized(),
                color = hostStatusColor(host.state),
            )
        }
    }
}

@Composable
private fun hostStatusColor(state: HostState): Color {
    val colors = RemotePadTheme.colors
    return when (state) {
        HostState.READY -> colors.ready
        HostState.STANDBY -> colors.textSecondary
        HostState.UNKNOWN -> colors.error
    }
}

@StringRes
private fun hostStatusText(state: HostState): Int = when (state) {
    HostState.READY -> HostsR.string.hosts_wizard_host_ready
    HostState.STANDBY -> HostsR.string.hosts_wizard_host_standby
    HostState.UNKNOWN -> HostsR.string.hosts_wizard_host_unknown
}

// ---- 步 4 配對 ----------------------------------------------------------

@Composable
private fun PairStep(state: WizardUiState, viewModel: WizardViewModel) {
    val flow = state.flow
    val pairing = state.pairing
    val colors = RemotePadTheme.colors
    var target by rememberSaveable { mutableStateOf(TvPinTarget.PAIRING_CODE) }
    val inputEnabled = !pairing.running

    val padFocus = remember { FocusRequester() }
    val pairFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    var padFocusTick by remember { mutableIntStateOf(0) }
    var pairFocusTick by remember { mutableIntStateOf(0) }

    FocusOnEnter(padFocus, key = padFocusTick)
    LaunchedEffect(pairFocusTick) {
        if (pairFocusTick > 0) pairFocus.requestFocusNextFrame()
    }
    val showRetry = flow.countdownExpired || pairing.errorRes != null
    LaunchedEffect(pairing.running, showRetry) {
        // 按下配對後數字盤與配對鍵都會停用，焦點若不移走就落空，遙控器上看起來像卡死
        when {
            pairing.running -> cancelFocus.requestFocusNextFrame()
            showRetry -> retryFocus.requestFocusNextFrame()
        }
    }

    val press: (TvPadKey) -> Unit = { key ->
        if (!viewModel.uiState.value.pairing.running) {
            // 連按時畫面還沒重組，讀 ViewModel 的最新值才不會吃掉按鍵
            val latest = viewModel.uiState.value.flow
            val before = if (target == TvPinTarget.PAIRING_CODE) latest.pin else latest.consolePin
            val after = TvPairingRules.applyKey(before, key, target)
            if (target == TvPinTarget.PAIRING_CODE) {
                viewModel.onPinChange(after)
            } else {
                viewModel.onConsolePinChange(after)
            }
            if (TvPairingRules.shouldFocusPairAction(target, before, after)) pairFocusTick++
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = event.key.nativeKeyCode
                val digit = TvPairingRules.digitForKeyCode(code)
                when {
                    digit != null -> {
                        press(TvPadKey.Digit(digit))
                        true
                    }
                    TvPairingRules.isDeleteKeyCode(code) -> {
                        press(TvPadKey.Delete)
                        true
                    }
                    else -> false
                }
            },
        horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP),
    ) {
        Column(
            modifier = Modifier.weight(WIDE_COLUMN_WEIGHT),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            BodyText(text = stringResource(HostsR.string.hosts_wizard_pair_intro))
            MonoBlock(
                text = stringResource(
                    if (flow.generation == ConsoleGeneration.GEN4) {
                        HostsR.string.hosts_wizard_pair_path_gen4
                    } else {
                        HostsR.string.hosts_wizard_pair_path_gen5
                    },
                ),
            )
            HintText(text = stringResource(HostsR.string.hosts_wizard_pair_hint))
            HintText(text = stringResource(HostsR.string.hosts_wizard_remote_play_hint))
            HintText(text = stringResource(R.string.tv_pairing_code_input_hint))
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            TvCodeSlot(
                label = stringResource(HostsR.string.hosts_wizard_pair_code_label),
                value = TvPairingRules.pairingCodeDisplay(flow.pin),
                active = target == TvPinTarget.PAIRING_CODE,
                enabled = inputEnabled,
                onClick = { target = TvPinTarget.PAIRING_CODE },
            )
            TvCodeSlot(
                label = stringResource(HostsR.string.hosts_wizard_pair_console_pin_label),
                value = TvPairingRules.passcodeDisplay(flow.consolePin),
                active = target == TvPinTarget.CONSOLE_PASSCODE,
                enabled = inputEnabled,
                onClick = { target = TvPinTarget.CONSOLE_PASSCODE },
            )
            HintText(text = stringResource(HostsR.string.hosts_wizard_pair_console_pin_desc))

            if (flow.countdownStarted) {
                SectionLabel(text = stringResource(HostsR.string.hosts_wizard_pair_countdown_label))
                Text(
                    text = TvPairingRules.formatCountdown(flow.secondsLeft),
                    style = RemotePadTheme.type.number,
                    color = if (flow.countdownExpired) colors.error else colors.primaryBright,
                )
            }
            if (flow.countdownExpired) {
                ErrorText(text = stringResource(HostsR.string.hosts_wizard_pair_expired))
            }
            val errorRes = pairing.errorRes
            if (errorRes != null) {
                ErrorText(text = stringResource(errorRes))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                TvButton(
                    text = stringResource(
                        if (pairing.running) {
                            HostsR.string.hosts_wizard_pair_running
                        } else {
                            HostsR.string.hosts_wizard_pair_action
                        },
                    ),
                    onClick = viewModel::startPairing,
                    enabled = flow.canStartPairing && !pairing.running,
                    primary = true,
                    modifier = Modifier.focusRequester(pairFocus),
                )
                if (pairing.running) {
                    TvButton(
                        text = stringResource(HostsR.string.hosts_wizard_pair_cancel),
                        onClick = viewModel::cancelPairing,
                        modifier = Modifier.focusRequester(cancelFocus),
                    )
                } else if (showRetry) {
                    TvButton(
                        text = stringResource(HostsR.string.hosts_wizard_pair_retry),
                        onClick = {
                            // 重試會清掉配對碼，數字盤從配對碼那一格重新開始
                            viewModel.retryPairing()
                            target = TvPinTarget.PAIRING_CODE
                            padFocusTick++
                        },
                        modifier = Modifier.focusRequester(retryFocus),
                    )
                }
            }
        }

        TvDigitPad(
            onKey = press,
            firstKeyFocus = padFocus,
            enabled = inputEnabled,
        )
    }
}

/** 配對成功到交出主機 id 之間的一瞬間（寫入精靈完成狀態）。 */
@Composable
private fun SavingStep() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(RemotePadDimens.iconCard),
            color = RemotePadTheme.colors.primary,
        )
        BodyText(text = stringResource(R.string.tv_pairing_saving))
    }
}

@StringRes
private fun titleOf(step: WizardStep): Int = when (step) {
    WizardStep.WELCOME -> HostsR.string.hosts_wizard_console_title
    WizardStep.ACCOUNT -> HostsR.string.hosts_wizard_account_title
    WizardStep.CONSOLES -> HostsR.string.hosts_wizard_discover_title
    WizardStep.REGISTER, WizardStep.CHECK -> HostsR.string.hosts_wizard_pair_title
}

/** TV 寬螢幕左右兩欄的間距。 */
private val COLUMN_GAP = 28.dp

/** 放說明文或輸入框的那一欄比較寬。 */
private const val WIDE_COLUMN_WEIGHT = 1.4f

/** 主機卡片寬度：一排放得下三到四台。 */
private val HOST_CARD_WIDTH = 240.dp

/** 帳號步最多列幾個已存帳號；再多就超出電視一屏，TV 上實際很少超過一個。 */
private const val MAX_SAVED_ACCOUNTS = 3
