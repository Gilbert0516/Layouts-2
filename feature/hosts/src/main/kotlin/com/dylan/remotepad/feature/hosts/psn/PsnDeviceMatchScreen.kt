package com.dylan.remotepad.feature.hosts.psn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.session.HolepunchConsoleType
import com.dylan.remotepad.core.session.PsnConsoleDevice
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.HintText

/**
 * 主機對應頁（07 §3.5、§9.1 的「沒對應到 PSN 主機 → 主機對應頁」）。
 *
 * 為什麼需要這一頁：PSN 只給主機暱稱，本地的主鍵是區網探索回來的 host id，兩邊沒有共同
 * 識別碼。自動配對是猜的（暱稱 + 世代），猜不到或猜錯就靠這裡讓使用者自己指。
 * 綁定結果會落地，之後不必再進來一次。
 */
@Composable
fun PsnDeviceMatchScreen(
    onBack: () -> Unit,
    onOpenAccounts: () -> Unit,
    viewModel: PsnDeviceMatchViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.hosts_psn_match_title),
            actions = {
                TextActionButton(
                    text = stringResource(R.string.hosts_psn_match_back),
                    onClick = onBack,
                )
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            when {
                state.loading -> CircularProgressIndicator(color = colors.primary)

                // 網路錯誤排在重新登入前面：兩者的下一步不同，而 R1 之前斷網也被講成
                // 「請重新登入」，使用者重登一次還是失敗（10 §1.4）。文案沿用帳號流程既有的
                // 網路錯誤字串，重試按鈕沿用配對步驟的「再試一次」，不另開一組 19 語
                state.unreachable -> {
                    BodyText(text = stringResource(R.string.hosts_account_error_network))
                    TextActionButton(
                        text = stringResource(R.string.hosts_wizard_pair_retry),
                        onClick = viewModel::retry,
                    )
                }

                state.needsRelogin -> {
                    BodyText(text = stringResource(R.string.hosts_psn_match_needs_relogin))
                    TextActionButton(
                        text = stringResource(R.string.hosts_accounts_title),
                        onClick = onOpenAccounts,
                    )
                }

                state.noAccount -> {
                    BodyText(text = stringResource(R.string.hosts_psn_match_no_account))
                    TextActionButton(
                        text = stringResource(R.string.hosts_accounts_title),
                        onClick = onOpenAccounts,
                    )
                }

                state.devices.isEmpty() -> EmptyState(
                    title = stringResource(R.string.hosts_psn_match_none_title),
                    description = stringResource(R.string.hosts_psn_match_none_desc),
                )

                else -> {
                    HintText(text = stringResource(R.string.hosts_psn_match_subtitle))
                    if (state.autoMatched > 0) {
                        // plurals 而不是 stringResource：英文在 1 台時是 console、多台是 consoles，
                        // 串成同一句就會出現「Matched 3 console」（10 §3 P2-7）
                        HintText(
                            text = pluralStringResource(
                                R.plurals.hosts_psn_match_auto,
                                state.autoMatched,
                                state.autoMatched,
                            ),
                        )
                    }
                    state.devices.forEach { device ->
                        DeviceRow(
                            device = device,
                            state = state,
                            onPick = { viewModel.startPicking(device) },
                            onCancelPick = viewModel::cancelPicking,
                            onBind = { hostId -> viewModel.bind(hostId, device) },
                            onUnbind = viewModel::unbind,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(
    device: PsnConsoleDevice,
    state: PsnMatchUiState,
    onPick: () -> Unit,
    onCancelPick: () -> Unit,
    onBind: (String) -> Unit,
    onUnbind: (String) -> Unit,
) {
    val bound = state.boundHost(device)
    // uid 是 32 bytes，轉 hex 是純計算但每次重組都跑一遍；device 不變就不必重算（10 §3 P2-7）
    val hexKey = remember(device) { device.uid.toHexKey() }
    val picking = state.pickingFor == hexKey

    SettingRow(
        title = device.name,
        subtitle = when {
            bound != null -> stringResource(R.string.hosts_psn_match_bound, bound.nickname)
            else -> stringResource(R.string.hosts_psn_match_unbound)
        },
        // 世代名稱沿用既有的字串（04 §5.6：使用者可見文字不得出現主機商標或型號）
        value = stringResource(
            if (device.type == HolepunchConsoleType.PS5) {
                R.string.hosts_manage_generation_5
            } else {
                R.string.hosts_manage_generation_4
            },
        ),
        onClick = onPick,
    )

    if (!device.remotePlayEnabled) {
        // 這台主機在 PSN 上沒有開遠端遊玩，連了也會失敗（07 §10 的失敗歸因）：
        // 現在講比讓使用者等 30 秒再講好
        HintText(text = stringResource(R.string.hosts_psn_match_disabled))
    }

    if (picking) {
        SectionLabel(text = stringResource(R.string.hosts_psn_match_pick_title))
        HintText(text = stringResource(R.string.hosts_psn_match_pick_desc))
        if (state.pickCandidates.isEmpty()) {
            HintText(text = stringResource(R.string.hosts_psn_match_pick_empty))
        }
        state.pickCandidates.forEach { candidate ->
            val host = candidate.host
            SettingRow(
                title = host.nickname,
                // 已經被另一台 PSN 主機佔走的本地主機要講出是哪一台：選它等於把綁定
                // 從那台搬過來（10 §2 P1-10 的唯一性），不先講的話使用者會以為兩台都綁著。
                // 沿用「Matched to %1$s」那句既有字串，主詞換成 PSN 主機名，不新增字串
                subtitle = candidate.occupiedByName?.let { name ->
                    stringResource(R.string.hosts_psn_match_bound, name)
                } ?: stringResource(
                    if (host.isPs5) R.string.hosts_manage_generation_5 else R.string.hosts_manage_generation_4,
                ),
                value = stringResource(
                    if (candidate.isCurrent) {
                        R.string.hosts_psn_match_current
                    } else {
                        R.string.hosts_psn_match_choose
                    },
                ),
                onClick = { onBind(host.hostId) },
            )
        }
        if (bound != null) {
            TextActionButton(
                text = stringResource(R.string.hosts_psn_match_unbind),
                onClick = { onUnbind(bound.hostId) },
            )
        }
        TextActionButton(
            text = stringResource(R.string.hosts_psn_match_cancel),
            onClick = onCancelPick,
        )
    }
}
