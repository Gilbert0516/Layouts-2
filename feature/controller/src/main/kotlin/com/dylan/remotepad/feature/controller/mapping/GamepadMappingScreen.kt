package com.dylan.remotepad.feature.controller.mapping

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.input.gamepad.AxisTarget
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.StatTileData
import com.dylan.remotepad.core.ui.components.StatTileRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.input.GamepadCapture
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.controller.R

/**
 * 實體手柄映射頁（標準頁）：選手柄 → 每個動作點一下再按手柄鍵綁定 → 軸反向 → 即時測試 → 儲存。
 */
@Composable
fun GamepadMappingScreen(
    onBack: () -> Unit,
    viewModel: GamepadMappingViewModel = hiltViewModel(),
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
        GamepadCapture(sink = viewModel)
        TopBar(
            title = stringResource(R.string.mapping_title),
            actions = { TextActionButton(text = stringResource(R.string.mapping_back), onClick = onBack) },
        )

        SectionLabel(text = stringResource(R.string.mapping_section_devices))
        if (state.devices.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.mapping_empty_title),
                description = stringResource(R.string.mapping_empty_description),
            )
        } else {
            state.devices.forEach { device ->
                SettingRow(
                    title = device.name,
                    subtitle = device.deviceKey,
                    value = if (device.deviceId == state.selected?.deviceId) stringResource(R.string.mapping_selected) else null,
                    onClick = { viewModel.select(device) },
                )
            }
        }

        val mapping = state.mapping
        if (mapping != null) {
            SectionLabel(text = stringResource(R.string.mapping_section_test))
            Text(
                text = pressedText(state.live.buttons),
                style = RemotePadTheme.type.mono,
                color = colors.textSecondary,
            )
            StatTileRow(
                tiles = listOf(
                    StatTileData("LX", state.live.leftX.toString()),
                    StatTileData("LY", state.live.leftY.toString()),
                    StatTileData("RX", state.live.rightX.toString()),
                    StatTileData("RY", state.live.rightY.toString()),
                ),
            )
            StatTileRow(
                tiles = listOf(
                    StatTileData("L2", state.live.l2.toString()),
                    StatTileData("R2", state.live.r2.toString()),
                ),
            )

            SectionLabel(text = stringResource(R.string.mapping_section_buttons))
            MappingEditLogic.bindableActions.forEach { action ->
                val keys = MappingEditLogic.keysFor(mapping, action)
                SettingRow(
                    title = MappingEditLogic.actionName(action),
                    value = if (keys.isEmpty()) stringResource(R.string.mapping_unbound) else keys.joinToString(" / ", transform = MappingEditLogic::keyName),
                    onClick = { viewModel.startCapture(action) },
                    trailing = if (keys.isEmpty()) null else {
                        { TextActionButton(text = stringResource(R.string.mapping_clear), onClick = { viewModel.unbind(action) }) }
                    },
                )
            }

            // 組合鍵是固定的，不能改（19 決策 10）。以前用 SettingRow 畫，跟上面可點的按鍵列長得一模一樣，
            // 使用者點了沒反應、FAQ 也跟著寫錯成「可改」。改成沒有列底色的純文字列加一行說明，
            // 一眼看得出是唯讀，說明順便指路：真要單鍵觸發就去上面 Buttons 區綁。
            if (mapping.combos.isNotEmpty()) {
                SectionLabel(text = stringResource(R.string.mapping_section_combos))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    mapping.combos.forEach { combo ->
                        ComboLine(
                            action = MappingEditLogic.actionName(combo.action),
                            keys = combo.keys.joinToString(" + ", transform = MappingEditLogic::keyName),
                        )
                    }
                    Text(
                        text = stringResource(R.string.mapping_combos_note),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.textMuted,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            SectionLabel(text = stringResource(R.string.mapping_section_axes))
            listOf(AxisTarget.LEFT_Y, AxisTarget.RIGHT_Y, AxisTarget.LEFT_X, AxisTarget.RIGHT_X).forEach { target ->
                val inverted = MappingEditLogic.isInverted(mapping, target)
                SettingRow(
                    title = target.name.replace('_', ' '),
                    subtitle = stringResource(R.string.mapping_invert),
                    onClick = { viewModel.toggleInvert(target) },
                    trailing = { Switch(checked = inverted, onCheckedChange = { viewModel.toggleInvert(target) }) },
                )
            }

            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(text = stringResource(R.string.mapping_reset), onClick = viewModel::resetToDefault)
                PrimaryButton(text = stringResource(R.string.mapping_save), onClick = viewModel::save, enabled = state.dirty)
            }
        }
    }

    state.capturing?.let { action ->
        RpDialog(
            title = stringResource(R.string.mapping_capture_title, MappingEditLogic.actionName(action)),
            text = stringResource(R.string.mapping_capture_text),
            confirmText = stringResource(R.string.mapping_cancel),
            onConfirm = viewModel::cancelCapture,
            onDismissRequest = viewModel::cancelCapture,
        )
    }

    state.message?.let { message ->
        RpSnackbar(
            text = stringResource(if (message == MappingMessage.SAVED) R.string.mapping_saved else R.string.mapping_reset_done),
            actionText = stringResource(R.string.controller_ok),
            onAction = viewModel::dismissMessage,
            modifier = Modifier.padding(12.dp),
        )
    }
}

/** 組合鍵的唯讀一行：左動作名、右按鍵組合，次要文字色、無底色、不可點。 */
@Composable
private fun ComboLine(action: String, keys: String) {
    val colors = RemotePadTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RemotePadDimens.cardPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = action,
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = keys,
            style = RemotePadTheme.type.mono,
            color = colors.textMuted,
        )
    }
}

private fun pressedText(buttons: Int): String {
    if (buttons == 0) return "—"
    val names = listOf(
        ControllerButton.CROSS to "Cross", ControllerButton.MOON to "Circle", ControllerButton.BOX to "Square",
        ControllerButton.PYRAMID to "Triangle", ControllerButton.DPAD_UP to "Up", ControllerButton.DPAD_DOWN to "Down",
        ControllerButton.DPAD_LEFT to "Left", ControllerButton.DPAD_RIGHT to "Right", ControllerButton.L1 to "L1",
        ControllerButton.R1 to "R1", ControllerButton.L3 to "L3", ControllerButton.R3 to "R3",
        ControllerButton.OPTIONS to "Options", ControllerButton.SHARE to "Share", ControllerButton.TOUCHPAD to "Touchpad",
        ControllerButton.PS to "PS",
    )
    return names.filter { buttons and it.first != 0 }.joinToString(" ") { it.second }
}
