package com.dylan.remotepad.feature.controller.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlParams
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.SwipeZone
import com.dylan.remotepad.core.input.layout.SwitchTrigger
import com.dylan.remotepad.core.input.layout.skinKey
import com.dylan.remotepad.core.input.layout.supportsAutoActions
import com.dylan.remotepad.core.input.layout.supportsLayoutSwitch
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.input.touch.PadVisual
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpChevronEndIcon
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.RpSwapSidesIcon
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.ImmersiveEffect
import com.dylan.remotepad.core.ui.insets.ImmersiveOrientation
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.controller.R
import com.dylan.remotepad.core.ui.pad.ButtonSkins
import kotlinx.coroutines.launch
import com.dylan.remotepad.core.ui.pad.PadCanvas
import com.dylan.remotepad.core.ui.pad.PadLabels

/**
 * 佈局編輯器（01 §4.2、05 §9）：畫布顯示 cutout 與手勢區遮罩、安全區虛線框；
 * 面板放尺寸、透明度、顯示、預設、匯出匯入、儲存。
 *
 * 面板不能把半邊畫布佔死，否則那一側的按鍵永遠選不到，所以：
 * 選中控件時面板自動停到控件的對側、拖曳中淡出、點空白處收成邊緣把手，
 * 另外給一顆手動換邊的按鈕（按過就固定，不再自動跟著跑）。
 */
