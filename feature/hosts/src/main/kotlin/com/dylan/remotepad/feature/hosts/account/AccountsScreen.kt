package com.dylan.remotepad.feature.hosts.account

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.maskedAccountId
import com.dylan.remotepad.feature.hosts.common.systemShowsCopyConfirmation
import com.dylan.remotepad.feature.hosts.common.writeClipboard
import com.dylan.remotepad.feature.hosts.wizard.WizardRules

/**
 * 帳號頁（01 §4.6、05 §9 帳號列）。含 WebView，邊襯區用 [standardPageInsetsWithIme]（04 §5.2）。
 * 新增帳號時整頁換成三條路徑的內容，路徑挑選器裡不再列一次帳號清單。
 */
@Composable
fun AccountsScreen(
    onBack: () -> Unit,
    viewModel: AccountsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val actions = remember(viewModel) {
        AccountActions(
            onSelectPath = viewModel::selectPath,
            onSelectGroup = viewModel::selectGroup,
            onToggleAdvanced = viewModel::toggleAdvanced,
            onCode = viewModel::submitCode,
            onPastedChange = viewModel::onPastedChange,
            onSubmitPasted = viewModel::submitPasted,
            onOnlineIdChange = viewModel::onOnlineIdChange,
            onSubmitOnlineId = viewModel::submitOnlineId,
            onAccountIdChange = viewModel::onAccountIdChange,
            onSubmitAccountId = viewModel::submitAccountId,
            // 帳號頁的路徑挑選器不列既有帳號，這個回呼不會被觸發。
            onSelectExisting = {},
            onWebFailure = viewModel::onWebFailure,
            onRetryEmbedded = viewModel::retryEmbeddedLogin,
            onWebStage = viewModel::onWebStage,
        )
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
        TopBar(
            title = stringResource(R.string.hosts_accounts_title),
            actions = {
                TextActionButton(
                    text = stringResource(R.string.hosts_accounts_back),
                    onClick = onBack,
                )
            },
        )

        if (state.adding) {
            AccountPathsContent(
                state = state.account,
                actions = actions,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
            TextActionButton(
                text = stringResource(R.string.hosts_accounts_cancel),
                onClick = viewModel::cancelAdding,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            ) {
                if (state.accounts.isEmpty()) {
                    if (state.loaded) {
                        EmptyState(
                            title = stringResource(R.string.hosts_accounts_empty_title),
                            description = stringResource(R.string.hosts_accounts_empty_desc),
                        )
                    }
                } else {
                    state.accounts.forEach { account ->
                        AccountRow(
                            account = account,
                            onRemove = { viewModel.askRemove(account.accountId) },
                            onRelogin = { viewModel.reloginAccount(account.accountId) },
                        )
                    }
                }
            }
            PrimaryButton(
                text = stringResource(R.string.hosts_accounts_add),
                onClick = viewModel::startAdding,
            )
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.labelGap))
    }

    if (state.pendingRemoveId != null) {
        RpDialog(
            title = stringResource(R.string.hosts_accounts_remove_title),
            text = stringResource(R.string.hosts_accounts_remove_desc),
            confirmText = stringResource(R.string.hosts_accounts_remove_confirm),
            onConfirm = viewModel::confirmRemove,
            onDismissRequest = viewModel::dismissRemove,
            dismissText = stringResource(R.string.hosts_manage_cancel),
        )
    }
}

@Composable
private fun AccountRow(
    account: StoredAccountSummary,
    onRemove: () -> Unit,
    onRelogin: () -> Unit,
) {
    val masked = maskedAccountId(account.accountId)
    // 與精靈、帳號列副標同一份判定（19 A2）：只看 access token 到期時間會在登入一小時後誤喊過期
    val expired = WizardRules.isAccountExpired(account)
    // 已經沒有用的 token 不必再喊過期：兩者都是「請重新登入」，重複講只是噪音
    val needsRelogin = !expired && account.hasToken && !account.tokenHasDuid
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base)) {
        AccountSummaryRow(
            account = account,
            masked = masked,
            expired = expired,
            needsRelogin = needsRelogin,
            onRemove = onRemove,
        )
        AccountIdLine(accountId = account.accountId)
        // 講了「請重新登入」就要給得出入口；沒有它使用者只能自己去走一次「新增帳號」，
        // 而且不知道要選哪一條路（09 二-4、docs/16 §1.2）
        if (expired || needsRelogin) {
            SecondaryButton(
                text = stringResource(R.string.hosts_accounts_relogin),
                onClick = onRelogin,
                modifier = Modifier.padding(horizontal = RemotePadDimens.cardPadding),
            )
        }
    }
}

@Composable
private fun AccountSummaryRow(
    account: StoredAccountSummary,
    masked: String,
    expired: Boolean,
    needsRelogin: Boolean,
    onRemove: () -> Unit,
) {
    SettingRow(
        title = account.onlineId.ifBlank { masked },
        subtitle = when {
            expired -> stringResource(R.string.hosts_accounts_expired, masked)
            needsRelogin -> stringResource(R.string.hosts_accounts_needs_relogin, masked)
            else -> masked
        },
        value = stringResource(
            if (account.hasToken) {
                R.string.hosts_accounts_signed_in
            } else {
                R.string.hosts_accounts_online_id_only
            },
        ),
        trailing = {
            TextActionButton(
                text = stringResource(R.string.hosts_accounts_remove),
                onClick = onRemove,
            )
        },
    )
}

/**
 * 完整的 Account ID 與複製鍵（docs/11 D3）。
 *
 * TV 沒有登入頁，第五代與 8.0 以上的第四代要照著這裡把 Account ID 抄過去；上面那行遮罩只露
 * 前 4 碼，抄不出來。這串 id 本來就能從 Online ID 公開查到，不是秘密，埋點與 log 仍然不帶它。
 */
@Composable
private fun AccountIdLine(accountId: String) {
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    val label = stringResource(R.string.hosts_accounts_account_id_label)
    val copiedText = stringResource(R.string.hosts_accounts_account_id_copied)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RemotePadDimens.cardPadding),
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayCase(label),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Text(
                text = accountId,
                style = RemotePadTheme.type.mono,
                color = colors.text,
            )
        }
        TextActionButton(
            text = stringResource(R.string.hosts_accounts_account_id_copy),
            onClick = {
                val copied = writeClipboard(context, label, accountId)
                if (copied && !systemShowsCopyConfirmation) {
                    Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}
