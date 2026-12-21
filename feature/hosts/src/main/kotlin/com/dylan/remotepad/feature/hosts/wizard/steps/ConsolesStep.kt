package com.dylan.remotepad.feature.hosts.wizard.steps

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.WarningBanner
import com.dylan.remotepad.core.ui.components.openVpnSettings
import com.dylan.remotepad.core.ui.components.openWifiSettings
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.ChoiceCard
import com.dylan.remotepad.feature.hosts.common.ErrorText
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.psn.HostCandidate
import com.dylan.remotepad.feature.hosts.psn.HostPresence
import com.dylan.remotepad.feature.hosts.wizard.ConsoleFirmware
import com.dylan.remotepad.feature.hosts.wizard.ConsoleGeneration
import com.dylan.remotepad.feature.hosts.wizard.DiscoveryUiState
import com.dylan.remotepad.feature.hosts.wizard.PsnListError
import com.dylan.remotepad.feature.hosts.wizard.RegisterChoices
import com.dylan.remotepad.feature.hosts.wizard.RegisterMode
import com.dylan.remotepad.feature.hosts.wizard.WizardFlowState
import com.dylan.remotepad.feature.hosts.wizard.WizardRules

/**
 * 步 2 選主機（16 §5.3）。
 *
 * 一份清單同時放兩種來源：區網探索到的，以及 PSN 帳號底下的。兩邊哪一邊先回就先畫，
 * 合併規則在 [com.dylan.remotepad.feature.hosts.psn.HostCandidates]。
 * 每張主機卡上直接放「配對碼」「免配對碼」按鈕，點下去就帶著方式進註冊步；兩種方式的差別
 * 在清單上方講一次，不必每張卡重複（實機回饋：點主機之後再選一次方式是多一步）。
 * 清單底部固定兩顆：「重新掃描」與「手動輸入 IP」（後者展開才有欄位，因為它是退路，
 * 不是主要動作）。
 */
@Composable
fun ConsolesStep(
    flow: WizardFlowState,
    discovery: DiscoveryUiState,
    account: StoredAccountSummary?,
    canWake: Boolean,
    onPickCandidate: (HostCandidate, RegisterMode) -> Unit,
    onRescan: () -> Unit,
    onToggleManual: () -> Unit,
    onManualAddressChange: (String) -> Unit,
    onUseManualAddress: () -> Unit,
    onSelectGeneration: (ConsoleGeneration) -> Unit,
    onSelectFirmware: (ConsoleFirmware) -> Unit,
    onWake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        // 掃描不到主機最常見的兩個原因，在掃描結果之前就講清楚，並給一鍵去處理。
        val network = discovery.network
        if (network != null && network.isVpn) {
            WarningBanner(
                text = stringResource(R.string.hosts_wizard_discover_vpn_warning),
                actionText = stringResource(R.string.hosts_wizard_discover_vpn_action),
                onAction = { openVpnSettings(context) },
            )
        }
        if (network != null && !network.isLocal) {
            WarningBanner(
                text = stringResource(R.string.hosts_wizard_discover_network_warning),
                actionText = stringResource(R.string.hosts_wizard_discover_network_action),
                onAction = { openWifiSettings(context) },
            )
        }

        if (discovery.scanning || discovery.psnLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(RemotePadDimens.iconCard),
                    color = RemotePadTheme.colors.primary,
                )
                BodyText(
                    text = stringResource(
                        if (discovery.scanning) {
                            R.string.hosts_wizard_discover_scanning
                        } else {
                            R.string.hosts_wizard_consoles_psn_loading
                        },
                    ),
                )
            }
        }

        // PSN 那一半的兩種失敗，下一步完全不同：一個要重新登入，一個只要等網路（10 §1.4）
        val psnError = discovery.psnError
        if (psnError != null) {
            WarningBanner(
                text = stringResource(
                    when (psnError) {
                        PsnListError.RELOGIN -> R.string.hosts_wizard_consoles_psn_relogin
                        PsnListError.UNREACHABLE -> R.string.hosts_wizard_consoles_psn_unreachable
                    },
                ),
                actionText = stringResource(R.string.hosts_wizard_consoles_rescan)
                    .takeIf { psnError == PsnListError.UNREACHABLE },
                onAction = onRescan.takeIf { psnError == PsnListError.UNREACHABLE },
            )
        }

        if (discovery.candidates.isEmpty()) {
            if (!discovery.scanning && !discovery.psnLoading) {
                EmptyState(
                    title = stringResource(R.string.hosts_wizard_discover_empty_title),
                    description = stringResource(R.string.hosts_wizard_consoles_empty_desc),
                )
            }
        } else {
            // 只有真的出現兩種選擇時才解釋；全是只能抄碼的主機，按鈕上的字已經夠了
            val offersBoth = discovery.candidates.any {
                val choices = WizardRules.registerChoicesFor(it, account, it.address)
                choices.psn && choices.pin
            }
            if (offersBoth) MethodNotes()
            SectionLabel(text = stringResource(R.string.hosts_wizard_consoles_found_label))
            discovery.candidates.forEach { candidate ->
                CandidateCard(
                    candidate = candidate,
                    selected = flow.candidate?.key == candidate.key,
                    account = account,
                    onPick = { method -> onPickCandidate(candidate, method) },
                )
            }
        }

        if (canWake) {
            SecondaryButton(
                text = if (discovery.waking) {
                    stringResource(R.string.hosts_wizard_discover_waking)
                } else {
                    stringResource(R.string.hosts_wizard_discover_wake)
                },
                onClick = onWake,
                enabled = !discovery.waking,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            SecondaryButton(
                text = stringResource(R.string.hosts_wizard_consoles_rescan),
                onClick = onRescan,
                enabled = !discovery.scanning,
                modifier = Modifier.weight(1f),
            )
            SecondaryButton(
                text = stringResource(R.string.hosts_wizard_consoles_manual),
                onClick = onToggleManual,
                modifier = Modifier.weight(1f),
            )
        }

        if (discovery.manualExpanded) {
            ManualAddressForm(
                flow = flow,
                discovery = discovery,
                onManualAddressChange = onManualAddressChange,
                onUseManualAddress = onUseManualAddress,
                onSelectGeneration = onSelectGeneration,
                onSelectFirmware = onSelectFirmware,
            )
        }
    }
}

