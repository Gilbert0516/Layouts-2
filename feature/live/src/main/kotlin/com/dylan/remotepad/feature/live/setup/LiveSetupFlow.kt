package com.dylan.remotepad.feature.live.setup

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.PreflightWarning
import com.dylan.remotepad.core.live.platform.KeyAccess
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import com.dylan.remotepad.core.live.platform.ProbeOutcome
import com.dylan.remotepad.core.live.platform.PublishErrorAdvice
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.StepIndicator
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.WarningBanner
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.broadcast.BroadcastFields
import com.dylan.remotepad.feature.live.login.LoginPanel
import com.dylan.remotepad.feature.live.model.KeyAccessNote
import com.dylan.remotepad.feature.live.model.KeyLifeNote
import com.dylan.remotepad.feature.live.model.KeyNoteRules
import com.dylan.remotepad.feature.live.model.KeyNotes
import com.dylan.remotepad.feature.live.model.PlanRules
import com.dylan.remotepad.feature.live.model.QualityRules
import com.dylan.remotepad.feature.live.model.SetupEntry
import com.dylan.remotepad.feature.live.model.SetupStep
import com.dylan.remotepad.feature.live.model.UrlProblem
import com.dylan.remotepad.feature.live.panel.LivePanelViewModel
import com.dylan.remotepad.feature.live.panel.SceneSettingsContent
import com.dylan.remotepad.feature.live.ui.ChevronStartIcon
import com.dylan.remotepad.feature.live.ui.EyeIcon
import com.dylan.remotepad.feature.live.ui.ExternalIcon
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveCard
import com.dylan.remotepad.feature.live.ui.LiveIconButton
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle
import com.dylan.remotepad.feature.live.ui.LiveToggleRow
import com.dylan.remotepad.feature.live.ui.QrScanResult
import com.dylan.remotepad.feature.live.ui.displayName
import com.dylan.remotepad.feature.live.ui.label
import com.dylan.remotepad.feature.live.ui.openWebPage
import com.dylan.remotepad.feature.live.ui.qrScanAvailable
import com.dylan.remotepad.feature.live.ui.startQrScan
import com.dylan.remotepad.feature.live.ui.stringByName
import java.util.Locale

/**
 * 開播設定流程（docs/28 §4.2）：首頁全頁、直播面板、導播台共用。
 *
 * 目標是「第一次用、沒碰過 OBS 的主機玩家三步內開播」，所以：
 * - 選項卡片點下去就前進，不用再按一次「下一步」；
 * - 教程就在填金鑰那一頁上半，預設展開，不用跳出去找（docs/28 §4 開頭的原則）；
 * - 已經存過的目的地放在最上面，點了直接到最後一步。
 *
 * @param entry 決定有沒有第 0 步（只有首頁有）
 * @param onReady 使用者按了「開播」；外層決定 arm 後導去串流頁，還是直接 start
 * @param onExit 在第一步按返回
 * @param fillHeight true 時自己佔滿外層給的高度並在內部捲動；外層本身會捲動（導播台）時傳 false
 * @param onFinished 「新增目的地」（[SetupEntry.MANAGE]）存好了，外層關掉流程（docs/33 §4.7）；其他入口不會呼叫
 * @param hasHost 首頁進來時有沒有主機（docs/38 B5）。沒有的話最後一步不開播，改成存好設定後
 *   呼叫 [onSetupHost] 去設定主機；只有 [SetupEntry.HOME] 看這個值，其他入口一定是在串流裡，視為有主機
 * @param onSetupHost 沒有主機時最後一步的「設定主機」
 */
