package com.dylan.remotepad.settings.copilot

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.browser.customtabs.CustomTabsIntent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.copilot.guide.GuideDepth
import com.dylan.remotepad.core.ui.components.RpChevronEndIcon
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.components.WarningBanner
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.hosts.common.ChoiceCard
import java.util.Locale

/**
 * AI 副駕駛設定頁（docs/23/06 §3.6，05 §9 設定列）。順序照 §3.6 的 8 項：總開關、服務商、
 * key 與模型、測試連線、行為、語音指令、用量；隱私說明在第一次存 key 時彈。
 * 「行為」與「語音指令」之間另有「攻略搜尋」區（docs/23/08 §3.7），只在 Remote Config
 * `copilot_guide_enabled` 開著時出現。
 *
 * 有輸入框，邊襯區用 [standardPageInsetsWithIme]；服務商卡片沿用帳號頁的 [ChoiceCard]。
 * Remote Config 關掉時整頁只剩一行說明（設定頁入口本來就不會出現，這裡防的是深層連結或返回堆疊）。
 *
 * @param onOpenVoiceCommands 進語音指令表。
 */
@Composable
fun CopilotSettingsScreen(
    onBack: () -> Unit,
    onOpenVoiceCommands: () -> Unit,
    viewModel: CopilotSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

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
            title = stringResource(R.string.copilot_title),
            actions = { TextActionButton(text = stringResource(R.string.action_back), onClick = onBack) },
        )

        if (!state.remoteEnabled) {
            BodyLine(text = stringResource(R.string.copilot_remote_off))
            return@Column
        }

        // 1. 總開關：開了但沒 key 時副標改成「尚未設定」，不擋開關本身
        SettingRow(
            title = stringResource(R.string.copilot_enable),
            subtitle = if (state.enabled && state.loaded && !state.configured) {
                stringResource(R.string.copilot_not_set_up)
            } else {
                stringResource(R.string.copilot_enable_subtitle)
            },
            onClick = { viewModel.setEnabled(!state.enabled) },
            trailing = { Switch(checked = state.enabled, onCheckedChange = viewModel::setEnabled) },
        )

        // 2. 服務商四選一
        SectionLabel(text = stringResource(R.string.copilot_section_provider))
        CopilotProvider.entries.forEach { provider ->
            ProviderCard(
                provider = provider,
                selected = state.provider == provider,
                priceMicros = viewModel.priceMicros[provider] ?: 0L,
                onSelect = { viewModel.selectProvider(provider) },
                onGetKey = { url -> openInCustomTab(context, url) },
            )
        }

        // 3、4. key、模型、base URL 與測試連線：選了服務商才出現。
        // 這三個欄位讀 VM 上的 Compose state（同步），不讀 state：整段快送才不會掉字（見 ViewModel 的說明）。
        val provider = state.provider
        if (provider != null) {
            KeySection(
                provider = provider,
                state = state,
                keyInput = viewModel.keyInput,
                keyWarning = viewModel.keyWarning,
                onKeyInput = viewModel::onKeyInput,
                onSave = { viewModel.saveKey(provider, viewModel.keyInput) },
                onClear = { viewModel.clearKey(provider) },
                onPaste = { readClipboard(context)?.let(viewModel::onKeyInput) },
            )
            RpTextField(
                value = viewModel.modelInputs[provider].orEmpty(),
                onValueChange = { viewModel.setModel(provider, it) },
                label = stringResource(R.string.copilot_model_label),
                placeholder = state.defaultModels[provider]?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.copilot_model_placeholder_empty),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            )
            if (provider == CopilotProvider.OPENAI_COMPAT) {
                RpTextField(
                    value = viewModel.baseUrl,
                    onValueChange = viewModel::onBaseUrlInput,
                    label = stringResource(R.string.copilot_base_url_label),
                    placeholder = stringResource(R.string.copilot_base_url_placeholder),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                )
            }
            SecondaryButton(
                text = stringResource(R.string.copilot_probe),
                onClick = viewModel::probe,
                enabled = state.probe !is CopilotProbeState.Running,
                modifier = Modifier.fillMaxWidth(),
            )
            ProbeResultLine(state.probe)
        }

        // 5. 行為
        SectionLabel(text = stringResource(R.string.copilot_section_behavior))
        SwitchRow(
            title = stringResource(R.string.copilot_long_press),
            subtitle = stringResource(R.string.copilot_long_press_subtitle),
            checked = state.longPress,
            onChange = viewModel::setLongPress,
        )
        SwitchRow(
            title = stringResource(R.string.copilot_tts),
            subtitle = stringResource(R.string.copilot_tts_subtitle),
            checked = state.tts,
            onChange = viewModel::setTts,
        )

        // 5b. 攻略搜尋（docs/23/08 §3.7）：深度、英文來源、每份估價、清除攻略庫
        if (state.guideEnabled) {
            GuideSection(
                state = state,
                onDepth = viewModel::setGuideDepth,
                onEnglish = viewModel::setGuideEnglish,
                onClear = viewModel::requestClearGuides,
            )
        }

        // 6. 語音指令表
        SectionLabel(text = stringResource(R.string.copilot_section_voice))
        SettingRow(
            title = stringResource(R.string.copilot_voice_row),
            subtitle = stringResource(R.string.copilot_voice_row_subtitle),
            onClick = onOpenVoiceCommands,
            trailing = { RpChevronEndIcon() },
        )

        // 7. 本月用量（本機算，不上傳）
        SectionLabel(text = stringResource(R.string.copilot_section_usage))
        SettingRow(
            title = stringResource(R.string.copilot_usage_title),
            subtitle = stringResource(R.string.copilot_usage_subtitle),
            value = pluralStringResource(
                R.plurals.copilot_usage_value,
                state.usageCount,
                state.usageCount,
                state.usageCost,
            ),
        )
        if (state.guideEnabled || state.usageSearches > 0) {
            SettingRow(
                title = pluralStringResource(R.plurals.copilot_usage_searches, state.usageSearches, state.usageSearches),
            )
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }

    // 8. 一次性隱私說明：第一次存 key 前彈，按「我知道了」才真的存
    if (state.showPrivacyDialog) {
        RpDialog(
            title = stringResource(R.string.copilot_privacy_title),
            text = stringResource(R.string.copilot_privacy_body),
            confirmText = stringResource(R.string.copilot_privacy_ok),
            onConfirm = viewModel::acknowledgePrivacy,
            onDismissRequest = viewModel::dismissPrivacy,
            dismissText = stringResource(R.string.copilot_action_cancel),
        )
    }

    if (state.showClearGuidesDialog) {
        RpDialog(
            title = stringResource(R.string.copilot_guide_clear),
            text = stringResource(R.string.copilot_guide_clear_confirm),
            confirmText = stringResource(R.string.action_ok),
            onConfirm = viewModel::confirmClearGuides,
            onDismissRequest = viewModel::dismissClearGuides,
            dismissText = stringResource(R.string.copilot_action_cancel),
        )
    }
}

