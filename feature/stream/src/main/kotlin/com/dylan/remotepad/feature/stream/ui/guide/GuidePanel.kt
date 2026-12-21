package com.dylan.remotepad.feature.stream.ui.guide

import android.content.ClipData
import android.graphics.Color as AndroidColor
import android.text.format.DateUtils
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dylan.remotepad.core.copilot.gate.CopilotAvailability
import com.dylan.remotepad.core.copilot.guide.GuideMarkdown
import com.dylan.remotepad.core.copilot.guide.GuideSource
import com.dylan.remotepad.core.copilot.guide.GuideSummary
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpCloseIcon
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.findActivity
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R
import com.dylan.remotepad.feature.stream.session.GuideUiState
import com.dylan.remotepad.feature.stream.ui.copilot.CloseButton
import com.dylan.remotepad.feature.stream.ui.copilot.CopilotScreenIcon
import com.dylan.remotepad.feature.stream.ui.copilot.HoldMicButton
import com.dylan.remotepad.feature.stream.ui.copilot.errorTextRes
import com.dylan.remotepad.feature.stream.ui.copilot.needsSettings
import com.dylan.remotepad.feature.stream.ui.copilot.swallowTouches
import java.net.URI
import java.text.NumberFormat
import java.util.Currency
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 「已複製」停留多久。 */
private const val COPIED_MILLIS = 2_000L

/** 底 `surfaceElevated` 的不透明度：要讀字，比快捷面板的 0.92 再實一點（docs/23/08 §2.2）。 */
private const val PANEL_ALPHA = 0.96f

/** 面板關掉時要還原的 softInputMode：unspecified 換成系統原本替這個視窗選的 pan，其餘位元照舊。 */
private fun restoredSoftInputMode(previous: Int): Int {
    val mask = WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
    return if (previous and mask == WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED) {
        (previous and mask.inv()) or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
    } else {
        previous
    }
}

/**
 * 串流頁右側的攻略面板（docs/23/08 §2.2）。
 *
 * - 寬度由呼叫端算好（`min(440dp, 畫面寬 × 0.45)`），全高；整個面板吃掉觸控，不漏到根節點的點擊與長按。
 *   左側畫面照常可操作，所以**不**放透明關閉區：關閉只靠表頭 ✕、返回鍵、HUD 鍵。
 * - 邊襯只避讓右側與上下的挖孔（同快捷面板，實機修正過的做法）；底部追問列另外避讓鍵盤。
 * - 目前分頁整份可捲動，追問列固定在底部；最近分頁是 LazyColumn，按遊戲分組。
 */