@Composable
fun LiveSetupFlow(
    entry: SetupEntry,
    onReady: (LivePlan) -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    fillHeight: Boolean = true,
    onFinished: () -> Unit = {},
    hasHost: Boolean = true,
    onSetupHost: () -> Unit = {},
    viewModel: LiveSetupViewModel = hiltViewModel(key = "live_setup_${entry.name.lowercase(Locale.ROOT)}"),
) {
    LaunchedEffect(entry) { viewModel.configure(entry) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val motion = RemotePadTheme.motion
    val latestFinished by rememberUpdatedState(onFinished)
    LaunchedEffect(state.finished) {
        if (state.finished) {
            // 先收掉旗標：下次打開「新增」時第一幀拿到的舊狀態才不會又馬上關掉
            viewModel.finishHandled()
            latestFinished()
        }
    }

    BackHandler(enabled = state.canGoBack) { viewModel.back() }
    // 只有首頁全頁可能沒有主機；面板與導播台都是串流中打開的
    val noHost = entry == SetupEntry.HOME && !hasHost

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 首頁全頁與「新增目的地」頁的第一步不畫：頂欄已經有返回，兩顆返回並排只會讓人猜哪顆是哪顆
            if (state.canGoBack || (entry != SetupEntry.HOME && !entry.manageOnly)) {
                LiveIconButton(
                    contentDescription = stringResource(R.string.live_step_back_cd),
                    onClick = { if (!viewModel.back()) onExit() },
                ) {
                    ChevronStartIcon(color = RemotePadTheme.colors.textSecondary)
                }
            }
            StepIndicator(
                currentStep = state.indicatorStep,
                totalSteps = state.totalSteps,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            // 光看格數不知道自己在哪一步：旁邊補一句「第 x 步，共 y 步」（字串沿用共用元件的無障礙說明）
            Text(
                text = stringResource(com.dylan.remotepad.core.ui.R.string.rp_step_of, state.indicatorStep, state.totalSteps),
                style = RemotePadTheme.type.label.localized(),
                color = RemotePadTheme.colors.textSecondary,
                maxLines = 1,
            )
        }

        val body: @Composable ColumnScope.() -> Unit = {
            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    fadeIn(tween(motion.stepMillis)) togetherWith fadeOut(tween(motion.stepMillis / 2))
                },
                label = "liveSetupStep",
            ) { step ->
                Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                    when (step) {
                        SetupStep.MODE -> ModeStep(onChoose = viewModel::chooseMode)
                        SetupStep.PLATFORM -> PlatformStep(
                            entry = entry,
                            state = state,
                            settings = settings,
                            onPlatform = viewModel::choosePlatform,
                            onSaved = viewModel::chooseSaved,
                            onEditSaved = { viewModel.editSaved(it) },
                            onDeleteSaved = viewModel::deleteSaved,
                            onRecordOnly = viewModel::chooseRecordOnly,
                        )
                        SetupStep.KEY -> KeyStep(state = state, viewModel = viewModel)
                        SetupStep.CHECK -> {
                            // 沒主機時頂部先講清楚：平台與金鑰已經存好，下一步是設定主機（docs/38 B5）
                            if (noHost) NoteBlock(stringResource(R.string.live_setup_no_host_note))
                            CheckStep(
                                state = state,
                                settings = settings,
                                viewModel = viewModel,
                                onOpenPaywall = onOpenPaywall,
                            )
                        }
                    }
                }
            }
        }
        if (fillHeight) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
                content = body,
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
                content = body,
            )
        }

        // 底部主按鈕：只有第 2、3 步有。第 0、1 步點卡片就前進
        val latestReady by rememberUpdatedState(onReady)
        val latestSetupHost by rememberUpdatedState(onSetupHost)
        when (state.step) {
            // 一鍵登入時沒有「下一步」：登入成功就自己進第 3 步
            SetupStep.KEY -> if (!state.showLogin) {
                // 新增的目的地以畫面上的平台名存（custom 那格是翻譯過的字，不是目錄寫死的英文）
                val label = state.platform?.displayName()
                PrimaryButton(
                    // 「新增目的地」這一步就是最後一步：存好就回目的地頁
                    text = stringResource(if (entry.manageOnly) R.string.live_action_save else R.string.live_action_next),
                    onClick = { viewModel.saveKey(label) },
                    enabled = !state.saving,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                )
            }
            // 沒主機：存好設定（含一鍵開播要用的上次目的地）後去設定主機，不開播（docs/38 B5）
            SetupStep.CHECK if noHost -> PrimaryButton(
                text = stringResource(R.string.live_setup_no_host_action),
                onClick = { viewModel.saveForLater { latestSetupHost() } },
                enabled = !state.goingLive,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            )
            SetupStep.CHECK -> PrimaryButton(
                text = stringResource(
                    when {
                        state.goingLive -> R.string.live_check_going_live
                        state.recordOnly -> R.string.live_action_start_recording
                        else -> R.string.live_action_go_live
                    },
                ),
                onClick = { viewModel.goLive { plan -> latestReady(plan) } },
                enabled = !state.preflightRunning && !state.goingLive,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            )
            else -> Unit
        }
    }
}

// ---- 第 0 步 ----

/**
 * 兩張卡是按鈕，點了就進下一步，所以不畫選中態：以前上卡預設帶選中框、頁面又沒有「下一步」鍵，
 * 使用者會以為已經選好、低頭找按鈕。電視卡的標題也不再掛模式名（兩種都在直播，只給一邊掛「直播模式」會誤導），
 * 接手把與耳機的提示移到選了之後才出現的地方（開播前檢查、導播台的接手把卡、音訊分頁）。
 */
@Composable
private fun ModeStep(onChoose: (Boolean) -> Unit) {
    StepTitle(stringResource(R.string.live_mode_title))
    LiveBodyText(stringResource(R.string.live_mode_body))
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val phone: @Composable (Modifier) -> Unit = { m ->
            LiveCard(onClick = { onChoose(false) }, modifier = m) {
                PhonePlayIllustration()
                CardTitle(stringResource(R.string.live_mode_phone_title))
                LiveBodyText(stringResource(R.string.live_mode_phone_body), muted = false)
            }
        }
        val tv: @Composable (Modifier) -> Unit = { m ->
            LiveCard(onClick = { onChoose(true) }, modifier = m) {
                TvPlayIllustration()
                CardTitle(stringResource(R.string.live_mode_tv_title))
                LiveBodyText(stringResource(R.string.live_mode_tv_body), muted = false)
            }
        }
        if (maxWidth >= TWO_COLUMN_MIN) {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            ) {
                phone(Modifier.weight(1f).fillMaxHeight())
                tv(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                phone(Modifier.fillMaxWidth())
                tv(Modifier.fillMaxWidth())
            }
        }
    }
}

// ---- 第 1 步 ----