@Composable
private fun GuideSection(
    state: CopilotSettingsUiState,
    onDepth: (GuideDepth) -> Unit,
    onEnglish: (Boolean) -> Unit,
    onClear: () -> Unit,
) {
    SectionLabel(text = stringResource(R.string.copilot_section_guide))
    SettingRow(
        title = stringResource(R.string.copilot_guide_depth),
        subtitle = stringResource(R.string.copilot_guide_depth_subtitle),
    )
    val depths = GuideDepth.entries
    RpSegmented(
        segments = depths.map { RpSegment(stringResource(depthLabelOf(it))) },
        selectedIndex = depths.indexOf(state.guideDepth),
        onSelect = { onDepth(depths[it]) },
        modifier = Modifier.fillMaxWidth(),
    )
    SwitchRow(
        title = stringResource(R.string.copilot_guide_english),
        subtitle = stringResource(R.string.copilot_guide_english_subtitle),
        checked = state.guideEnglish,
        onChange = onEnglish,
    )
    // 沒選服務商就不顯示；價目表沒列（0）也不顯示，免得出現「約 0 美元」
    if (state.provider != null && state.guidePriceMicros > 0) {
        SettingRow(
            title = stringResource(R.string.copilot_guide_price),
            value = stringResource(R.string.copilot_guide_price_value, formatPrice(state.guidePriceMicros)),
        )
    }
    SettingRow(
        title = stringResource(R.string.copilot_guide_clear),
        subtitle = pluralStringResource(R.plurals.copilot_guide_clear_subtitle, state.savedGuides, state.savedGuides),
        enabled = state.savedGuides > 0,
        onClick = onClear,
    )
}

