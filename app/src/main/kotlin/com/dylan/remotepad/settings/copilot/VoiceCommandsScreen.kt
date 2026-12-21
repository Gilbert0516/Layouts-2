package com.dylan.remotepad.settings.copilot

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.copilot.voice.VoiceAction
import com.dylan.remotepad.core.copilot.voice.VoiceBindings
import com.dylan.remotepad.core.copilot.voice.VoiceCommandId
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.ui.components.RpCheckIcon
import com.dylan.remotepad.core.ui.components.RpChevronIcon
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient

/**
 * 語音指令表（docs/23/06 §3.8，05 §9 設定列）。8 條預設指令各一列：開關在行尾，
 * 點列展開改鍵與自訂說法。內建關鍵詞在 core-copilot 的 `strings_voice.xml`，這頁只管使用者加的。
 */
@Composable
fun VoiceCommandsScreen(
    onBack: () -> Unit,
    viewModel: VoiceCommandsViewModel = hiltViewModel(),
) {
    val bindings by viewModel.bindings.collectAsStateWithLifecycle()
    val loaded by viewModel.loaded.collectAsStateWithLifecycle()
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pickerFor by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RemotePadTheme.colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsetsWithIme()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.copilot_voice_title),
            actions = { TextActionButton(text = stringResource(R.string.action_back), onClick = onBack) },
        )
        Text(
            text = stringResource(R.string.copilot_voice_intro),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = RemotePadTheme.colors.textSecondary,
        )

        if (loaded) {
            SectionLabel(text = stringResource(R.string.copilot_section_voice))
            VoiceCommandId.entries.forEach { id ->
                val expanded = expandedId == id.id
                CommandRow(
                    id = id,
                    bindings = bindings,
                    expanded = expanded,
                    onToggleExpanded = { expandedId = if (expanded) null else id.id },
                    onEnabledChange = { viewModel.setEnabled(id, it) },
                )
                if (expanded) {
                    CommandEditor(
                        id = id,
                        bindings = bindings,
                        onPickButton = { pickerFor = id.id },
                        onAddSynonym = { viewModel.addSynonym(id, it) },
                        onRemoveSynonym = { viewModel.removeSynonym(id, it) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }

    val pickerId = pickerFor?.let(VoiceCommandId::fromId)
    if (pickerId != null) {
        ButtonPicker(
            current = bindings.entry(pickerId).buttons,
            onPick = { buttons ->
                viewModel.setButtons(pickerId, buttons)
                pickerFor = null
            },
            onDismiss = { pickerFor = null },
        )
    }
}

@Composable
private fun CommandRow(
    id: VoiceCommandId,
    bindings: VoiceBindings,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    val enabled = bindings.isEnabled(id)
    val changed = bindings.entry(id).buttons != null
    val action = actionText(bindings.actionFor(id))
    SettingRow(
        title = stringResource(commandNameOf(id)),
        subtitle = when {
            !enabled -> stringResource(R.string.copilot_voice_off)
            changed -> stringResource(R.string.copilot_voice_action_changed_format, action)
            else -> action
        },
        onClick = onToggleExpanded,
        icon = { RpChevronIcon(pointingDown = !expanded, color = RemotePadTheme.colors.textMuted) },
        trailing = { Switch(checked = enabled, onCheckedChange = onEnabledChange) },
    )
}

@Composable
private fun CommandEditor(
    id: VoiceCommandId,
    bindings: VoiceBindings,
    onPickButton: () -> Unit,
    onAddSynonym: (String) -> Boolean,
    onRemoveSynonym: (String) -> Unit,
) {
    val entry = bindings.entry(id)
    var draft by rememberSaveable(id.id) { mutableStateOf("") }
    val submit = {
        if (onAddSynonym(draft)) draft = ""
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        SettingRow(
            title = stringResource(R.string.copilot_voice_button),
            value = entry.buttons?.let { buttonsText(it) } ?: stringResource(R.string.copilot_voice_button_default),
            onClick = onPickButton,
        )
        SectionLabel(text = stringResource(R.string.copilot_voice_synonyms))
        if (entry.synonyms.isEmpty()) {
            Text(
                text = stringResource(R.string.copilot_voice_synonyms_empty),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = RemotePadTheme.colors.textMuted,
            )
        } else {
            entry.synonyms.forEach { phrase ->
                SettingRow(
                    title = phrase,
                    trailing = {
                        TextActionButton(
                            text = stringResource(R.string.copilot_voice_synonym_remove),
                            onClick = { onRemoveSynonym(phrase) },
                        )
                    },
                )
            }
        }
        if (entry.synonyms.size < VoiceCommandsViewModel.MAX_SYNONYMS) {
            RpTextField(
                value = draft,
                onValueChange = { draft = it.take(VoiceCommandsViewModel.MAX_SYNONYM_CHARS) },
                label = stringResource(R.string.copilot_voice_synonym_label),
                placeholder = stringResource(R.string.copilot_voice_synonym_placeholder),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SecondaryButton(
                    text = stringResource(R.string.copilot_voice_synonym_add),
                    onClick = submit,
                    enabled = draft.isNotBlank(),
                )
            }
        }
    }
}

/** 改鍵選單：保留預設 + ControllerButton 的 16 個鍵。 */
@Composable
private fun ButtonPicker(current: Int?, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    RpDialog(
        title = stringResource(R.string.copilot_voice_button_picker_title),
        text = stringResource(R.string.copilot_voice_button_picker_text),
        confirmText = stringResource(R.string.copilot_action_cancel),
        onConfirm = onDismiss,
        onDismissRequest = onDismiss,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = PICKER_MAX_HEIGHT)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PickerRow(
                    title = stringResource(R.string.copilot_voice_button_default),
                    selected = current == null,
                    onClick = { onPick(null) },
                )
                PICKER_BUTTONS.forEach { (button, label) ->
                    PickerRow(
                        title = stringResource(label),
                        selected = current == button,
                        onClick = { onPick(button) },
                    )
                }
            }
        },
    )
}