@Composable
internal fun GuidePanel(
    state: GuideUiState,
    width: Dp,
    onClose: () -> Unit,
    onTab: (GuideUiState.Tab) -> Unit,
    onGameName: (String) -> Unit,
    onTopic: (String) -> Unit,
    onQuickTopic: (String) -> Unit,
    /** 「重新判斷」：再看一次畫面認遊戲、換一批預設主題。 */
    onRefreshSuggestions: () -> Unit,
    onSearch: () -> Unit,
    onCancel: () -> Unit,
    onToggleStep: (Int) -> Unit,
    onSelectVersion: (Int) -> Unit,
    /** 回傳要複製的純文字。 */
    onCopy: () -> String,
    /** 點開來源或內文連結：呼叫端負責壓住自動 PiP、埋點與開外部瀏覽器。 */
    onOpenUrl: (String) -> Unit,
    onFollowUpText: (String) -> Unit,
    onAttachFrame: (Boolean) -> Unit,
    onSendFollowUp: () -> Unit,
    onOpenRecent: (String) -> Unit,
    onDeleteGuide: (String) -> Unit,
    onOpenSettings: () -> Unit,
    /** 畫不畫按住說話鍵（有辨識服務且沒拒絕麥克風）。 */
    voiceEnabled: Boolean,
    listening: Boolean,
    partialText: String,
    noSpeech: Boolean,
    /** 按住說話鍵按下前先記住目標欄位（主題或追問），辨識結果照它分流。 */
    onVoiceTarget: (GuideUiState.VoiceTarget) -> Unit,
    onMicDown: () -> Unit,
    onMicUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val voice = PanelVoice(
        enabled = voiceEnabled,
        listening = listening,
        partialText = partialText,
        noSpeech = noSpeech,
        target = state.voiceTarget,
        onDown = { target ->
            onVoiceTarget(target)
            onMicDown()
        },
        onUp = onMicUp,
    )
    /*
     * 鍵盤避讓只靠面板自己的 ime 內距。視窗沒設 windowSoftInputMode 時系統對 Compose 視窗走 pan，
     * 兩者疊加會把整個視窗連同串流畫面往上推、再墊一次鍵盤高度，追問列頂到螢幕上緣、
     * 面板內容全被推出畫面（實機）。面板在畫面上時改 adjustResize，離開時還原。
     * 原值是 unspecified 時要明確還原成 pan：ViewRootImpl 收到 unspecified 會沿用當下的 adjust，
     * 等於停在 resize，其他靠 pan 避讓鍵盤的輸入頁就會被蓋住。
     */
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity?.window
        val previous = window?.attributes?.softInputMode
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose {
            if (previous != null) window?.setSoftInputMode(restoredSoftInputMode(previous))
        }
    }
    Column(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .swallowTouches()
            .background(colors.surfaceElevated.copy(alpha = PANEL_ALPHA))
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Vertical))
            // 兩個分頁共用：輸入框聚焦時捲動區縮到鍵盤上方，表頭與追問列都留在畫面裡
            .windowInsetsPadding(WindowInsets.ime)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 表頭：標題、關閉；底下一列分頁切換
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.copilot_guide_title),
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            CloseButton(onClick = onClose)
        }
        RpSegmented(
            segments = listOf(
                RpSegment(stringResource(R.string.copilot_guide_tab_current)),
                RpSegment(stringResource(R.string.copilot_guide_tab_recent)),
            ),
            selectedIndex = state.tab.ordinal,
            onSelect = { onTab(GuideUiState.Tab.entries[it]) },
            modifier = Modifier.padding(end = 8.dp),
        )

        when (state.tab) {
            GuideUiState.Tab.CURRENT -> {
                CurrentTab(
                    state = state,
                    onGameName = onGameName,
                    onTopic = onTopic,
                    onQuickTopic = onQuickTopic,
                    onRefreshSuggestions = onRefreshSuggestions,
                    onSearch = onSearch,
                    onCancel = onCancel,
                    onToggleStep = onToggleStep,
                    onSelectVersion = onSelectVersion,
                    onCopy = onCopy,
                    onOpenUrl = onOpenUrl,
                    onOpenSettings = onOpenSettings,
                    voice = voice,
                    modifier = Modifier.weight(1f),
                )
                if (state.guide != null) {
                    FollowUpBar(
                        voice = voice,
                        text = state.followUpText,
                        attachFrame = state.attachFrame,
                        enabled = !state.busy && state.availability == CopilotAvailability.READY,
                        onText = onFollowUpText,
                        onAttachFrame = onAttachFrame,
                        onSend = onSendFollowUp,
                    )
                }
            }

            GuideUiState.Tab.RECENT -> RecentTab(
                recent = state.recent,
                enabled = !state.busy,
                onOpen = onOpenRecent,
                onDelete = onDeleteGuide,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CurrentTab(
    state: GuideUiState,
    onGameName: (String) -> Unit,
    onTopic: (String) -> Unit,
    onQuickTopic: (String) -> Unit,
    onRefreshSuggestions: () -> Unit,
    onSearch: () -> Unit,
    onCancel: () -> Unit,
    onToggleStep: (Int) -> Unit,
    onSelectVersion: (Int) -> Unit,
    onCopy: () -> String,
    onOpenUrl: (String) -> Unit,
    onOpenSettings: () -> Unit,
    voice: PanelVoice,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(end = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.availability == CopilotAvailability.NO_KEY && state.error == null) {
            ErrorBlock(textRes = R.string.copilot_bar_error_no_key, settings = true, onOpenSettings = onOpenSettings)
        }

        // 主題區
        RpTextField(
            value = state.gameName,
            onValueChange = onGameName,
            label = stringResource(R.string.copilot_guide_game_hint),
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        RpTextField(
            value = state.topic,
            onValueChange = onTopic,
            label = stringResource(R.string.copilot_guide_topic_hint),
            placeholder = voice.listeningText(GuideUiState.VoiceTarget.TOPIC),
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        )
        NoSpeechLine(voice, GuideUiState.VoiceTarget.TOPIC)
        QuickTopics(state = state, onQuickTopic = onQuickTopic, onRefresh = onRefreshSuggestions)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (state.busy) {
                SecondaryButton(
                    text = stringResource(R.string.copilot_guide_cancel),
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
            } else {
                PrimaryButton(
                    text = stringResource(R.string.copilot_guide_search),
                    onClick = onSearch,
                    enabled = state.topic.isNotBlank() && state.availability == CopilotAvailability.READY,
                    modifier = Modifier.weight(1f),
                )
                // 主題列的按住說話：結果填進主題欄，不自動搜
                if (voice.enabled) VoiceKey(voice, GuideUiState.VoiceTarget.TOPIC)
            }
        }

        if (state.busy) Progress(state)

        state.error?.let { error ->
            ErrorBlock(textRes = errorTextRes(error), settings = error.needsSettings(), onOpenSettings = onOpenSettings)
        }

        GuideCard(
            state = state,
            onToggleStep = onToggleStep,
            onSelectVersion = onSelectVersion,
            onCopy = onCopy,
            onOpenUrl = onOpenUrl,
        )

        Text(
            text = stringResource(R.string.copilot_guide_disclaimer),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textMuted,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * 快捷主題：模型看畫面給的（docs/23/08 §2.2.1），還沒有或失敗時退回五個通用主題。
 * 判斷中只顯示一行進度，不先擺通用晶片再整排換掉（會跳）。尾端「重新判斷」換一批。
 */
@Composable
private fun QuickTopics(state: GuideUiState, onQuickTopic: (String) -> Unit, onRefresh: () -> Unit) {
    val colors = RemotePadTheme.colors
    if (state.suggestPhase == GuideUiState.SuggestPhase.LOADING) {
        Row(
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(RemotePadDimens.iconRow),
                color = colors.primary,
                strokeWidth = 2.dp,
            )
            Text(
                text = stringResource(R.string.copilot_guide_suggest_loading),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textSecondary,
            )
        }
        return
    }
    val topics = state.suggestedTopics.ifEmpty {
        listOf(
            stringResource(R.string.copilot_guide_quick_boss),
            stringResource(R.string.copilot_guide_quick_stuck),
            stringResource(R.string.copilot_guide_quick_collect),
            stringResource(R.string.copilot_guide_quick_build),
            stringResource(R.string.copilot_guide_quick_start),
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        topics.forEach { topic ->
            GuideChip(text = topic, selected = false, enabled = !state.busy, onClick = { onQuickTopic(topic) }, maxLines = 2)
        }
        if (state.availability == CopilotAvailability.READY) {
            GuideChip(
                text = stringResource(R.string.copilot_guide_suggest_refresh),
                selected = false,
                enabled = true,
                onClick = onRefresh,
                muted = true,
            )
        }
    }
}

/** 進度：搜尋一條一行；首字到了收成「已搜尋 N 次 · 秒數」。搜尋行是 Polite live region，秒數不是（不然每秒唸一次）。 */
@Composable
private fun Progress(state: GuideUiState) {
    val colors = RemotePadTheme.colors
    val small = RemotePadTheme.type.bodySmall.localized()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(RemotePadDimens.iconRow),
                color = colors.primary,
                strokeWidth = 2.dp,
            )
            val elapsed = stringResource(R.string.copilot_guide_elapsed, state.elapsedSec)
            val price = rememberPrice(state.priceMicros)
            Text(
                text = if (price != null) "$elapsed · ≈ $price" else elapsed,
                style = small,
                color = colors.textSecondary,
            )
        }
        Column(
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when {
                state.phase == GuideUiState.Phase.WRITING && state.searches.isNotEmpty() -> Text(
                    text = pluralStringResource(R.plurals.copilot_guide_searched_count, state.searches.size, state.searches.size),
                    style = small,
                    color = colors.textSecondary,
                )

                state.phase == GuideUiState.Phase.SEARCHING && state.searches.isEmpty() -> Text(
                    text = stringResource(R.string.copilot_guide_searching),
                    style = small,
                    color = colors.textSecondary,
                )

                state.phase == GuideUiState.Phase.SEARCHING -> state.searches.forEach { query ->
                    Text(
                        text = if (query != null) {
                            stringResource(R.string.copilot_guide_searching_query, query)
                        } else {
                            stringResource(R.string.copilot_guide_searching)
                        },
                        style = small,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                else -> Unit
            }
        }
    }
}

/** 估價：美元，照語系格式化；0 不顯示。 */
@Composable
private fun rememberPrice(micros: Long): String? {
    val locale = LocalConfiguration.current.locales[0]
    return remember(micros, locale) {
        if (micros <= 0L) {
            null
        } else {
            NumberFormat.getCurrencyInstance(locale).apply {
                currency = Currency.getInstance("USD")
                maximumFractionDigits = 3
            }.format(micros / 1_000_000.0)
        }
    }
}

@Composable
private fun ErrorBlock(textRes: Int, settings: Boolean, onOpenSettings: () -> Unit) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.errorContainer, shapes.panel)
            .border(shapes.hairline, colors.error, shapes.panel)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(textRes),
            style = RemotePadTheme.type.body.localized(),
            color = colors.text,
        )
        if (settings) {
            TextActionButton(text = stringResource(R.string.copilot_open_settings), onClick = onOpenSettings)
        }
    }
}