@StringRes
private fun depthLabelOf(depth: GuideDepth): Int = when (depth) {
    GuideDepth.LOW -> R.string.copilot_guide_depth_low
    GuideDepth.MEDIUM -> R.string.copilot_guide_depth_medium
    GuideDepth.HIGH -> R.string.copilot_guide_depth_high
}

@Composable
private fun ProviderCard(
    provider: CopilotProvider,
    selected: Boolean,
    priceMicros: Long,
    onSelect: () -> Unit,
    onGetKey: (String) -> Unit,
) {
    val keyUrl = keyUrlOf(provider)
    ChoiceCard(
        title = stringResource(providerTitleOf(provider)),
        description = stringResource(providerDescriptionOf(provider)),
        selected = selected,
        onClick = onSelect,
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            ) {
                Text(
                    text = if (priceMicros > 0) {
                        stringResource(R.string.copilot_price_format, formatPrice(priceMicros))
                    } else {
                        stringResource(R.string.copilot_price_unknown)
                    },
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = RemotePadTheme.colors.textMuted,
                    modifier = Modifier.weight(1f),
                )
                if (keyUrl != null) {
                    TextActionButton(text = stringResource(R.string.copilot_get_key), onClick = { onGetKey(keyUrl) })
                }
            }
        },
    )
}

@Composable
private fun KeySection(
    provider: CopilotProvider,
    state: CopilotSettingsUiState,
    keyInput: String,
    keyWarning: CopilotProvider?,
    onKeyInput: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
) {
    val status = state.keyStatus(provider)
    var reveal by rememberSaveable { mutableStateOf(false) }

    // 這裡不放 SectionLabel：輸入框自己的 label 就是「API key」，再掛一個同名的分區標題會變成兩條重複標題。
    if (status.saved) {
        SettingRow(
            title = stringResource(R.string.copilot_key_saved),
            subtitle = stringResource(R.string.copilot_key_stored_note),
            value = status.masked ?: MASK_FALLBACK,
            trailing = { TextActionButton(text = stringResource(R.string.copilot_key_clear), onClick = onClear) },
        )
    }
    RpTextField(
        value = keyInput,
        onValueChange = onKeyInput,
        label = stringResource(if (status.saved) R.string.copilot_key_label_replace else R.string.copilot_key_label),
        placeholder = stringResource(R.string.copilot_key_placeholder),
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        TextActionButton(
            text = stringResource(if (reveal) R.string.copilot_key_hide else R.string.copilot_key_show),
            onClick = { reveal = !reveal },
        )
        TextActionButton(text = stringResource(R.string.copilot_key_paste), onClick = onPaste)
        Spacer(modifier = Modifier.weight(1f))
        SecondaryButton(
            text = stringResource(R.string.copilot_key_save),
            onClick = onSave,
            enabled = keyInput.isNotBlank(),
        )
    }
    if (!status.saved) {
        HintLine(text = stringResource(R.string.copilot_key_stored_note))
    }
    keyWarning?.let { guessed ->
        WarningBanner(text = stringResource(R.string.copilot_key_warning_format, stringResource(providerShortNameOf(guessed))))
    }
}