@Composable
private fun PlatformStep(
    entry: SetupEntry,
    state: LiveSetupUiState,
    settings: LiveSettings,
    onPlatform: (PlatformEntry) -> Unit,
    onSaved: (SavedDestinationUi) -> Unit,
    onEditSaved: (SavedDestinationUi) -> Unit,
    onDeleteSaved: (SavedDestinationUi) -> Unit,
    onRecordOnly: () -> Unit,
) {
    val adding = state.adding
    StepTitle(
        stringResource(
            when (adding) {
                null -> R.string.live_pick_title
                ExtraSlot.SECOND -> R.string.live_pick_title_second
                ExtraSlot.DUAL -> if (settings.orientation == LiveOrientation.LANDSCAPE) {
                    R.string.live_pick_title_dual_vertical
                } else {
                    R.string.live_pick_title_dual_landscape
                }
            },
        ),
    )

    // 加第二路時，已經在計劃裡的不列（選了也不會多一路）
    val inPlan = setOfNotNull(state.destinationId, state.secondId, settings.dualDestinationId).takeIf { adding != null }.orEmpty()
    // 「新增目的地」不列已存的：它們就在目的地頁上（docs/33 §4.7）
    val savedRows = if (entry.manageOnly) emptyList() else state.saved.filter { it.destination.id !in inPlan }
    // 長按已存的目的地刪掉（跟目的地頁的刪除同一套，先確認）
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    if (savedRows.isNotEmpty()) {
        LiveSectionTitle(stringResource(R.string.live_pick_saved))
        savedRows.forEach { saved ->
            LiveCard(
                onClick = { onSaved(saved) },
                modifier = Modifier.fillMaxWidth(),
                onLongClick = { deleting = saved.destination.id },
                onLongClickLabel = stringResource(R.string.live_action_delete),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        CardTitle(saved.destination.label)
                        LiveBodyText(saved.platform?.displayName() ?: saved.platformName)
                        // 一鍵目的地的帳號不見了：點下去是重新登入，先講清楚（狀態不只靠顏色）
                        if (saved.needsLogin) {
                            Text(
                                text = stringResource(R.string.live_pick_saved_signin_needed),
                                style = RemotePadTheme.type.label.localized(),
                                color = RemotePadTheme.colors.error,
                            )
                        }
                    }
                    TextActionButton(
                        text = stringResource(R.string.live_pick_saved_edit),
                        onClick = { onEditSaved(saved) },
                    )
                }
            }
        }
    }
    savedRows.firstOrNull { it.destination.id == deleting }?.let { saved ->
        RpDialog(
            title = stringResource(R.string.live_dest_delete_title, saved.destination.label),
            text = stringResource(R.string.live_dest_delete_body),
            confirmText = stringResource(R.string.live_action_delete),
            onConfirm = {
                onDeleteSaved(saved)
                deleting = null
            },
            onDismissRequest = { deleting = null },
            dismissText = stringResource(R.string.live_action_cancel),
        )
    }

    if (state.platforms.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(color = RemotePadTheme.colors.primary, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            LiveBodyText(stringResource(R.string.live_pick_loading))
        }
    }

    // 已經有貼金鑰存的目的地的平台：點了是沿用那一筆，格子上先講（docs/33 §4.1）
    val configured = PlanRules.pastedPlatformIds(state.saved.map { it.destination }, exclude = inPlan)

    // 依層級分組（docs/28 §6.1）。一鍵平台在一鍵登入做好之前也走貼金鑰，所以分組名稱不寫「一鍵」
    PlatformTier.entries.forEach { tier ->
        val group = state.platforms.filter { it.tier == tier }
        if (group.isEmpty()) return@forEach
        LiveSectionTitle(stringResource(tier.groupLabel()))
        PlatformGrid(platforms = group, oneClick = state.oneClickPlatforms, configured = configured, onPlatform = onPlatform)
    }

    // 推不了的平台（docs/33 §4.8）：抖音、快手不進目錄（進了會以為能播），在這裡講為什麼找不到
    if (state.platforms.isNotEmpty()) {
        LiveBodyText(stringResource(R.string.live_pick_missing_note), modifier = Modifier.padding(top = 4.dp))
    }

    if (adding == null && !entry.manageOnly) {
        LiveCard(onClick = onRecordOnly, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            CardTitle(stringResource(R.string.live_pick_record_only_title))
            LiveBodyText(stringResource(R.string.live_pick_record_only_body))
        }
    }
}