/** 攻略卡：知識模式警示、版本切換、Markdown、複製、來源、Search Suggestions、短答。 */
@Composable
private fun ColumnScope.GuideCard(
    state: GuideUiState,
    onToggleStep: (Int) -> Unit,
    onSelectVersion: (Int) -> Unit,
    onCopy: () -> String,
    onOpenUrl: (String) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val guide = state.guide
    val version = state.shownVersion
    if (state.blocks.isEmpty() && guide == null) return

    if (!state.searched && state.blocks.isNotEmpty()) {
        Text(
            text = stringResource(R.string.copilot_guide_plain_notice),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary,
            modifier = Modifier
                .fillMaxWidth()
                .border(shapes.hairline, colors.outline, shapes.small)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }

    if (!state.streamingMain && guide != null && guide.versions.size > 1) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            guide.versions.indices.forEach { i ->
                GuideChip(
                    text = stringResource(R.string.copilot_guide_version, i + 1),
                    selected = i == state.versionIndex,
                    enabled = true,
                    onClick = { onSelectVersion(i) },
                )
            }
        }
    }

    if (state.blocks.isNotEmpty()) {
        GuideMarkdownView(
            blocks = state.blocks,
            checked = if (state.stepsEditable) guide?.checkedSteps.orEmpty() else emptySet(),
            stepsIndex = if (state.stepsEditable) state.stepsIndex else -1,
            onToggleStep = if (state.stepsEditable) onToggleStep else null,
            onOpenUrl = onOpenUrl,
        )
    }

    if (state.searchIncomplete && !state.busy && guide != null && state.versionIndex == guide.versions.lastIndex) {
        Text(
            text = stringResource(R.string.copilot_guide_search_incomplete),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textMuted,
        )
    }

    if (version == null || guide == null) return

    CopyButton(onCopy = onCopy)

    if (version.sources.isNotEmpty()) {
        SectionLabel(text = stringResource(R.string.copilot_guide_sources), modifier = Modifier.padding(top = 4.dp))
        version.sources.forEach { source -> SourceRow(source = source, onOpenUrl = onOpenUrl) }
    }
    version.searchSuggestionsHtml?.let { html -> SearchSuggestions(html = html, onOpenUrl = onOpenUrl) }

    // 短答：一問一答一列列掛在攻略下方
    guide.followUps.forEach { followUp ->
        FollowUpItem(question = followUp.question, answer = followUp.answer, onOpenUrl = onOpenUrl)
    }
    val pending = state.pendingQuestion
    if (state.busy && state.streamingIsFollowUp && pending != null) {
        FollowUpItem(question = pending, answer = state.streamingMarkdown, onOpenUrl = onOpenUrl)
    }
}

