package com.dylan.remotepad.feature.hosts.manage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.common.maskedAccountId
import java.text.DateFormat
import java.util.Date

/**
 * 主機詳情（01 §4.6、05 §9 主機管理列：詳情頁分區 label 小標 + 設定列）。
 *
 * @param onRepair 帶著 hostId 進精靈重新配對（`HostsRoutes.repair(hostId)`）。
 * @param onDeleted 主機已刪除，呼叫端要退回清單。
 */
@Composable
fun HostDetailScreen(
    onBack: () -> Unit,
    onRepair: (hostId: String) -> Unit,
    onDeleted: () -> Unit,
    viewModel: HostDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val summary = state.summary

    LaunchedEffect(state.deleted) {
        if (state.deleted) onDeleted()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = summary?.nickname?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.hosts_manage_detail_untitled),
            actions = {
                TextActionButton(
                    text = stringResource(R.string.hosts_manage_back),
                    onClick = onBack,
                )
            },
        )

        if (state.needsRepair) {
            RpSnackbar(
                text = stringResource(R.string.hosts_manage_repair_notice),
                actionText = stringResource(R.string.hosts_manage_repair),
                onAction = { onRepair(state.hostId) },
            )
        }
        state.messageRes?.let { res ->
            RpSnackbar(
                text = stringResource(res),
                actionText = stringResource(R.string.hosts_manage_dismiss),
                onAction = viewModel::dismissMessage,
            )
        }

        if (summary != null) {
            val unknown = stringResource(R.string.hosts_manage_value_unknown)

            SectionLabel(text = stringResource(R.string.hosts_manage_section_console))
            SettingRow(
                title = stringResource(R.string.hosts_manage_row_name),
                value = summary.nickname.ifBlank { unknown },
                onClick = viewModel::openRename,
            )
            SettingRow(
                title = stringResource(R.string.hosts_manage_row_generation),
                value = stringResource(
                    if (summary.isPs5) {
                        R.string.hosts_manage_generation_5
                    } else {
                        R.string.hosts_manage_generation_4
                    },
                ),
            )
            SettingRow(
                title = stringResource(R.string.hosts_manage_row_system),
                value = summary.systemVersion.ifBlank { unknown },
            )
            SettingRow(
                title = stringResource(R.string.hosts_manage_row_address),
                value = summary.lastAddress?.takeIf { it.isNotBlank() } ?: unknown,
            )
            SettingRow(
                title = stringResource(R.string.hosts_manage_row_paired),
                value = formatDate(summary.pairedAt),
            )
            SettingRow(
                title = stringResource(R.string.hosts_manage_row_last_connected),
                value = summary.lastConnectedAt?.let { relativeTime(it) }
                    ?: stringResource(R.string.hosts_manage_value_never),
            )

            SectionLabel(text = stringResource(R.string.hosts_manage_section_account))
            SettingRow(
                title = stringResource(R.string.hosts_manage_section_account),
                value = accountLabel(state.linkedAccount, summary.accountId),
                onClick = viewModel::openAccountPicker,
            )
            if (state.accounts.isEmpty()) {
                HintText(text = stringResource(R.string.hosts_manage_account_empty))
            }

            SectionLabel(text = stringResource(R.string.hosts_manage_section_actions))
            SecondaryButton(
                text = stringResource(R.string.hosts_manage_wake),
                onClick = viewModel::wake,
                enabled = state.canWake && !state.waking,
            )
            SecondaryButton(
                text = stringResource(R.string.hosts_manage_repair),
                onClick = { onRepair(state.hostId) },
            )
            TextActionButton(
                text = stringResource(R.string.hosts_manage_forget),
                onClick = viewModel::openForget,
            )
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }

    when (state.dialog) {
        HostDetailDialog.Rename -> RpDialog(
            title = stringResource(R.string.hosts_manage_rename_title),
            text = stringResource(R.string.hosts_manage_rename_desc),
            confirmText = stringResource(R.string.hosts_manage_rename_confirm),
            onConfirm = viewModel::confirmRename,
            onDismissRequest = viewModel::closeDialog,
            dismissText = stringResource(R.string.hosts_manage_cancel),
            content = {
                RpTextField(
                    value = state.nameDraft,
                    onValueChange = viewModel::onNameDraftChange,
                    label = stringResource(R.string.hosts_manage_rename_label),
                )
            },
        )

        HostDetailDialog.Account -> RpDialog(
            title = stringResource(R.string.hosts_manage_account_title),
            text = stringResource(R.string.hosts_manage_account_desc),
            confirmText = stringResource(R.string.hosts_manage_account_done),
            onConfirm = viewModel::closeDialog,
            onDismissRequest = viewModel::closeDialog,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base)) {
                    SettingRow(
                        title = stringResource(R.string.hosts_manage_account_none),
                        value = if (summary?.accountId == null) {
                            stringResource(R.string.hosts_account_in_use)
                        } else {
                            null
                        },
                        onClick = { viewModel.linkAccount(null) },
                    )
                    state.accounts.forEach { account ->
                        SettingRow(
                            title = account.onlineId.ifBlank { maskedAccountId(account.accountId) },
                            subtitle = maskedAccountId(account.accountId),
                            value = if (account.accountId == summary?.accountId) {
                                stringResource(R.string.hosts_account_in_use)
                            } else {
                                null
                            },
                            onClick = { viewModel.linkAccount(account.accountId) },
                        )
                    }
                    if (state.accounts.isEmpty()) {
                        HintText(text = stringResource(R.string.hosts_manage_account_empty))
                    }
                }
            },
        )

        HostDetailDialog.Forget -> RpDialog(
            title = stringResource(R.string.hosts_manage_forget_title),
            text = stringResource(R.string.hosts_manage_forget_desc),
            confirmText = stringResource(R.string.hosts_manage_forget_confirm),
            onConfirm = viewModel::confirmDelete,
            onDismissRequest = viewModel::closeDialog,
            dismissText = stringResource(R.string.hosts_manage_cancel),
        )

        null -> Unit
    }
}

/** 綁定帳號的顯示值：有帳號紀錄用 Online ID，只有 id 用遮罩，都沒有顯示 None。 */
@Composable
private fun accountLabel(account: StoredAccountSummary?, accountId: String?): String = when {
    account != null && account.onlineId.isNotBlank() -> account.onlineId
    accountId != null -> maskedAccountId(accountId)
    else -> stringResource(R.string.hosts_manage_account_none)
}

private fun formatDate(at: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(at))