@Composable
private fun ProbeResultLine(probe: CopilotProbeState) {
    val colors = RemotePadTheme.colors
    val (text, color) = when (probe) {
        CopilotProbeState.Idle -> return
        CopilotProbeState.Running -> stringResource(R.string.copilot_probe_running) to colors.textMuted
        is CopilotProbeState.Ok -> stringResource(R.string.copilot_probe_ok_format, probe.latencyMs, probe.reply) to colors.ready
        is CopilotProbeState.Failed -> errorText(probe.error) to colors.error
        is CopilotProbeState.Incomplete -> stringResource(
            when (probe.field) {
                CopilotField.BASE_URL -> R.string.copilot_probe_missing_base_url
                CopilotField.MODEL -> R.string.copilot_probe_missing_model
            },
        ) to colors.error
    }
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        color = color,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun errorText(error: CopilotError): String = when (error) {
    CopilotError.NoKey -> stringResource(R.string.copilot_error_no_key)
    CopilotError.Unauthorized -> stringResource(R.string.copilot_error_unauthorized)
    CopilotError.RateLimited -> stringResource(R.string.copilot_error_rate_limited)
    CopilotError.Timeout -> stringResource(R.string.copilot_error_timeout)
    CopilotError.Network -> stringResource(R.string.copilot_error_network)
    CopilotError.Refused -> stringResource(R.string.copilot_error_refused)
    is CopilotError.Server -> stringResource(R.string.copilot_error_server_format, error.status)
    is CopilotError.Malformed -> stringResource(R.string.copilot_error_malformed)
    is CopilotError.Unknown -> stringResource(R.string.copilot_error_unknown)
    // 測試連線走 Chat Completions、不帶搜尋工具，實際碰不到；給專屬文案以防之後探測改走搜尋端點
    CopilotError.SearchDisabled -> stringResource(R.string.copilot_error_search_disabled)
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingRow(
        title = title,
        subtitle = subtitle,
        onClick = { onChange(!checked) },
        trailing = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

@Composable
private fun BodyLine(text: String) {
    Text(
        text = text,
        style = RemotePadTheme.type.body.localized(),
        color = RemotePadTheme.colors.textSecondary,
    )
}

@Composable
private fun HintLine(text: String) {
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@StringRes
private fun providerTitleOf(provider: CopilotProvider): Int = when (provider) {
    CopilotProvider.ANTHROPIC -> R.string.copilot_provider_anthropic
    CopilotProvider.GOOGLE -> R.string.copilot_provider_google
    CopilotProvider.DEEPSEEK -> R.string.copilot_provider_deepseek
    CopilotProvider.OPENAI_COMPAT -> R.string.copilot_provider_openai
}

@StringRes
private fun providerDescriptionOf(provider: CopilotProvider): Int = when (provider) {
    CopilotProvider.ANTHROPIC -> R.string.copilot_provider_anthropic_desc
    CopilotProvider.GOOGLE -> R.string.copilot_provider_google_desc
    CopilotProvider.DEEPSEEK -> R.string.copilot_provider_deepseek_desc
    CopilotProvider.OPENAI_COMPAT -> R.string.copilot_provider_openai_desc
}

@StringRes
private fun providerShortNameOf(provider: CopilotProvider): Int = when (provider) {
    CopilotProvider.ANTHROPIC -> R.string.copilot_provider_short_anthropic
    CopilotProvider.GOOGLE -> R.string.copilot_provider_short_google
    CopilotProvider.DEEPSEEK -> R.string.copilot_provider_short_deepseek
    CopilotProvider.OPENAI_COMPAT -> R.string.copilot_provider_short_openai
}

/** 申請 key 的頁面；OpenAI 相容端點各家不同，不放連結。 */
private fun keyUrlOf(provider: CopilotProvider): String? = when (provider) {
    CopilotProvider.ANTHROPIC -> "https://console.anthropic.com/settings/keys"
    CopilotProvider.GOOGLE -> "https://aistudio.google.com/apikey"
    CopilotProvider.DEEPSEEK -> "https://platform.deepseek.com/api_keys"
    CopilotProvider.OPENAI_COMPAT -> null
}

/** 單次提問多半不到一美分（攻略多半幾美分）：小於 0.01 時保留四位小數並去掉尾端的 0，否則兩位。 */
private fun formatPrice(micros: Long): String {
    val dollars = micros / 1e6
    return if (dollars < 0.01) {
        String.format(Locale.getDefault(), "%.4f", dollars).trimEnd('0').trimEnd('.', ',')
    } else {
        String.format(Locale.getDefault(), "%.2f", dollars)
    }
}

private fun openInCustomTab(context: Context, url: String) {
    val uri = Uri.parse(url)
    runCatching { CustomTabsIntent.Builder().build().launchUrl(context, uri) }
        .recoverCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun readClipboard(context: Context): String? = runCatching {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching null
    manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
}.getOrNull()?.takeIf { it.isNotEmpty() }

private const val MASK_FALLBACK = "••••"