@Composable
private fun CopyButton(onCopy: () -> String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    TextActionButton(
        text = stringResource(if (copied) R.string.copilot_guide_copied else R.string.copilot_guide_copy),
        onClick = {
            val text = onCopy()
            if (text.isNotBlank()) {
                scope.launch {
                    runCatching { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("guide", text))) }
                    copied = true
                }
            }
        },
    )
}

@Composable
private fun SourceRow(source: GuideSource, onOpenUrl: (String) -> Unit) {
    val colors = RemotePadTheme.colors
    val host = remember(source.url) { hostOf(source.url) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onOpenUrl(source.url) }
            .padding(vertical = 4.dp),
    ) {
        Text(
            text = source.title ?: host,
            style = RemotePadTheme.type.body.localized(),
            color = colors.primaryBright,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (source.title != null) {
            Text(
                text = host,
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun hostOf(url: String): String =
    runCatching { URI(url).host?.removePrefix("www.") }.getOrNull()?.takeIf { it.isNotBlank() } ?: url

/**
 * Google 服務商的 Search Suggestions 元件（docs/23/08 §3.2 合規要求原樣顯示）。
 * 不開 JavaScript；點連結攔下來交給外部瀏覽器，不在面板裡導頁。
 */
@Composable
private fun SearchSuggestions(html: String, onOpenUrl: (String) -> Unit) {
    val openUrl by rememberUpdatedState(onOpenUrl)
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                settings.javaScriptEnabled = false
                setBackgroundColor(AndroidColor.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        request?.url?.toString()?.let { openUrl(it) }
                        return true
                    }
                }
            }
        },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SUGGESTIONS_MIN_HEIGHT, max = SUGGESTIONS_MAX_HEIGHT),
    )
}