@Composable
private fun PlatformGrid(
    platforms: List<PlatformEntry>,
    oneClick: Set<String>,
    configured: Set<String>,
    onPlatform: (PlatformEntry) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = (maxWidth / GRID_CELL_MIN).toInt().coerceIn(2, 4)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            platforms.chunked(columns).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { platform ->
                        PlatformCell(
                            platform,
                            oneClick = platform.id in oneClick,
                            configured = platform.id in configured,
                            onClick = { onPlatform(platform) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PlatformCell(
    platform: PlatformEntry,
    oneClick: Boolean,
    configured: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val hasRequirement = platform.requirementKey != null
    val name = platform.displayName()
    val description = if (hasRequirement) {
        stringResource(R.string.live_pick_requirement_cd, name)
    } else {
        name
    }
    LiveCard(onClick = onClick, modifier = modifier, contentDescription = description) {
        Text(
            text = name,
            style = RemotePadTheme.type.titleSmall.localized(),
            color = colors.text,
            maxLines = 2,
        )
        // 已經設定過：點了直接用存好的那一筆
        if (configured) {
            Text(
                text = displayCase(stringResource(R.string.live_pick_configured_tag)),
                style = RemotePadTheme.type.label.localized(),
                color = colors.ready,
            )
        }
        // 一鍵登入的平台：登入就好、不用找金鑰，先在格子上講（選平台時就知道哪個最省事）
        if (oneClick && !configured) {
            Text(
                text = displayCase(stringResource(R.string.live_pick_one_tap_tag)),
                style = RemotePadTheme.type.label.localized(),
                color = colors.primaryBright,
            )
        }
        if (hasRequirement) {
            // 門檻記號：一顆小點加文字，狀態不只靠顏色（05 §3.1 規則 3）
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(6.dp).background(colors.accent, RemotePadTheme.shapes.dot))
                Text(
                    text = displayCase(stringResource(R.string.live_pick_requirement_tag)),
                    style = RemotePadTheme.type.label.localized(),
                    color = colors.textMuted,
                )
            }
        }
    }
}

private fun PlatformTier.groupLabel(): Int = when (this) {
    PlatformTier.ONE_CLICK -> R.string.live_pick_group_one_click
    PlatformTier.TEMPLATE -> R.string.live_pick_group_template
    PlatformTier.RELAY -> R.string.live_pick_group_relay
    PlatformTier.CUSTOM -> R.string.live_pick_group_custom
}

// ---- 第 2 步 ----

@Composable
private fun KeyStep(state: LiveSetupUiState, viewModel: LiveSetupViewModel) {
    val platform = state.platform ?: return
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    val scanAvailable = remember { context.qrScanAvailable() }

    // 進這一步時讀一次剪貼簿（docs/28 §4.2）。Android 12 起讀剪貼簿會跳系統提示，所以只在這裡讀一次，
    // 其餘只在使用者按「貼上」、或按過「開啟 X 頁面」之後回到 app 時讀（docs/33 §4.3）
    LaunchedEffect(platform.id, state.editingId, state.showLogin) {
        if (!state.showLogin) viewModel.onClipboardText(context.readClipboardText())
    }
    // 金鑰頁是在 Custom Tab 裡開的：關掉回來那一刻再看一次剪貼簿，像位址或金鑰就問要不要帶入（不自動填）。
    // 只在按過那顆按鈕之後：進畫面時加 observer 也會收到一次 ON_RESUME
    var openedKeyPage by remember(platform.id) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (openedKeyPage) {
            openedKeyPage = false
            if (!state.showLogin) viewModel.onClipboardText(context.readClipboardText())
        }
    }

    val platformName = platform.displayName()
    StepTitle(stringResource(R.string.live_key_title, platformName))

    // 開播前要知道（docs/33 §4.2）：帳號門檻、金鑰在哪拿、金鑰多久有效、畫質上限。一鍵登入不用找金鑰，不講金鑰的兩行
    KeyNotesBlock(
        notes = KeyNoteRules.of(platform, includeKeyRows = !state.showLogin, scanAvailable = scanAvailable),
        platformName = platformName,
    )

    // 一鍵平台（docs/28 §6.2）：上半是「用 <平台> 登入」，下面留一條改用貼金鑰
    if (state.showLogin) {
        val login by viewModel.loginState.collectAsStateWithLifecycle()
        LoginPanel(
            platformName = platformName,
            login = login,
            launches = viewModel.login.launches,
            onSignIn = viewModel::signIn,
            onReopen = viewModel::reopenLogin,
            onCancel = viewModel::cancelLogin,
            accounts = if (state.relogin) emptyList() else state.platformAccounts,
            onContinueAs = viewModel::continueAs,
            reloginNote = state.relogin,
            onUseKey = { viewModel.setUseKey(true) },
        )
        if (state.saveFailed) {
            Text(
                text = stringResource(R.string.live_key_save_failed),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.error,
            )
        }
        return
    }
    if (state.oneClick) {
        TextActionButton(
            text = stringResource(R.string.live_login_use_login, platformName),
            onClick = { viewModel.setUseKey(false) },
        )
    }
    // 改的是已存的那一筆（點平台格子會沿用最近那筆，docs/33 §4.1）：要第二個帳號從這裡另開一筆。
    // 從連線測試「修正」進來的不給：存好要回到同一個計劃，另開一筆不會進計劃
    if (state.editingId != null && state.fixing == null) {
        TextActionButton(
            text = stringResource(R.string.live_key_add_another),
            onClick = viewModel::addAnother,
        )
    }

    // 每場換金鑰的平台：從已存目的地進來也要貼新的，先講清楚為什麼又要貼一次
    if (state.freshKeyRequired) NoteBlock(stringResource(R.string.live_key_fresh_note, platformName))

    if (state.clipboardOffer) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceElevated, RemotePadTheme.shapes.panel)
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.live_key_clipboard_offer),
                style = RemotePadTheme.type.body.localized(),
                color = colors.text,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(text = stringResource(R.string.live_action_use_it), onClick = viewModel::acceptClipboard)
                TextActionButton(text = stringResource(R.string.live_action_no_thanks), onClick = viewModel::dismissClipboard)
            }
        }
    }

    // 教程步驟：字串資源名在目錄裡，取不到（遠端新增的平台）退回英文的 fallbackNote
    val steps = platform.guideStepKeys.mapNotNull { context.stringByName(it) }
    val fallback = platform.fallbackNote?.takeIf { steps.isEmpty() }
    if (steps.isNotEmpty() || fallback != null) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LiveSectionTitle(stringResource(R.string.live_key_guide_label), modifier = Modifier.weight(1f))
            TextActionButton(
                text = stringResource(if (state.guideExpanded) R.string.live_key_guide_hide else R.string.live_key_guide_show),
                onClick = viewModel::toggleGuide,
            )
        }
        if (state.guideExpanded) {
            if (steps.isNotEmpty()) {
                steps.forEachIndexed { index, text -> GuideStep(index + 1, text) }
            } else if (fallback != null) {
                NoteBlock(fallback)
            }
        }
    }
    // 金鑰頁用目錄的 keyPageUrl（YouTube 已改成 live_dashboard），在 app 裡開（docs/33 §4.3）
    platform.keyPageUrl?.let { url ->
        SecondaryButton(
            text = stringResource(R.string.live_key_open_page, platformName),
            onClick = {
                openedKeyPage = true
                context.openWebPage(url)
            },
            leading = { ExternalIcon(color = colors.textSecondary) },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    Spacer(Modifier.height(4.dp))

    // 位址：預填而且不讓改的，顯示成唯讀的一行，少一個會被手滑改壞的欄位
    val urlFixed = platform.ingestUrl != null && !platform.ingestEditable && state.editingId == null
    if (urlFixed) {
        LiveSectionTitle(stringResource(R.string.live_key_url_label))
        Text(
            text = state.url,
            style = RemotePadTheme.type.mono,
            color = colors.textSecondary,
        )
    } else {
        RpTextField(
            value = state.url,
            onValueChange = viewModel::onUrlChange,
            label = stringResource(R.string.live_key_url_label),
            placeholder = stringResource(R.string.live_key_url_hint),
            isError = state.urlProblem != null,
            errorText = state.urlProblem?.let { urlProblemText(it, platformName) },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Next,
            ),
        )
        if (platform.ingestUrl != null && state.urlProblem == null) {
            LiveBodyText(stringResource(R.string.live_key_url_fixed))
        }
    }

    // 金鑰頁只在電腦上好用的平台：說清楚怎麼從電腦傳過來（docs/33 §4.4）。沒有掃描器就不提掃碼
    if (platform.keyAccess == KeyAccess.COMPUTER && scanAvailable) {
        NoteBlock(stringResource(R.string.live_key_computer_scan_note))
    }

    StreamKeyInput(
        value = state.key.value,
        onValueChange = viewModel::onKeyChange,
        onPaste = { viewModel.paste(context.readClipboardText()) },
        placeholder = stringResource(
            if (state.keySaved) R.string.live_key_key_saved_hint else R.string.live_key_key_hint,
        ),
        isError = state.keyInvalid,
        errorText = if (state.keyInvalid) stringResource(R.string.live_key_err_key) else null,
        pasteEmpty = state.pasteEmpty,
        onScanned = viewModel::onScanned,
    )
    // 拿到金鑰後有時限的平台（斗鱼約 5 分鐘、視頻號 2 小時）：貼好了就提醒馬上開，別晾著
    val window = KeyNoteRules.goLiveWindow(platform)
    if (window != null && state.key.value.isNotBlank()) {
        Text(
            text = windowText(window, goLive = true),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.accent,
        )
    }
    LiveBodyText(stringResource(R.string.live_key_private))
    if (state.saveFailed) {
        Text(
            text = stringResource(R.string.live_key_save_failed),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.error,
        )
    }
}

