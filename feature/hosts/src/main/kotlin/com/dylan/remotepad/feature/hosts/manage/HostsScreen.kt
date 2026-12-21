package com.dylan.remotepad.feature.hosts.manage

import android.text.format.DateUtils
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.HostCard
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.HintText

/**
 * 主機管理清單（01 §4.6、05 §9 主機管理列）。
 *
 * @param onAddHost 進精靈新增主機（`HostsRoutes.addHost()`）。
 * @param onOpenHost 進主機詳情（`HostsRoutes.hostDetail(hostId)`）。
 */
@Composable
fun HostsScreen(
    onBack: () -> Unit,
    onAddHost: () -> Unit,
    onOpenHost: (hostId: String) -> Unit,
    viewModel: HostsViewModel = hiltViewModel(),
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
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.hosts_manage_title),
            actions = {
                TextActionButton(
                    text = stringResource(R.string.hosts_manage_back),
                    onClick = onBack,
                )
            },
        )

        state.messageRes?.let { res ->
            RpSnackbar(
                text = stringResource(res),
                actionText = stringResource(R.string.hosts_manage_dismiss),
                onAction = viewModel::dismissMessage,
            )
        }

        if (state.hosts.isEmpty()) {
            if (state.loaded) {
                EmptyState(
                    title = stringResource(R.string.hosts_manage_empty_title),
                    description = stringResource(R.string.hosts_manage_empty_desc),
                    actionText = stringResource(R.string.hosts_manage_empty_action),
                    onAction = onAddHost,
                )
            }
        } else {
            state.hosts.forEachIndexed { index, row ->
                HostRow(
                    row = row,
                    index = index,
                    onOpen = { onOpenHost(row.summary.hostId) },
                    onWake = { viewModel.wake(row.summary.hostId) },
                )
            }
            TextActionButton(
                text = stringResource(R.string.hosts_manage_add_another),
                onClick = onAddHost,
            )
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }
}

@Composable
private fun HostRow(
    row: HostRowUiState,
    index: Int,
    onOpen: () -> Unit,
    onWake: () -> Unit,
) {
    val summary = row.summary
    val generation = stringResource(
        if (summary.isPs5) R.string.hosts_manage_generation_5 else R.string.hosts_manage_generation_4,
    )
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base)) {
        HostCard(
            name = summary.nickname.ifBlank { summary.lastAddress.orEmpty() },
            address = row.liveAddress ?: summary.lastAddress ?: generation,
            statusText = stringResource(row.statusRes),
            status = row.status,
            unitLabel = stringResource(R.string.hosts_manage_unit, index + 1),
            onClick = onOpen,
            actions = {
                SecondaryButton(
                    text = stringResource(R.string.hosts_manage_wake),
                    onClick = onWake,
                    enabled = row.canWake && !row.waking,
                )
            },
        )
        val running = summary.lastRunningAppName?.takeIf { it.isNotBlank() }
        if (running != null) {
            HintText(text = stringResource(R.string.hosts_manage_running_now, running))
        }
        HintText(text = lastConnectedText(summary.lastConnectedAt))
    }
}

/** 最後連線時間；沒連過就直說（不要顯示 1970）。 */
@Composable
private fun lastConnectedText(at: Long?): String = if (at == null) {
    stringResource(R.string.hosts_manage_never_connected)
} else {
    stringResource(R.string.hosts_manage_last_connected_at, relativeTime(at))
}

internal fun relativeTime(at: Long): String = DateUtils.getRelativeTimeSpanString(
    at,
    System.currentTimeMillis(),
    DateUtils.MINUTE_IN_MILLIS,
).toString()
