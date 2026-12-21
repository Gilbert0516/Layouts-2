package com.dylan.remotepad.feature.hosts.wizard.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.account.AccountActions
import com.dylan.remotepad.feature.hosts.account.AccountPathsContent
import com.dylan.remotepad.feature.hosts.account.AccountUiState
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.common.maskedAccountId

/**
 * 步 2 Account ID（01 §4.1）：三條路徑共用 [AccountPathsContent]，
 * 這裡只補精靈自己的提示（Online ID 不可用、已選帳號的遮罩 id）。
 *
 * 登入成功後由 ViewModel 自動前進，這一步不自己呼叫 goNext。
 */
@Composable
fun AccountStep(
    state: AccountUiState,
    actions: AccountActions,
    modifier: Modifier = Modifier,
    /** 選擇器最下面的額外內容（docs/38 B2 的「沒有帳號／沒有主機」出口）；進了路徑就不畫。 */
    pickerFooter: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        if (state.path == null) {
            // Online ID 整條收掉時（27 A2）卡片根本不畫，再講「Online ID 不能用」只會讓人去找它
            if (state.onlineIdLookupEnabled && !state.onlineIdAllowed) {
                HintText(text = stringResource(R.string.hosts_wizard_account_online_id_blocked))
            }
            val selected = state.selectedAccountId
            if (!selected.isNullOrBlank()) {
                HintText(
                    text = stringResource(
                        R.string.hosts_wizard_account_selected,
                        maskedAccountId(selected),
                    ),
                )
            }
        }
        AccountPathsContent(
            state = state,
            actions = actions,
            pickerFooter = pickerFooter,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}