@Composable
fun LayoutEditorScreen(
    onDone: (savedLayoutId: String?) -> Unit,
    viewModel: LayoutEditorViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Saveable: activity bisa dibuat ulang selama galeri terbuka.
    var pendingSkinKey by rememberSaveable { mutableStateOf<String?>(null) }
    var drivingDialog by remember { mutableStateOf(false) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val key = pendingSkinKey
        if (uri != null && key != null) {
            val suffix = ButtonSkins.suffixOf(key)
            val id = "s" + java.util.UUID.randomUUID().toString().take(12)
            scope.launch {
                if (ButtonSkins.replace(context, key.removeSuffix(suffix), id, suffix, uri)) viewModel.setSkin(id)
            }
        }
    }

    // 直向編輯鎖直向（19 B2b）：以前 landscape = false 等於不鎖，平板一轉就把直向佈局擺成橫向比例
    ImmersiveEffect(
        orientation = if (viewModel.isLandscape) ImmersiveOrientation.LANDSCAPE else ImmersiveOrientation.PORTRAIT,
        enabled = true,
        keepScreenOn = false,
    )
    // 離開時把最後存檔的 id 交回上一頁：內建佈局改完會另存成新 id，手柄頁要換成那一份（19 B2c）
    val done: () -> Unit = { onDone(viewModel.uiState.value.savedLayoutId) }
    BackHandler { done() }

    // 安全區：扣掉挖孔與手勢區（04 §5.2、05 §9）
    val cutout = WindowInsets.displayCutout
    val gestures = WindowInsets.systemGestures

    Box(modifier = Modifier.fillMaxSize().background(colors.immersiveBackground)) {
        val left = maxOf(cutout.getLeft(density, layoutDirection), gestures.getLeft(density, layoutDirection)).toFloat()
        val top = maxOf(cutout.getTop(density), gestures.getTop(density)).toFloat()
        val right = maxOf(cutout.getRight(density, layoutDirection), gestures.getRight(density, layoutDirection)).toFloat()
        val bottom = maxOf(cutout.getBottom(density), gestures.getBottom(density)).toFloat()

        Box(
            modifier = Modifier
                .fillMaxSize()
                // key 用 Unit：內建佈局第一次改動會 fork 出新 id，拿 id 當 key 會讓手勢中途被取消
                .pointerInput(Unit) {
                    detectTapGestures { offset -> viewModel.select(offset.x, offset.y) }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset -> viewModel.onDragStart(offset.x, offset.y) },
                        onDragEnd = { viewModel.onDragEnd() },
                        onDragCancel = { viewModel.onDragEnd() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            viewModel.drag(dragAmount.x, dragAmount.y)
                        },
                    )
                },
        ) {
            state.layout?.let { layout ->
                PadCanvas(
                    layout = layout,
                    visual = PadVisual.Empty,
                    selectedIndex = state.selectedIndex,
                    showHidden = true,
                    editorMode = true,
                    onCanvasSize = { w, h ->
                        viewModel.onCanvasSize(w, h)
                        if (w > 0f && h > 0f) {
                            viewModel.setSafeArea(SafeArea(left / w, top / h, 1f - right / w, 1f - bottom / h))
                        }
                    },
                )
            }
            // 遮罩與安全區框線
            Canvas(modifier = Modifier.fillMaxSize()) {
                val mask = colors.error.copy(alpha = 0.15f)
                if (left > 0f) drawRect(mask, Offset.Zero, Size(left, size.height))
                if (right > 0f) drawRect(mask, Offset(size.width - right, 0f), Size(right, size.height))
                if (top > 0f) drawRect(mask, Offset.Zero, Size(size.width, top))
                if (bottom > 0f) drawRect(mask, Offset(0f, size.height - bottom), Size(size.width, bottom))
                drawRect(
                    color = colors.ready,
                    topLeft = Offset(left, top),
                    size = Size(size.width - left - right, size.height - top - bottom),
                    style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))),
                )
            }
        }

        // 拖曳中把面板淡掉，讓使用者看得見被壓在底下的那塊畫布
        val panelAlpha by animateFloatAsState(
            targetValue = if (state.dragging) 0.2f else 1f,
            animationSpec = tween(motion.overlayOutMillis, easing = motion.standardEasing),
            label = "panelAlpha",
        )
        val atStart = state.panelSide == PanelSide.START
        val slide: (Int) -> Int = { full -> if (atStart) -full else full }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .avoidCutoutAndGestures()
                .padding(8.dp)
                .graphicsLayer { alpha = panelAlpha },
        ) {
            val align = if (atStart) Alignment.CenterStart else Alignment.CenterEnd
            AnimatedVisibility(
                visible = state.panelExpanded,
                modifier = Modifier.align(align),
                enter = fadeIn(tween(motion.stateMillis, easing = motion.standardEasing)) +
                    slideInHorizontally(tween(motion.stateMillis, easing = motion.standardEasing), slide),
                exit = fadeOut(tween(motion.overlayOutMillis)) +
                    slideOutHorizontally(tween(motion.overlayOutMillis), slide),
            ) {
                EditorPanel(
                    state = state,
                    onSize = viewModel::setSize,
                    onOpacity = viewModel::setOpacity,
                    onToggleVisible = viewModel::toggleVisible,
                    onStickMode = viewModel::setStickMode,
                    onSensitivity = viewModel::setSensitivity,
                    onDeadZone = viewModel::setDeadZone,
                    onSwipeArea = viewModel::setSwipeArea,
                    onSwipeFill = viewModel::fillSwipeRightHalf,
                    onAntiDeadZone = viewModel::setAntiDeadZone,
                    onMouseQueueMax = viewModel::setMouseQueueMax,
                    onMouseDrainSpeed = viewModel::setMouseDrainSpeed,
                    onPresetMenu = { viewModel.setPresetMenuOpen(true) },
                    onSwapSide = viewModel::togglePanelSide,
                    onCollapse = { viewModel.setPanelExpanded(false) },
                    onExport = {
                        viewModel.exportJson()?.let { json ->
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("layout", json))
                            viewModel.onExported()
                        }
                    },
                    onImport = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val text = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        viewModel.importJson(text)
                    },
                    onSave = viewModel::save,
                    onDone = done,
                    onPickSkin = { key ->
                        pendingSkinKey = key
                        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onClearSkin = { key ->
                        val suffix = ButtonSkins.suffixOf(key)
                        val id = "s" + java.util.UUID.randomUUID().toString().take(12)
                        scope.launch {
                            ButtonSkins.replace(context, key.removeSuffix(suffix), id, suffix, null)
                            viewModel.setSkin(id)
                        }
                    },
                    onAddCombo = { viewModel.setComboDialogOpen(true) },
                    onAddDriving = { drivingDialog = true },
                    onSteerMaxAngle = viewModel::setSteerMaxAngle,
                    onRemoveCombo = viewModel::removeSelected,
                    onComboTiming = viewModel::setComboTiming,
                    onSplitDpad = viewModel::splitSelectedDpad,
                    onAutoHold = viewModel::setAutoHold,
                    onTurbo = viewModel::setTurbo,
                    onTurboRate = viewModel::cycleTurboHz,
                    onPickSwitchTarget = { viewModel.setSwitchDialogOpen(true) },
                    onSwitchTrigger = viewModel::toggleSwitchTrigger,
                )
            }
            AnimatedVisibility(
                visible = !state.panelExpanded,
                modifier = Modifier.align(align),
                enter = fadeIn(tween(motion.stateMillis, easing = motion.standardEasing)),
                exit = fadeOut(tween(motion.overlayOutMillis)),
            ) {
                PanelHandle(atStart = atStart, onClick = { viewModel.setPanelExpanded(true) })
            }
        }

        state.message?.let { message ->
            RpSnackbar(
                text = stringResource(
                    when (message) {
                        EditorMessage.SAVED -> R.string.editor_saved
                        EditorMessage.IMPORT_FAILED -> R.string.editor_import_failed
                        EditorMessage.IMPORTED -> R.string.editor_imported
                        EditorMessage.EXPORTED -> R.string.editor_exported
                    },
                ),
                actionText = stringResource(R.string.controller_ok),
                onAction = viewModel::dismissMessage,
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
            )
            LaunchedEffect(message) {
                kotlinx.coroutines.delay(2_500)
                viewModel.dismissMessage()
            }
        }

        if (state.presetMenuOpen) {
            RpDialog(
                title = stringResource(R.string.editor_presets),
                text = stringResource(R.string.editor_presets_text),
                confirmText = stringResource(R.string.controller_cancel),
                onConfirm = { viewModel.setPresetMenuOpen(false) },
                onDismissRequest = { viewModel.setPresetMenuOpen(false) },
                content = {
                    Column {
                        BuiltInLayouts.all
                            .filter { it.orientation == state.layout?.orientation }
                            .forEach { preset ->
                                SettingRow(title = preset.name, onClick = { viewModel.resetToPreset(preset.id) })
                            }
                    }
                },
            )
        }

        if (state.switchDialogOpen) {
            val switchSpec = state.selectedIndex?.let { state.layout?.controls?.getOrNull(it) }
            SwitchTargetDialog(
                choices = state.layoutChoices.filter { it.id != state.layout?.id },
                selectedId = switchSpec?.params?.switchLayoutId.orEmpty(),
                onPick = { id ->
                    viewModel.setSwitchTarget(id)
                    viewModel.setSwitchDialogOpen(false)
                },
                onDismiss = { viewModel.setSwitchDialogOpen(false) },
            )
        }

        if (drivingDialog) {
            DrivingDialog(
                onAdd = { kind ->
                    viewModel.addDriving(kind)
                    drivingDialog = false
                },
                onDismiss = { drivingDialog = false },
            )
        }

        if (state.comboDialogOpen) {
            ComboDialog(
                onAdd = viewModel::addCombo,
                onDismiss = { viewModel.setComboDialogOpen(false) },
            )
        }
    }
}