/**
 * 「開播前要知道」（docs/33 §4.2）：固定順序、最多四行，每行一個小標加一句話。句子選哪一句在 [KeyNoteRules]。
 * 樣式跟 [NoteBlock] 一樣是無框說明段（左側主色短條）。
 */
@Composable
private fun KeyNotesBlock(notes: KeyNotes, platformName: String) {
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    val requirement = context.stringByName(notes.requirementKey)
    val rows = mutableListOf<Pair<String, String>>()
    if (requirement != null) rows += stringResource(R.string.live_key_note_label_account) to requirement
    notes.access?.let { access ->
        rows += stringResource(R.string.live_key_note_label_access) to when (access) {
            KeyAccessNote.APP -> stringResource(R.string.live_key_note_access_app, platformName)
            KeyAccessNote.BROWSER -> stringResource(R.string.live_key_note_access_browser)
            KeyAccessNote.COMPUTER -> stringResource(R.string.live_key_note_access_computer)
            KeyAccessNote.COMPUTER_NO_SCAN -> stringResource(R.string.live_key_note_access_computer_paste)
        }
    }
    notes.life?.let { life ->
        rows += stringResource(R.string.live_key_note_label_life) to when (life) {
            KeyLifeNote.LongLived -> stringResource(R.string.live_key_note_life_long)
            is KeyLifeNote.Window -> windowText(life, goLive = false)
            KeyLifeNote.OptInEachStream -> stringResource(R.string.live_key_note_life_opt_in, platformName)
            KeyLifeNote.OptInDefault -> stringResource(R.string.live_key_note_life_opt_in_saved, platformName)
            KeyLifeNote.EachStream -> stringResource(R.string.live_key_note_life_each)
        }
    }
    notes.cap?.let { cap ->
        rows += stringResource(R.string.live_key_note_label_cap) to
            stringResource(R.string.live_key_note_cap, cap.label, cap.maxBitrateKbps)
    }
    if (rows.isEmpty()) return

    LiveSectionTitle(stringResource(R.string.live_key_requirement_label))
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(colors.primaryBright))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { (label, text) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = displayCase(label),
                        style = RemotePadTheme.type.label.localized(),
                        color = colors.textMuted,
                    )
                    Text(
                        text = text,
                        style = RemotePadTheme.type.body.localized(),
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * 金鑰時限的句子。[goLive] 為 true 是貼好金鑰後的提醒（「N 分鐘內要開播」），false 是「開播前要知道」那一行。
 */
@Composable
private fun windowText(window: KeyLifeNote.Window, goLive: Boolean): String {
    val n = window.amount
    val res = when {
        goLive && window.inHours -> R.plurals.live_key_go_live_within_hours
        goLive -> R.plurals.live_key_go_live_within_minutes
        window.inHours -> R.plurals.live_key_note_life_window_hours
        else -> R.plurals.live_key_note_life_window_minutes
    }
    return pluralStringResource(res, n, n)
}

/**
 * 金鑰輸入欄＋顯示切換＋「貼上」＋「掃描 QR」（第 2 步，也給首頁一鍵確認框、修正對話框用）。
 *
 * 金鑰預設遮住（docs/28 §5.5）；鍵盤用密碼型，輸入法不會把它學進候選字。
 *
 * @param onPaste 按「貼上」：呼叫端自己讀剪貼簿（[readClipboardText]）並拆出金鑰
 * @param pasteEmpty 上一次貼上時剪貼簿裡沒有看得懂的東西
 * @param onScanned 掃到 QR 的原文（docs/33 §4.4），回傳認不認得；null 時不顯示「掃描 QR」。
 *   裝置沒有相機或 Play 服務時也不顯示
 */
@Composable
internal fun StreamKeyInput(
    value: String,
    onValueChange: (String) -> Unit,
    onPaste: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.live_key_key_label),
    placeholder: String = stringResource(R.string.live_key_key_hint),
    isError: Boolean = false,
    errorText: String? = null,
    pasteEmpty: Boolean = false,
    onScanned: ((String) -> Boolean)? = null,
) {
    val colors = RemotePadTheme.colors
    val context = LocalContext.current
    var keyVisible by rememberSaveable { mutableStateOf(false) }
    val scanAvailable = remember { context.qrScanAvailable() }
    // 掃描的結果訊息只放一般 remember：轉螢幕後消失無妨，掃到的原文從來不留
    var scanProblem by remember { mutableStateOf<ScanProblem?>(null) }
    val latestScanned by rememberUpdatedState(onScanned)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RpTextField(
                value = value,
                onValueChange = onValueChange,
                label = label,
                placeholder = placeholder,
                isError = isError,
                errorText = errorText,
                visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.weight(1f),
            )
            LiveIconButton(
                contentDescription = stringResource(if (keyVisible) R.string.live_key_hide_cd else R.string.live_key_show_cd),
                onClick = { keyVisible = !keyVisible },
            ) {
                EyeIcon(color = colors.textSecondary, off = keyVisible)
            }
        }
        val showScan = onScanned != null && scanAvailable
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            SecondaryButton(
                text = stringResource(R.string.live_action_paste),
                onClick = {
                    scanProblem = null
                    onPaste()
                },
                modifier = if (showScan) Modifier.weight(1f) else Modifier,
            )
            if (showScan) {
                SecondaryButton(
                    text = stringResource(R.string.live_key_scan),
                    onClick = {
                        scanProblem = null
                        context.startQrScan { result ->
                            scanProblem = when (result) {
                                is QrScanResult.Scanned ->
                                    if (latestScanned?.invoke(result.raw) == true) null else ScanProblem.UNRECOGNIZED
                                QrScanResult.Cancelled -> null
                                QrScanResult.Unavailable -> ScanProblem.UNAVAILABLE
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (pasteEmpty) LiveBodyText(stringResource(R.string.live_key_paste_none), muted = false)
        when (scanProblem) {
            ScanProblem.UNAVAILABLE -> LiveBodyText(stringResource(R.string.live_key_scan_unavailable), muted = false)
            ScanProblem.UNRECOGNIZED -> LiveBodyText(stringResource(R.string.live_key_scan_unrecognized), muted = false)
            null -> Unit
        }
    }
}

private enum class ScanProblem { UNAVAILABLE, UNRECOGNIZED }

@Composable
internal fun urlProblemText(problem: UrlProblem, platformName: String): String = when (problem) {
    UrlProblem.EMPTY -> stringResource(R.string.live_key_err_url_empty)
    UrlProblem.NOT_RTMP -> stringResource(R.string.live_key_err_url_not_rtmp)
    UrlProblem.NEEDS_RTMPS -> stringResource(R.string.live_key_err_url_needs_rtmps, platformName)
    UrlProblem.HAS_SPACES -> stringResource(R.string.live_key_err_url_spaces)
}

@Composable
private fun GuideStep(number: Int, text: String) {
    val colors = RemotePadTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = String.format(Locale.ROOT, "%02d", number),
            style = RemotePadTheme.type.label,
            color = colors.primaryBright,
            modifier = Modifier.padding(top = 3.dp),
        )
        Text(
            text = text,
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 無框說明段：左側主色短條（05 §9 帳號頁「不可點的說明不用卡片」）。 */
@Composable
internal fun NoteBlock(text: String, modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Row(modifier = modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(colors.primaryBright))
        Text(
            text = text,
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}

// ---- 第 3 步 ----

@Composable
private fun CheckStep(
    state: LiveSetupUiState,
    settings: LiveSettings,
    viewModel: LiveSetupViewModel,
    onOpenPaywall: (String) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val context = LocalContext.current
    val separator = stringResource(R.string.live_list_separator)
    val byId = state.saved.associateBy { it.destination.id }
    val mainIds = listOfNotNull(state.destinationId, state.secondId).distinct()
    val dualId = if (state.recordOnly) null else PlanRules.effectiveDual(settings.dualDestinationId, mainIds)
    val outputIds = if (state.recordOnly) emptyList() else mainIds + listOfNotNull(dualId)

    StepTitle(stringResource(if (state.recordOnly) R.string.live_check_title_record else R.string.live_check_title))
    Text(
        text = if (state.recordOnly) {
            stringResource(R.string.live_check_record_only)
        } else {
            val labels = mainIds.map { id -> byId[id]?.destination?.label ?: state.destinationLabel.orEmpty() }
            stringResource(R.string.live_check_destination, labels.joinToString(separator))
        },
        style = RemotePadTheme.type.body.localized(),
        color = colors.text,
    )
    if (settings.captureMode) {
        NoteBlock(stringResource(R.string.live_check_capture_on, stringResource(R.string.live_capture_mode_name)))
        // 第 0 步的卡片上不再講耳機：改在真的要開播前提醒一次
        NoteBlock(stringResource(R.string.live_audio_capture_tip))
    }

    val preflight = state.preflight
    if (state.preflightRunning) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            LiveBodyText(stringResource(R.string.live_check_running))
        }
    } else if (!state.recordOnly) {
        val uplink = preflight?.uplinkKbps
        LiveBodyText(
            if (uplink != null) {
                stringResource(R.string.live_check_uplink, String.format(Locale.getDefault(), "%.1f", uplink / 1000f))
            } else {
                stringResource(R.string.live_check_uplink_unknown)
            },
        )
    }

    // 連線測試（docs/33 §4.5）：跟上行測速放在一起，是同一組「開播前檢查」。只當警告，不擋開播；
    // 略過的（一鍵目的地）不顯示。同時推好幾路時每一路一列，前面帶名稱
    if (!state.recordOnly) {
        val probeRows = outputIds.mapNotNull { id -> state.probes[id]?.let { id to it } }
            .filterNot { (_, probe) -> probe is ProbeUi.Done && probe.result.outcome == ProbeOutcome.SKIPPED }
        if (probeRows.isNotEmpty()) {
            LiveSectionTitle(stringResource(R.string.live_check_probe_label))
            probeRows.forEach { (id, probe) ->
                val row = byId[id]
                ProbeRow(
                    name = if (outputIds.size > 1) row?.destination?.label ?: row?.platformName else null,
                    probe = probe,
                    onFix = { viewModel.fixFromCheck(id) },
                    onRetry = { viewModel.retryProbe(id) },
                )
            }
        }
    }

    if (!state.recordOnly) {
        // 標題與分類（只對一鍵目的地，docs/28 L6）：改了才送，跟著「開播」一起
        val broadcast by viewModel.broadcast.ui.collectAsStateWithLifecycle()
        BroadcastFields(
            ui = broadcast,
            onTitle = viewModel.broadcast::onTitle,
            onQuery = viewModel.broadcast::onQuery,
            onPick = viewModel.broadcast::pickCategory,
            onRevertCategory = viewModel.broadcast::revertCategory,
        )

        // 同播與雙格式（docs/28 §5.3，Pro）
        val primary = state.destinationId
        if (primary != null) {
            val ready: (LiveDestination) -> Boolean = { d -> byId[d.id]?.ready == true }
            val all = state.saved.map { it.destination }
            // 顯示名先算好：custom 那格的名稱要翻譯（displayName 是 composable，不能在一般的 lambda 裡叫）
            val names = state.saved.associate { it.destination.id to (it.platform?.displayName() ?: it.platformName) }
            ExtraOutputsSection(
                orientation = settings.orientation,
                secondId = state.secondId,
                dualId = dualId,
                secondCandidates = PlanRules.extraCandidates(all, setOf(primary), ready) { viewModel.platformOf(it) },
                dualCandidates = PlanRules.extraCandidates(all, mainIds.toSet(), ready) { viewModel.platformOf(it) },
                simulcastUnlocked = viewModel.unlocked(ProFeature.LIVE_SIMULCAST),
                dualUnlocked = viewModel.unlocked(ProFeature.LIVE_SIMULCAST) && viewModel.unlocked(ProFeature.LIVE_VERTICAL),
                platformName = { d -> names[d.id] ?: d.platformId },
                onSecond = { id, on -> viewModel.setSecond(id, on, onOpenPaywall) },
                onDual = { id, on -> viewModel.setDual(id, on, onOpenPaywall) },
                onLockedSecond = { viewModel.startAdding(ExtraSlot.SECOND, onOpenPaywall) },
                onLockedDual = { viewModel.startAdding(ExtraSlot.DUAL, onOpenPaywall) },
                onSetupNew = { slot -> viewModel.startAdding(slot, onOpenPaywall) },
            )
        }

        // 第二路是每場換金鑰的平台（TikTok 直式最常見）：在這裡貼這一場的
        val fresh = viewModel.freshExtraIds(state)
        if (fresh.isNotEmpty()) {
            NoteBlock(stringResource(R.string.live_home_fresh_key_note))
            fresh.forEach { id ->
                val row = byId[id]
                StreamKeyInput(
                    value = state.extraKeys[id]?.value.orEmpty(),
                    onValueChange = { viewModel.onExtraKey(id, it) },
                    onPaste = { viewModel.pasteExtraKey(id, context.readClipboardText()) },
                    label = stringResource(
                        R.string.live_home_fresh_key_label,
                        row?.platform?.displayName() ?: row?.platformName.orEmpty(),
                    ),
                    isError = id in state.extraKeyInvalid,
                    errorText = if (id in state.extraKeyInvalid) stringResource(R.string.live_key_err_key) else null,
                    pasteEmpty = id in state.extraPasteEmpty,
                    onScanned = { raw -> viewModel.scanExtraKey(id, raw) },
                )
            }
        }
    }

    // 畫質：自動選檔時亮的是建議檔位，使用者手選後才亮他選的那格。檔位不收費（docs/28 §9.2），不掛 PRO 標籤；
    // 還沒有建議值時亮使用者的檔位：引擎在自動選檔又沒有新鮮的檢查結果時，就照它開播
    LiveSectionTitle(stringResource(R.string.live_check_quality_label))
    val qualities = QualityRules.allowedFor(state.checkPlatform)
    val proBadge = stringResource(com.dylan.remotepad.core.ui.R.string.rp_tag_pro)
    val suggested = preflight?.suggestedQuality
    val current = if (settings.autoQuality) suggested ?: settings.quality else settings.quality
    RpSegmented(
        segments = qualities.map { q -> RpSegment(label = q.label()) },
        selectedIndex = qualities.indexOf(current).coerceAtLeast(0),
        onSelect = { index -> viewModel.setQuality(qualities[index]) },
    )
    if (suggested != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LiveBodyText(
                stringResource(R.string.live_check_quality_recommended, suggested.label()),
                modifier = Modifier.weight(1f),
            )
            if (!settings.autoQuality) {
                TextActionButton(
                    text = stringResource(R.string.live_check_quality_use_recommended),
                    onClick = viewModel::useRecommended,
                )
            }
        }
    }

    LiveSectionTitle(stringResource(R.string.live_check_orientation_label))
    val verticalUnlocked = viewModel.unlocked(ProFeature.LIVE_VERTICAL)
    RpSegmented(
        segments = listOf(
            RpSegment(stringResource(R.string.live_check_landscape)),
            RpSegment(stringResource(R.string.live_check_portrait), badge = proBadge.takeIf { !verticalUnlocked }),
        ),
        selectedIndex = if (settings.orientation == LiveOrientation.PORTRAIT) 1 else 0,
        onSelect = { index ->
            viewModel.setOrientation(
                if (index == 1) LiveOrientation.PORTRAIT else LiveOrientation.LANDSCAPE,
                onOpenPaywall,
            )
        },
    )

    SceneEntrySection(onOpenPaywall)

    if (!state.recordOnly) {
        LiveToggleRow(
            title = stringResource(R.string.live_check_record_title),
            subtitle = stringResource(R.string.live_check_record_subtitle),
            checked = settings.recordWhileLive,
            onCheckedChange = viewModel::setRecordWhileLive,
            dense = false,
        )
        AdvancedSection(state, settings, viewModel)
    }

    // 開播前檢查：有問題才顯示，每條一句話加怎麼解（docs/28 §4.2、§4.6）
    val warnings = preflight?.warnings.orEmpty()
    val outputs = outputIds.size
    val multiUplinkShort = PreflightWarning.UPLINK_TOO_LOW !in warnings && preflight != null &&
        PlanRules.uplinkShortForOutputs(preflight.uplinkKbps, preflight.suggestedBitrateKbps, outputs)
    val platformIds = outputIds.mapNotNull { id -> byId[id]?.destination?.platformId }
    val kick = PlanRules.kickSimulcastWarning(platformIds, outputs)
    if (warnings.isNotEmpty() || multiUplinkShort || kick) {
        LiveSectionTitle(stringResource(R.string.live_check_warnings_label))
        PreflightWarning.entries.filter { it in warnings }.forEach { warning ->
            NoteBlock(stringResource(warning.textRes()))
        }
        if (multiUplinkShort) NoteBlock(pluralStringResource(R.plurals.live_warn_uplink_multi, outputs, outputs))
        if (kick) NoteBlock(stringResource(R.string.live_kick_simulcast_note))
    }
    if (state.goLiveFailed) {
        Text(
            text = stringResource(R.string.live_key_save_failed),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.error,
        )
    }
}

/**
 * 連線測試的一列（docs/33 §4.5）。失敗時用警告樣式，說明照 core 的 `PublishErrorAdvice.messageKey`，
 * 「修正」回第 2 步編輯那一筆、「再測一次」重測；兩者都不擋開播。
 *
 * @param name 同時推好幾路時的目的地名稱；只有一路時為 null
 */
@Composable
private fun ProbeRow(name: String?, probe: ProbeUi, onFix: () -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    when (probe) {
        ProbeUi.Running -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            LiveBodyText(probeText(name, stringResource(R.string.live_check_probe_running)))
        }
        is ProbeUi.Done -> when (probe.result.outcome) {
            ProbeOutcome.REACHABLE -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = probeText(name, stringResource(R.string.live_check_probe_reachable)),
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.ready,
                )
                LiveBodyText(stringResource(R.string.live_check_probe_reachable_note))
            }
            ProbeOutcome.KEY_ACCEPTED -> Text(
                text = probeText(name, stringResource(R.string.live_check_probe_key_ok)),
                style = RemotePadTheme.type.body.localized(),
                color = colors.ready,
            )
            ProbeOutcome.FAILED -> {
                val error = probe.result.error
                val message = error?.let { context.stringByName(PublishErrorAdvice.messageKey(it)) }
                    ?: stringResource(R.string.live_check_probe_failed)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    WarningBanner(
                        text = probeText(name, message),
                        actionText = stringResource(R.string.live_check_probe_fix),
                        onAction = onFix,
                    )
                    TextActionButton(text = stringResource(R.string.live_check_probe_retry), onClick = onRetry)
                }
            }
            ProbeOutcome.SKIPPED -> Unit
        }
    }
}