/** 兩種設定方式的差別：要不要走到主機前、要等多久、主機要滿足什麼。 */
@Composable
private fun MethodNotes() {
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        MethodNote(
            title = stringResource(R.string.hosts_wizard_register_method_pin_title),
            description = stringResource(R.string.hosts_wizard_register_method_pin_desc),
        )
        MethodNote(
            title = stringResource(R.string.hosts_wizard_register_method_psn_title),
            description = stringResource(R.string.hosts_wizard_register_method_psn_desc),
        )
    }
}

@Composable
private fun MethodNote(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BodyText(text = title)
        HintText(text = description)
    }
}

/**
 * 一台候選主機。
 *
 * 副標把三件事講完：世代、在哪裡看得到、以及**這一列現在能不能用**。最後一件最重要——
 * 只在 PSN 清單上、手上又沒有 token 的那一台，免 PIN 與 PIN 兩條路都走不了，
 * 卡片要當場說清楚要做什麼（16 §5.4）。
 *
 * 能用的方式直接畫成卡內按鈕，卡片本身不可點。兩種都能用時建議的那顆用主色；
 * 按鈕位置固定（配對碼在前），建議只換顏色，免得同一台主機換個狀態按鈕就對調。
 */
@Composable
private fun CandidateCard(
    candidate: HostCandidate,
    selected: Boolean,
    account: StoredAccountSummary?,
    onPick: (RegisterMode) -> Unit,
) {
    val selectable = WizardRules.isCandidateSelectable(candidate, account)
    val choices = WizardRules.registerChoicesFor(candidate, account, candidate.address)
    val lines = buildList {
        add(stringResource(if (candidate.isPs5) R.string.hosts_wizard_console_gen5_title else R.string.hosts_wizard_console_gen4_title))
        candidate.discovered?.let { add(stringResource(hostStatusText(it.state))) }
        if (candidate.paired) add(stringResource(R.string.hosts_wizard_consoles_paired))
        if (candidate.psn != null && !candidate.canRegisterViaPsn) {
            add(stringResource(R.string.hosts_wizard_consoles_remote_off))
        }
        if (candidate.ambiguousName) add(stringResource(R.string.hosts_wizard_consoles_same_name))
        // 不能點的原因只在「沒登入」時才是登入：帳號清單上 Remote Play 關閉的那台，上面那行已經講了
        if (!selectable && account?.remoteReady != true) {
            add(stringResource(R.string.hosts_wizard_consoles_needs_account))
        }
    }
    ChoiceCard(
        title = candidate.name,
        description = lines.joinToString(SUBTITLE_SEPARATOR),
        selected = selected,
        tagText = stringResource(presenceLabel(candidate.presence)),
        enabled = selectable,
        actions = if (selectable) {
            { MethodButtons(choices = choices, onPick = onPick) }
        } else {
            null
        },
    )
}

/** 卡內的方式按鈕：兩顆各佔一半（德語／俄語長譯文會換行，不會被擠出卡片）。 */
@Composable
private fun MethodButtons(choices: RegisterChoices, onPick: (RegisterMode) -> Unit) {
    val methods = buildList {
        if (choices.pin) add(RegisterMode.PIN)
        if (choices.psn) add(RegisterMode.PSN)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        methods.forEach { method ->
            val text = stringResource(
                when (method) {
                    RegisterMode.PIN -> R.string.hosts_wizard_register_method_pin_title
                    RegisterMode.PSN -> R.string.hosts_wizard_register_method_psn_title
                },
            )
            // 只有一種方式時那顆就是主要動作；兩種時主色給建議的那顆
            val primary = methods.size == 1 || choices.recommended == method
            val buttonModifier = Modifier.weight(1f)
            if (primary) {
                PrimaryButton(text = text, onClick = { onPick(method) }, modifier = buttonModifier)
            } else {
                SecondaryButton(text = text, onClick = { onPick(method) }, modifier = buttonModifier)
            }
        }
    }
}

