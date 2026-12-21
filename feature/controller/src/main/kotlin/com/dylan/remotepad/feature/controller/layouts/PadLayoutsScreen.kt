package com.dylan.remotepad.feature.controller.layouts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.ui.components.RpChevronEndIcon
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.controller.R

/**
 * 佈局清單頁（標準頁，19 B2c）：設定「手柄佈局」與 FAQ 的入口都落到這裡。
 *
 * 大螢幕（最短邊 ≥ 600dp）才有橫直兩個分頁；手機只列橫向（19 決策 4）。
 * 點列進編輯器，使用者佈局可以改名、刪除，內建佈局只能點進去改（編輯器會另存副本）。
 *
 * @param onOpenEditor 帶佈局 id 與方向進編輯器。
 */
@Composable
fun PadLayoutsScreen(
    onBack: () -> Unit,
    onOpenEditor: (layoutId: String, landscape: Boolean) -> Unit,
    viewModel: PadLayoutsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val showPortrait = PadLayoutsLogic.showPortraitTab(LocalConfiguration.current.smallestScreenWidthDp)
    // 手機上即使狀態記的是直向（例如從平板分割畫面縮回手機寬度）也只顯示橫向
    val tab = if (showPortrait) state.tab else LayoutOrientation.LANDSCAPE
    val items = if (tab == LayoutOrientation.PORTRAIT) state.portrait else state.landscape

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
            title = stringResource(R.string.layouts_title),
            actions = { TextActionButton(text = stringResource(R.string.mapping_back), onClick = onBack) },
        )

        if (showPortrait) {
            RpSegmented(
                segments = listOf(
                    RpSegment(stringResource(R.string.layouts_tab_landscape)),
                    RpSegment(stringResource(R.string.layouts_tab_portrait)),
                ),
                selectedIndex = if (tab == LayoutOrientation.PORTRAIT) 1 else 0,
                onSelect = { index ->
                    viewModel.selectTab(if (index == 1) LayoutOrientation.PORTRAIT else LayoutOrientation.LANDSCAPE)
                },
            )
        }

        Text(
            text = stringResource(R.string.layouts_hint),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textMuted,
        )

        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            items.forEach { item ->
                LayoutRow(
                    item = item,
                    onOpen = { onOpenEditor(item.id, tab == LayoutOrientation.LANDSCAPE) },
                    onRename = { viewModel.startRename(item) },
                    onDelete = { viewModel.startDelete(item) },
                )
            }
        }
    }

    state.renaming?.let { item ->
        // key 用 id：換一列改名時輸入框要重新帶入那一列的名稱
        var text by rememberSaveable(item.id) { mutableStateOf(item.name) }
        RpDialog(
            title = stringResource(R.string.layouts_rename_title),
            text = stringResource(R.string.layouts_rename_hint),
            confirmText = stringResource(R.string.editor_save),
            onConfirm = { viewModel.confirmRename(text) },
            onDismissRequest = viewModel::dismissRename,
            dismissText = stringResource(R.string.controller_cancel),
            content = {
                RpTextField(
                    value = text,
                    onValueChange = { text = it.take(PadLayoutsLogic.MAX_NAME_LENGTH) },
                    label = stringResource(R.string.layouts_rename_label),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    state.deleting?.let { item ->
        RpDialog(
            title = stringResource(R.string.layouts_delete_title),
            text = stringResource(R.string.layouts_delete_text, item.name),
            confirmText = stringResource(R.string.layouts_delete),
            onConfirm = viewModel::confirmDelete,
            onDismissRequest = viewModel::dismissDelete,
            dismissText = stringResource(R.string.controller_cancel),
        )
    }
}

@Composable
private fun LayoutRow(
    item: LayoutListItem,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    if (item.editable) {
        SettingRow(
            title = item.name,
            onClick = onOpen,
            trailing = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextActionButton(text = stringResource(R.string.layouts_rename), onClick = onRename)
                    TextActionButton(text = stringResource(R.string.layouts_delete), onClick = onDelete)
                }
            },
        )
    } else {
        SettingRow(
            title = item.name,
            value = stringResource(R.string.layouts_builtin_tag),
            onClick = onOpen,
            trailing = { RpChevronEndIcon() },
        )
    }
}