/** 同時推好幾路時，句子前面帶目的地名稱。 */
@Composable
private fun probeText(name: String?, text: String): String =
    if (name == null) text else stringResource(R.string.live_check_probe_named, name, text)

/**
 * 畫面設定的入口：版面、鏡頭、浮水印。這些設定在直播中的「場景」分頁，但那個分頁開播後才有，
 * 在真的平台上等於要當著觀眾的面調；所以開播前在這裡也能進。預設收起來，緊接在「方向」下面：
 * 版面與鏡頭位置都跟著方向走，上面換了方向，這裡展開的內容跟著換。
 *
 * 內容跟「場景」分頁是同一份（[SceneSettingsContent]），用同一個面板 ViewModel：設定都存在引擎那一側，
 * 哪個畫面改的都一樣。展開了才去拿 ViewModel，沒展開的人不用為它付出什麼。
 */
@Composable
private fun SceneEntrySection(onOpenPaywall: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LiveSectionTitle(stringResource(R.string.live_scene_settings_label), modifier = Modifier.weight(1f))
        TextActionButton(
            text = stringResource(if (open) R.string.live_scene_settings_close else R.string.live_scene_settings_open),
            onClick = { open = !open },
        )
    }
    if (!open) {
        LiveBodyText(stringResource(R.string.live_scene_settings_hint))
        return
    }
    SceneSettingsContent(viewModel = hiltViewModel<LivePanelViewModel>(), onOpenPaywall = onOpenPaywall)
}

