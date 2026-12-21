package com.dylan.remotepad.feature.hosts.wizard.steps

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.ui.components.DoctorRow
import com.dylan.remotepad.core.ui.components.RpCheckState
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.wizard.CheckUiState
import com.dylan.remotepad.feature.hosts.wizard.RegisterMode
import com.dylan.remotepad.feature.hosts.wizard.VpnCheck
import com.dylan.remotepad.feature.hosts.wizard.WizardRules

/**
 * 步 4 精簡體檢（01 §4.1 第 5 步、§4.5 的四個本地項目）。
 * 綠燈直接進首頁，紅燈當場展開修法，不另外跳連線醫生。
 */
@Composable
fun CheckStep(
    check: CheckUiState,
    paired: Boolean,
    registerMode: RegisterMode,
    onToggleRow: (Int) -> Unit,
    modifier: Modifier = Modifier,
    canWake: Boolean = false,
    waking: Boolean = false,
    onWake: () -> Unit = {},
) {
    val rows = checkRows(check, paired)
    val failures = rows.count { it.state == RpCheckState.FAIL }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        StatusChip(
            text = when (failures) {
                0 -> stringResource(R.string.hosts_wizard_check_all_good)
                1 -> stringResource(R.string.hosts_wizard_check_issue_one)
                else -> stringResource(R.string.hosts_wizard_check_issues, failures)
            },
            status = if (failures == 0) RpStatus.READY else RpStatus.FAILED,
        )

        // 這台是怎麼加進來的（16 §5.5）。一行就夠，但它是使用者唯一看得到「免 PIN 真的
        // 成功了」的地方——兩條路的結果長得一模一樣，不講的話免 PIN 等於沒發生過。
        if (paired) {
            HintText(
                text = stringResource(
                    when (registerMode) {
                        RegisterMode.PSN -> R.string.hosts_wizard_check_via_psn
                        RegisterMode.PIN -> R.string.hosts_wizard_check_via_pin
                    },
                ),
            )
        }

        // 主機沒應答時最常見的原因不是網路，而是主機端的遠端遊玩沒開——這一項本地測不出來，
        // 所以用提示而不是 PASS/FAIL（實機回饋 二-12）
        if (check.consoleState != HostState.READY) {
            HintText(text = stringResource(R.string.hosts_wizard_remote_play_hint))
        }

        rows.forEachIndexed { position, row ->
            val index = position + 1
            val fixable = row.state != RpCheckState.PASS
            val fix = row.fixRes
            DoctorRow(
                index = index,
                title = stringResource(row.titleRes),
                description = stringResource(row.descriptionRes),
                state = row.state,
                expanded = check.expandedRow == index,
                onExpandedChange = if (fixable) {
                    { onToggleRow(index) }
                } else {
                    null
                },
                // 主機待機時直接在這一列叫醒它（19 C2）：以前修法叫人「回首頁喚醒」，
                // 但精靈還沒走完，首頁根本不是下一步。按鈕與回饋沿用選主機步那一顆。
                footer = if (row.wakeable && canWake) {
                    {
                        SecondaryButton(
                            text = stringResource(
                                if (waking) {
                                    R.string.hosts_wizard_discover_waking
                                } else {
                                    R.string.hosts_wizard_discover_wake
                                },
                            ),
                            onClick = onWake,
                            enabled = !waking,
                        )
                    }
                } else {
                    null
                },
                expandedContent = if (fixable && fix != null) {
                    { BodyText(text = stringResource(fix)) }
                } else {
                    null
                },
            )
        }
    }
}

/** 一列體檢結果：標題、目前狀態的說明、紅黃燈時的修法。 */
private data class CheckRow(
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
    @StringRes val fixRes: Int?,
    val state: RpCheckState,
    /** 主機待機那一列：可以直接在列上喚醒。 */
    val wakeable: Boolean = false,
)

private fun checkRows(check: CheckUiState, paired: Boolean): List<CheckRow> {
    val network = check.network
    val onLocalNetwork = network?.isLocal == true
    // 待機也算應答：探索封包回得來，就代表 VPN 沒把區網擋掉
    val vpnCheck = WizardRules.vpnCheckOf(network?.isVpn, consoleAnswered = check.consoleState != null)

    val consoleRow = when (check.consoleState) {
        HostState.READY -> CheckRow(
            titleRes = R.string.hosts_wizard_check_console_title,
            descriptionRes = R.string.hosts_wizard_check_console_pass,
            fixRes = null,
            state = RpCheckState.PASS,
        )

        HostState.STANDBY -> CheckRow(
            titleRes = R.string.hosts_wizard_check_console_title,
            descriptionRes = R.string.hosts_wizard_check_console_standby,
            fixRes = R.string.hosts_wizard_check_console_standby_fix,
            state = RpCheckState.FAIL,
            wakeable = true,
        )

        else -> CheckRow(
            titleRes = R.string.hosts_wizard_check_console_title,
            descriptionRes = R.string.hosts_wizard_check_console_pending,
            fixRes = R.string.hosts_wizard_check_console_pending_fix,
            state = RpCheckState.PENDING,
        )
    }

    return listOf(
        CheckRow(
            titleRes = R.string.hosts_wizard_check_network_title,
            descriptionRes = if (onLocalNetwork) {
                R.string.hosts_wizard_check_network_pass
            } else {
                R.string.hosts_wizard_check_network_fail
            },
            fixRes = R.string.hosts_wizard_check_network_fix,
            state = if (onLocalNetwork) RpCheckState.PASS else RpCheckState.FAIL,
        ),
        CheckRow(
            titleRes = R.string.hosts_wizard_check_vpn_title,
            descriptionRes = when (vpnCheck) {
                VpnCheck.CLEAR -> R.string.hosts_wizard_check_vpn_pass
                VpnCheck.TUNNEL -> R.string.hosts_wizard_check_vpn_tunnel
                VpnCheck.BLOCKED -> R.string.hosts_wizard_check_vpn_fail
            },
            fixRes = R.string.hosts_wizard_check_vpn_fix,
            state = if (vpnCheck == VpnCheck.BLOCKED) RpCheckState.FAIL else RpCheckState.PASS,
        ),
        consoleRow,
        CheckRow(
            titleRes = R.string.hosts_wizard_check_pairing_title,
            descriptionRes = if (paired) {
                R.string.hosts_wizard_check_pairing_pass
            } else {
                R.string.hosts_wizard_check_pairing_fail
            },
            fixRes = R.string.hosts_wizard_check_pairing_fix,
            state = if (paired) RpCheckState.PASS else RpCheckState.FAIL,
        ),
    )
}