/** 手動輸入 IP：位址加世代（第四代還要韌體區間）——這條分支沒有候選主機可以帶世代。 */
@Composable
private fun ManualAddressForm(
    flow: WizardFlowState,
    discovery: DiscoveryUiState,
    onManualAddressChange: (String) -> Unit,
    onUseManualAddress: () -> Unit,
    onSelectGeneration: (ConsoleGeneration) -> Unit,
    onSelectFirmware: (ConsoleFirmware) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap)) {
        SectionLabel(text = stringResource(R.string.hosts_wizard_discover_manual_label))
        RpTextField(
            value = discovery.manualAddress,
            onValueChange = onManualAddressChange,
            label = stringResource(R.string.hosts_wizard_discover_manual_field),
            placeholder = stringResource(R.string.hosts_wizard_discover_manual_hint),
            isError = discovery.manualError,
            errorText = stringResource(R.string.hosts_wizard_discover_manual_error),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )

        SectionLabel(text = stringResource(R.string.hosts_wizard_console_title))
        HintText(text = stringResource(R.string.hosts_wizard_consoles_manual_generation_hint))
        ChoiceCard(
            title = stringResource(R.string.hosts_wizard_console_gen5_title),
            description = stringResource(R.string.hosts_wizard_console_gen5_desc),
            selected = flow.generation == ConsoleGeneration.GEN5,
            onClick = { onSelectGeneration(ConsoleGeneration.GEN5) },
        )
        ChoiceCard(
            title = stringResource(R.string.hosts_wizard_console_gen4_title),
            description = stringResource(R.string.hosts_wizard_console_gen4_desc),
            selected = flow.generation == ConsoleGeneration.GEN4,
            onClick = { onSelectGeneration(ConsoleGeneration.GEN4) },
        )
        if (flow.generation == ConsoleGeneration.GEN4) {
            SectionLabel(text = stringResource(R.string.hosts_wizard_console_firmware_label))
            HintText(text = stringResource(R.string.hosts_wizard_console_firmware_hint))
            ChoiceCard(
                title = stringResource(R.string.hosts_wizard_console_firmware_modern_title),
                description = stringResource(R.string.hosts_wizard_console_firmware_modern_desc),
                selected = flow.firmware == ConsoleFirmware.MODERN,
                onClick = { onSelectFirmware(ConsoleFirmware.MODERN) },
            )
            ChoiceCard(
                title = stringResource(R.string.hosts_wizard_console_firmware_legacy_title),
                description = stringResource(R.string.hosts_wizard_console_firmware_legacy_desc),
                selected = flow.firmware == ConsoleFirmware.LEGACY,
                onClick = { onSelectFirmware(ConsoleFirmware.LEGACY) },
            )
            ChoiceCard(
                title = stringResource(R.string.hosts_wizard_console_firmware_ancient_title),
                description = stringResource(R.string.hosts_wizard_console_firmware_ancient_desc),
                selected = flow.firmware == ConsoleFirmware.ANCIENT,
                onClick = { onSelectFirmware(ConsoleFirmware.ANCIENT) },
            )
        }

        val addressValid = WizardRules.isAddressValid(discovery.manualAddress)
        val targetKnown = WizardRules.targetOf(flow.generation, flow.firmware) != null
        if (addressValid && !targetKnown) {
            ErrorText(text = stringResource(R.string.hosts_wizard_consoles_manual_needs_generation))
        }
        SecondaryButton(
            text = stringResource(R.string.hosts_wizard_discover_manual_action),
            onClick = onUseManualAddress,
            enabled = addressValid && targetKnown,
        )
    }
}

@StringRes
private fun presenceLabel(presence: HostPresence): Int = when (presence) {
    HostPresence.BOTH -> R.string.hosts_wizard_consoles_presence_both
    HostPresence.LAN -> R.string.hosts_wizard_consoles_presence_lan
    HostPresence.PSN_ONLY -> R.string.hosts_wizard_consoles_presence_psn
}

@StringRes
private fun hostStatusText(state: HostState): Int = when (state) {
    HostState.READY -> R.string.hosts_wizard_host_ready
    HostState.STANDBY -> R.string.hosts_wizard_host_standby
    HostState.UNKNOWN -> R.string.hosts_wizard_host_unknown
}

/** 副標是幾個短句拼起來的，不翻譯這個分隔符。 */
private const val SUBTITLE_SEPARATOR = " · "