/** Pilihan tombol untuk dialog "Tambah tombol": label singkat di layar, nama, dan bit tombolnya. */
private class ComboChoice(
    val label: String,
    val name: String,
    val mask: Int,
    val l2: Boolean = false,
    val r2: Boolean = false,
)

private val comboChoices: List<ComboChoice> = listOf(
    ComboChoice("X", "Cross", ControllerButton.CROSS),
    ComboChoice("O", "Circle", ControllerButton.MOON),
    ComboChoice("SQ", "Square", ControllerButton.BOX),
    ComboChoice("TRI", "Triangle", ControllerButton.PYRAMID),
    ComboChoice("L1", "Bahu kiri", ControllerButton.L1),
    ComboChoice("R1", "Bahu kanan", ControllerButton.R1),
    ComboChoice("L2", "Pelatuk kiri", 0, l2 = true),
    ComboChoice("R2", "Pelatuk kanan", 0, r2 = true),
    ComboChoice("L3", "Tekan joystick kiri", ControllerButton.L3),
    ComboChoice("R3", "Tekan joystick kanan", ControllerButton.R3),
    ComboChoice("OPT", "Options", ControllerButton.OPTIONS),
    ComboChoice("SHR", "Share / Create", ControllerButton.SHARE),
    ComboChoice("PS", "Tombol PS", ControllerButton.PS),
    ComboChoice("TP", "Klik touchpad", ControllerButton.TOUCHPAD),
    ComboChoice("LAY", "Hanya pindah layout (tanpa tombol)", 0),
    ComboChoice("\u2191", "D-pad atas", ControllerButton.DPAD_UP),
    ComboChoice("\u2193", "D-pad bawah", ControllerButton.DPAD_DOWN),
    ComboChoice("\u2190", "D-pad kiri", ControllerButton.DPAD_LEFT),
    ComboChoice("\u2192", "D-pad kanan", ControllerButton.DPAD_RIGHT),
)

/**
 * Dialog tambah tombol, maksimal dua tombol:
 * ketuk tombol A lalu tombol B untuk kombinasi A+B (langsung ditambahkan),
 * atau ketuk tombol yang sama dua kali untuk menambah satu tombol saja.
 */
@Composable
private fun ComboDialog(onAdd: (Int, String, Boolean, Boolean) -> Unit, onDismiss: () -> Unit) {
    var first by remember { mutableStateOf<Int?>(null) }
    val firstChoice = first?.let { comboChoices[it] }
    RpDialog(
        title = "Tambah tombol",
        text = if (firstChoice == null) {
            "Ketuk tombol pertama. Lalu ketuk tombol kedua untuk kombinasi, atau ketuk tombol yang sama lagi untuk menambah satu tombol saja."
        } else {
            "Dipilih: " + firstChoice.label + ". Ketuk tombol kedua untuk kombinasi, atau ketuk " + firstChoice.label + " lagi untuk satu tombol saja."
        },
        confirmText = "Tambah",
        onConfirm = {
            if (firstChoice == null) onDismiss() else onAdd(firstChoice.mask, firstChoice.label, firstChoice.l2, firstChoice.r2)
        },
        onDismissRequest = onDismiss,
        dismissText = "Batal",
        onDismiss = onDismiss,
        content = {
            Column(
                modifier = Modifier
                    .heightIn(max = 240.dp)
            