private val SUGGESTIONS_MIN_HEIGHT = 48.dp
private val SUGGESTIONS_MAX_HEIGHT = 80.dp

@Composable
private fun FollowUpItem(question: String, answer: String, onOpenUrl: (String) -> Unit) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val blocks = remember(answer) { if (answer.isBlank()) emptyList() else GuideMarkdown.parse(answer) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface.copy(alpha = 0.6f), shapes.small)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = question,
            style = RemotePadTheme.type.body.localized().copy(fontWeight = FontWeight.Bold),
            color = colors.text,
        )
        if (blocks.isEmpty()) {
            Text(text = "…", style = RemotePadTheme.type.body.localized(), color = colors.textMuted)
        } else {
            GuideMarkdownView(blocks = blocks, checked = emptySet(), stepsIndex = -1, onToggleStep = null, onOpenUrl = onOpenUrl)
        }
    }
}

/** 快捷主題與版本切換共用的小晶片；[muted] 是「重新判斷」這類動作晶片，字用次要色和主題晶片分開。 */
@Composable
private fun GuideChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    maxLines: Int = 1,
    muted: Boolean = false,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = RemotePadDimens.chipHeight + 8.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .background(if (selected) colors.primaryContainer else colors.surface, shapes.small)
            .border(shapes.hairline, if (selected) colors.primary else colors.outline, shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = RemotePadTheme.type.bodySmall.localized(),
            color = when {
                selected -> colors.primaryBright
                muted -> colors.textSecondary
                else -> colors.text
            },
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 底部追問列：上面一列「附上目前畫面」開關，下面輸入框與送出；鍵盤由面板根節點避讓。 */
@Composable
private fun FollowUpBar(
    voice: PanelVoice,
    text: String,
    attachFrame: Boolean,
    enabled: Boolean,
    onText: (String) -> Unit,
    onAttachFrame: (Boolean) -> Unit,
    onSend: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(modifier = Modifier.fillMaxWidth()) {
    AttachFrameRow(checked = attachFrame, onChange = onAttachFrame)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 追問列的按住說話：結果直接當追問送出
        if (voice.enabled && enabled) VoiceKey(voice, GuideUiState.VoiceTarget.FOLLOW_UP)
        Box(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 40.dp)
                .background(colors.surface, shapes.field)
                .border(shapes.hairline, colors.outline, shapes.field)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (text.isEmpty()) {
                val heard = voice.listeningText(GuideUiState.VoiceTarget.FOLLOW_UP)
                Text(
                    text = heard ?: stringResource(R.string.copilot_guide_followup_hint),
                    style = RemotePadTheme.type.body.localized(),
                    color = if (heard != null) colors.primaryBright else colors.textMuted,
                    maxLines = 1,
                    // 一邊說一邊長：留最新的那一段
                    overflow = if (heard != null) TextOverflow.StartEllipsis else TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = text,
                onValueChange = onText,
                maxLines = 3,
                textStyle = RemotePadTheme.type.body.localized().copy(color = colors.text),
                cursorBrush = SolidColor(colors.primaryBright),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (enabled) onSend() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        TextActionButton(
            text = stringResource(R.string.copilot_guide_send),
            onClick = onSend,
            enabled = enabled && text.isNotBlank(),
        )
    }
    NoSpeechLine(voice, GuideUiState.VoiceTarget.FOLLOW_UP)
    }
}

/**
 * 「附上目前畫面」：圖示＋文字＋開關一整列，點哪裡都切換（原本輸入框右側只有一個螢幕圖示，看不出用途）。
 * 開關本身不收點擊，交給整列的 toggleable，TalkBack 唸成一個開關。
 */
@Composable
private fun AttachFrameRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = RemotePadTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(end = 8.dp, top = 2.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CopilotScreenIcon(color = if (checked) colors.primaryBright else colors.textSecondary)
        Text(
            text = stringResource(R.string.copilot_guide_attach_frame),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = if (checked) colors.text else colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** 面板裡兩顆按住說話鍵共用的語音狀態（docs/23/08 §2.3）。 */
private class PanelVoice(
    val enabled: Boolean,
    val listening: Boolean,
    val partialText: String,
    val noSpeech: Boolean,
    val target: GuideUiState.VoiceTarget?,
    val onDown: (GuideUiState.VoiceTarget) -> Unit,
    val onUp: () -> Unit,
) {
    /** 這一欄正在聽時的 placeholder：辨識到一半的文字，還沒有字就是「正在聽…」；不是這一欄回 null。 */
    @Composable
    fun listeningText(field: GuideUiState.VoiceTarget): String? {
        if (!listening || target != field) return null
        return partialText.takeIf { it.isNotBlank() } ?: stringResource(R.string.copilot_prompt_listening)
    }
}

@Composable
private fun VoiceKey(voice: PanelVoice, target: GuideUiState.VoiceTarget) {
    HoldMicButton(
        listening = voice.listening && voice.target == target,
        onDown = { voice.onDown(target) },
        onUp = voice.onUp,
    )
}

/** 上一段語音沒聽到：在按的那一欄下面提示一行。 */
@Composable
private fun NoSpeechLine(voice: PanelVoice, field: GuideUiState.VoiceTarget) {
    if (!voice.enabled || !voice.noSpeech || voice.listening || voice.target != field) return
    Text(
        text = stringResource(R.string.copilot_prompt_no_speech),
        style = RemotePadTheme.type.bodySmall.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = Modifier.padding(top = 2.dp),
    )
}

/** 最近分頁：本機攻略庫按遊戲分組；點開重看（不發請求），尾端 ✕ 刪除。 */
@Composable
private fun RecentTab(
    recent: List<GuideSummary>,
    enabled: Boolean,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    if (recent.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth().padding(end = 8.dp, top = 16.dp)) {
            Text(
                text = stringResource(R.string.copilot_guide_recent_empty),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textMuted,
            )
        }
        return
    }
    val unknown = stringResource(R.string.copilot_guide_unknown_game)
    // 依遊戲分組：組的順序跟著組內最新那份走（summaries 本來就由新到舊）
    val groups = remember(recent, unknown) {
        recent.groupBy { it.gameName?.takeIf(String::isNotBlank) ?: unknown }.entries.toList()
    }
    val now = remember(recent) { System.currentTimeMillis() }
    LazyColumn(modifier = modifier.fillMaxWidth().padding(end = 4.dp)) {
        groups.forEach { (game, list) ->
            item(key = "h:$game") {
                SectionLabel(text = game, modifier = Modifier.padding(top = 8.dp))
            }
            items(list, key = { it.id }) { summary ->
                RecentRow(summary = summary, now = now, enabled = enabled, onOpen = onOpen, onDelete = onDelete)
            }
        }
    }
}

@Composable
private fun RecentRow(
    summary: GuideSummary,
    now: Long,
    enabled: Boolean,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val deleteLabel = stringResource(R.string.copilot_guide_delete)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, role = Role.Button) { onOpen(summary.id) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(
                text = summary.topic,
                style = RemotePadTheme.type.body.localized(),
                color = colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = DateUtils.getRelativeTimeSpanString(summary.updatedAt, now, DateUtils.MINUTE_IN_MILLIS).toString(),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )
        }
        Box(
            modifier = Modifier
                .size(RemotePadDimens.minTouch)
                .clickable(role = Role.Button) { onDelete(summary.id) }
                .semantics { contentDescription = deleteLabel },
            contentAlignment = Alignment.Center,
        ) {
            RpCloseIcon(color = colors.textMuted)
        }
    }
}