/** 進階：手調碼率（docs/28 §5.3，不收費）。預設收起來：絕大多數人用自動就好。 */
@Composable
private fun AdvancedSection(
    state: LiveSetupUiState,
    settings: LiveSettings,
    viewModel: LiveSetupViewModel,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LiveSectionTitle(stringResource(R.string.live_advanced_label), modifier = Modifier.weight(1f))
        TextActionButton(
            text = stringResource(if (state.advancedOpen) R.string.live_key_guide_hide else R.string.live_advanced_show),
            onClick = viewModel::toggleAdvanced,
        )
    }
    if (!state.advancedOpen) return
    val manual = settings.manualBitrateKbps != null
    LiveToggleRow(
        title = stringResource(R.string.live_bitrate_manual),
        checked = manual,
        onCheckedChange = viewModel::setManualBitrate,
    )
    if (!manual) return
    val max = viewModel.bitrateMax()
    val invalid = state.bitrateText.isNotEmpty() && PlanRules.parseBitrate(state.bitrateText, max) == null
    RpTextField(
        value = state.bitrateText,
        onValueChange = viewModel::onBitrateText,
        label = stringResource(R.string.live_bitrate_label),
        isError = invalid,
        errorText = if (invalid) stringResource(R.string.live_bitrate_err, PlanRules.MIN_MANUAL_KBPS, max) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
    )
    val platform = state.checkPlatform
    LiveBodyText(
        if (platform != null && state.secondId == null && settings.dualDestinationId == null) {
            stringResource(R.string.live_bitrate_limit, platform.displayName(), max)
        } else {
            stringResource(R.string.live_bitrate_limit_generic, max)
        },
    )
}