@Composable
private fun PickerRow(title: String, selected: Boolean, onClick: () -> Unit) {
    SettingRow(
        title = title,
        onClick = onClick,
        trailing = if (selected) {
            { RpCheckIcon(color = RemotePadTheme.colors.primaryBright) }
        } else {
            null
        },
        dense = true,
    )
}

@Composable
private fun actionText(action: VoiceAction): String = when (action) {
    is VoiceAction.Buttons -> stringResource(R.string.copilot_voice_action_buttons_format, buttonsText(action.buttons))
    VoiceAction.Screenshot -> stringResource(R.string.copilot_voice_action_screenshot)
    VoiceAction.Home -> stringResource(R.string.copilot_voice_action_home)
    VoiceAction.MicToggle -> stringResource(R.string.copilot_voice_action_mic)
    VoiceAction.Describe -> stringResource(R.string.copilot_voice_action_describe)
}

/** 位元遮罩轉鍵名；組合鍵用「 + 」串。 */
@Composable
private fun buttonsText(buttons: Int): String {
    val names = PICKER_BUTTONS.filter { (bit, _) -> buttons and bit != 0 }.map { (_, label) -> stringResource(label) }
    return names.joinToString(" + ").ifEmpty { stringResource(R.string.copilot_voice_button_default) }
}

@StringRes
private fun commandNameOf(id: VoiceCommandId): Int = when (id) {
    VoiceCommandId.MAP -> R.string.voice_cmd_name_map
    VoiceCommandId.PAUSE -> R.string.voice_cmd_name_pause
    VoiceCommandId.SCREENSHOT -> R.string.voice_cmd_name_screenshot
    VoiceCommandId.SHARE -> R.string.voice_cmd_name_share
    VoiceCommandId.HOME -> R.string.voice_cmd_name_home
    VoiceCommandId.TOUCHPAD -> R.string.voice_cmd_name_touchpad
    VoiceCommandId.MIC -> R.string.voice_cmd_name_mic
    VoiceCommandId.DESCRIBE -> R.string.voice_cmd_name_describe
}

/** ControllerButton 的 16 個常數，順序：四個面鍵、十字鍵、肩鍵與搖桿按壓、系統鍵。 */
private val PICKER_BUTTONS: List<Pair<Int, Int>> = listOf(
    ControllerButton.CROSS to R.string.copilot_btn_cross,
    ControllerButton.MOON to R.string.copilot_btn_circle,
    ControllerButton.BOX to R.string.copilot_btn_square,
    ControllerButton.PYRAMID to R.string.copilot_btn_triangle,
    ControllerButton.DPAD_UP to R.string.copilot_btn_dpad_up,
    ControllerButton.DPAD_DOWN to R.string.copilot_btn_dpad_down,
    ControllerButton.DPAD_LEFT to R.string.copilot_btn_dpad_left,
    ControllerButton.DPAD_RIGHT to R.string.copilot_btn_dpad_right,
    ControllerButton.L1 to R.string.copilot_btn_l1,
    ControllerButton.R1 to R.string.copilot_btn_r1,
    ControllerButton.L3 to R.string.copilot_btn_l3,
    ControllerButton.R3 to R.string.copilot_btn_r3,
    ControllerButton.OPTIONS to R.string.copilot_btn_options,
    ControllerButton.SHARE to R.string.copilot_btn_share,
    ControllerButton.TOUCHPAD to R.string.copilot_btn_touchpad,
    ControllerButton.PS to R.string.copilot_btn_ps,
)

private val PICKER_MAX_HEIGHT = 360.dp