private fun PreflightWarning.textRes(): Int = when (this) {
    PreflightWarning.NOT_CHARGING -> R.string.live_warn_not_charging
    PreflightWarning.ON_CELLULAR -> R.string.live_warn_on_cellular
    PreflightWarning.ALREADY_HOT -> R.string.live_warn_already_hot
    PreflightWarning.LOW_BATTERY -> R.string.live_warn_low_battery
    PreflightWarning.UPLINK_TOO_LOW -> R.string.live_warn_uplink_too_low
    PreflightWarning.REMOTE_CONNECTION -> R.string.live_warn_remote
}

// ---- 共用 ----

@Composable
private fun StepTitle(text: String) {
    Text(
        text = text,
        style = RemotePadTheme.type.title.localized(),
        color = RemotePadTheme.colors.text,
    )
}

@Composable
private fun CardTitle(text: String) {
    Text(
        text = text,
        style = RemotePadTheme.type.titleSmall.localized(),
        color = RemotePadTheme.colors.text,
    )
}

/**
 * 讀剪貼簿的第一筆文字。先看描述（不會觸發系統的「已讀取剪貼簿」提示）是不是文字，
 * 不是就不讀內容。
 */
internal fun Context.readClipboardText(): String? {
    val manager = getSystemService(ClipboardManager::class.java) ?: return null
    return runCatching {
        val description = manager.primaryClipDescription ?: return null
        val isText = description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
        if (!isText) return null
        manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    }.getOrNull()
}

/** 第 0 步兩張卡片並排的最小寬度；更窄時上下疊。 */
private val TWO_COLUMN_MIN = 520.dp

/** 平台格子的最小寬度：德文、俄文的平台說明要放得下兩行。 */
private val GRID_CELL_MIN = 150.dp
