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
                    .verticalScroll(rememberScrollState()),
            ) {
                comboChoices.forEachIndexed { index, choice ->
                    SettingRow(
                        title = choice.label + "  " + choice.name,
                        value = if (index == first) "dipilih" else null,
                        onClick = {
                            val f = first
                            when {
                                f == null -> first = index
                                f == index -> onAdd(choice.mask, choice.label, choice.l2, choice.r2)
                                else -> {
                                    val a = comboChoices[f]
                                    onAdd(
                                        a.mask or choice.mask,
                                        a.label + "+" + choice.label,
                                        a.l2 || choice.l2,
                                        a.r2 || choice.r2,
                                    )
                                }
                            }
                        },
                        dense = true,
                    )
                }
            }
        },
    )
}

/** Pilih kontrol mengemudi yang akan ditambahkan. */
@Composable
private fun DrivingDialog(onAdd: (PadControlKind) -> Unit, onDismiss: () -> Unit) {
    RpDialog(
        title = "Kontrol mengemudi",
        text = "Pilih kontrol, lalu geser ke posisi yang diinginkan. Semuanya menggerakkan analog kiri.",
        confirmText = "Tutup",
        onConfirm = onDismiss,
        onDismissRequest = onDismiss,
        content = {
            Column {
                SettingRow(title = "Setir", subtitle = "Diputar dengan jari", onClick = { onAdd(PadControlKind.STEERING) })
                SettingRow(title = "Tombol belok kiri", onClick = { onAdd(PadControlKind.STEER_LEFT) })
                SettingRow(title = "Tombol belok kanan", onClick = { onAdd(PadControlKind.STEER_RIGHT) })
            }
        },
    )
}

/** Baris "ganti gambar" (dan "hapus gambar" kalau sudah ada gambar) untuk satu kunci gambar. */
@Composable
private fun SkinRows(title: String, key: String, onPick: (String) -> Unit, onClear: (String) -> Unit) {
    SettingRow(title = title, subtitle = "Pilih gambar dari galeri", onClick = { onPick(key) })
    if (ButtonSkins.get(key) != null) {
        SettingRow(title = "Hapus gambar: " + title, onClick = { onClear(key) })
    }
}

/** 收起後留在邊緣的把手：箭頭指向面板會滑出來的方向。 */
@Composable
private fun PanelHandle(atStart: Boolean, onClick: () -> Unit) {
    val colors = RemotePadTheme.colors
    val description = stringResource(R.string.editor_panel_expand)
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RemotePadTheme.shapes.panel)
            .background(colors.surfaceElevated.copy(alpha = 0.92f))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        RpChevronEndIcon(modifier = if (atStart) Modifier else Modifier.rotate(180f))
    }
}

/** 面板頂部的小圖示按鈕（換邊、收起）。 */
@Composable
private fun PanelIconButton(description: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RemotePadTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Pilihan mode joystick kanan: Fixed / Follow / Swipe. */
@Composable
private fun StickModeRows(current: StickMode, onSelect: (StickMode) -> Unit) {
    val colors = RemotePadTheme.colors
    Text(text = "Mode joystick", style = RemotePadTheme.type.bodySmall.localized(), color = colors.textSecondary)
    SettingRow(
        title = "Tetap (Fixed)",
        subtitle = "Joystick bulat biasa",
        value = if (current == StickMode.FIXED) "Aktif" else null,
        onClick = { onSelect(StickMode.FIXED) },
    )
    SettingRow(
        title = "Mengikuti jari (Follow)",
        subtitle = "Titik awal ikut jari",
        value = if (current == StickMode.FOLLOW) "Aktif" else null,
        onClick = { onSelect(StickMode.FOLLOW) },
    )
    SettingRow(
        title = "Geser kamera (Swipe)",
        subtitle = "Geser jari langsung memutar kamera",
        value = if (current == StickMode.SWIPE) "Aktif" else null,
        onClick = { onSelect(StickMode.SWIPE) },
    )
    SettingRow(
        title = "Mouse-like (flick)",
        subtitle = "Geseran ditabung, flick cepat tetap berputar",
        value = if (current == StickMode.MOUSE_LIKE) "Aktif" else null,
        onClick = { onSelect(StickMode.MOUSE_LIKE) },
    )
}

/** Pengaturan khusus mode SWIPE: sensitivitas, dead zone, dan ukuran area. */
@Composable
private fun SwipeSettings(
    selected: PadControlSpec,
    onSensitivity: (Float) -> Unit,
    onDeadZone: (Float) -> Unit,
    onSwipeArea: (Float, Float) -> Unit,
    onSwipeFill: () -> Unit,
    onAntiDeadZone: (Float) -> Unit,
    onMouseQueueMax: (Float) -> Unit,
    onMouseDrainSpeed: (Float) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val labelStyle = RemotePadTheme.type.bodySmall.localized()
    val params = selected.params
    val widthRatio = (if (params.widthRatio > 0f) params.widthRatio else SwipeZone.DEFAULT_WIDTH_RATIO)
        .coerceIn(EditorLogic.MIN_AREA_RATIO, EditorLogic.MAX_AREA_RATIO)
    val heightRatio = (if (params.heightRatio > 0f) params.heightRatio else SwipeZone.DEFAULT_HEIGHT_RATIO)
        .coerceIn(EditorLogic.MIN_AREA_RATIO, EditorLogic.MAX_AREA_RATIO)

    Text(text = "Sensitivitas (naikkan bila kamera lambat): " + "%.2f".format(params.sensitivity), style = labelStyle, color = colors.textSecondary)
    Slider(
        value = params.sensitivity,
        onValueChange = onSensitivity,
        valueRange = EditorLogic.MIN_SENSITIVITY..EditorLogic.MAX_SENSITIVITY,
    )
    Text(text = "Dead zone game: " + "%.2f".format(params.deadZone), style = labelStyle, color = colors.textSecondary)
    Slider(
        value = params.deadZone,
        onValueChange = onDeadZone,
        valueRange = 0f..EditorLogic.MAX_DEAD_ZONE,
    )
    if (selected.isMouseZone) {
        Text(text = "Anti-Deadzone: " + "%.2f".format(params.antiDeadZone), style = labelStyle, color = colors.textSecondary)
        Slider(value = params.antiDeadZone, onValueChange = onAntiDeadZone, valueRange = 0f..0.4f)
        Text(text = "Max Queue: " + "%.2f".format(params.mouseQueueMax), style = labelStyle, color = colors.textSecondary)
        Slider(value = params.mouseQueueMax, onValueChange = onMouseQueueMax, valueRange = 0.5f..8f)
        Text(text = "Drain Speed: " + "%.2f".format(params.mouseDrainSpeed), style = labelStyle, color = colors.textSecondary)
        Slider(value = params.mouseDrainSpeed, onValueChange = onMouseDrainSpeed, valueRange = 0.25f..3f)
    }
    Text(text = "Lebar area: " + "%.2f".format(widthRatio), style = labelStyle, color = colors.textSecondary)
    Slider(
        value = widthRatio,
        onValueChange = { onSwipeArea(it, params.heightRatio) },
        valueRange = EditorLogic.MIN_AREA_RATIO..EditorLogic.MAX_AREA_RATIO,
    )
    Text(text = "Tinggi area: " + "%.2f".format(heightRatio), style = labelStyle, color = colors.textSecondary)
    Slider(
        value = heightRatio,
        onValueChange = { onSwipeArea(params.widthRatio, it) },
        valueRange = EditorLogic.MIN_AREA_RATIO..EditorLogic.MAX_AREA_RATIO,
    )
    SettingRow(
        title = "Ukuran area bawaan",
        subtitle = "Kembalikan lebar dan tinggi area ke bawaan",
        onClick = { onSwipeArea(0f, 0f) },
    )
    SettingRow(
        title = "Isi separuh layar kanan",
        subtitle = "Pindahkan area swipe ke sisi kanan layar",
        onClick = onSwipeFill,
    )
}

@Composable
private fun EditorPanel(
    state: EditorUiState,
    onSize: (Float) -> Unit,
    onOpacity: (Float) -> Unit,
    onToggleVisible: () -> Unit,
    onStickMode: (StickMode) -> Unit,
    onSensitivity: (Float) -> Unit,
    onDeadZone: (Float) -> Unit,
    onSwipeArea: (Float, Float) -> Unit,
    onSwipeFill: () -> Unit,
    onAntiDeadZone: (Float) -> Unit,
    onMouseQueueMax: (Float) -> Unit,
    onMouseDrainSpeed: (Float) -> Unit,
    onPresetMenu: () -> Unit,
    onSwapSide: () -> Unit,
    onCollapse: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onSave: () -> Unit,
    onDone: () -> Unit,
    onPickSkin: (String) -> Unit,
    onClearSkin: (String) -> Unit,
    onAddCombo: () -> Unit,
    onRemoveCombo: () -> Unit,
    onComboTiming: (Long, Long) -> Unit,
    onAddDriving: () -> Unit,
    onSteerMaxAngle: (Float) -> Unit,
    onSplitDpad: () -> Unit,
    onAutoHold: (Boolean) -> Unit,
    onTurbo: (Boolean) -> Unit,
    onTurboRate: () -> Unit,
    onPickSwitchTarget: () -> Unit,
    onSwitchTrigger: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val selected = state.selectedIndex?.let { state.layout?.controls?.getOrNull(it) }
    Column(
        modifier = modifier
            .width(260.dp)
            .background(colors.surfaceElevated.copy(alpha = 0.92f), RemotePadTheme.shapes.panel)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = state.layout?.name ?: "",
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            PanelIconButton(
                description = stringResource(R.string.editor_panel_swap_side),
                onClick = onSwapSide,
            ) {
                RpSwapSidesIcon()
            }
            PanelIconButton(
                description = stringResource(R.string.editor_panel_collapse),
                onClick = onCollapse,
            ) {
                // 箭頭指向面板收起去的那一側
                RpChevronEndIcon(
                    modifier = if (state.panelSide == PanelSide.START) Modifier.rotate(180f) else Modifier,
                )
            }
        }
        SettingRow(
            title = "+ Tambah tombol",
            subtitle = "Tombol tambahan atau kombinasi",
            onClick = onAddCombo,
        )
        SettingRow(
            title = "+ Kontrol mengemudi",
            subtitle = "Setir, belok kiri, belok kanan",
            onClick = onAddDriving,
        )
        SectionLabel(text = stringResource(R.string.editor_section_control))
        if (selected == null) {
            Text(
                text = stringResource(R.string.editor_select_hint),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textSecondary,
            )
        } else {
            Text(text = PadLabels.of(selected.kind), style = RemotePadTheme.type.label, color = colors.textMuted)
            Text(text = stringResource(R.string.editor_size), style = RemotePadTheme.type.bodySmall.localized(), color = colors.textSecondary)
            Slider(
                value = selected.size,
                onValueChange = onSize,
                valueRange = com.dylan.remotepad.core.input.layout.PadControlSpec.MIN_SIZE..EditorLogic.MAX_EDIT_SIZE,
            )
            Text(text = stringResource(R.string.editor_opacity), style = RemotePadTheme.type.bodySmall.localized(), color = colors.textSecondary)
            Slider(
                value = selected.opacity,
                onValueChange = onOpacity,
                // Area SWIPE boleh 0.0: tak terlihat saat bermain tapi tetap menerima sentuhan
                valueRange = selected.minOpacity..1f,
            )
            // Setir selalu bulat, jadi cukup diatur lewat ukuran.
            if (!selected.isSwipeZone && selected.kind != PadControlKind.STEERING) {
                val p = selected.params
                val wr = if (p.widthRatio > 0f) p.widthRatio else selected.kind.defaultWidthRatio
                val hr = if (p.heightRatio > 0f) p.heightRatio else selected.kind.defaultHeightRatio
                Text(text = "Lebar tombol", color = colors.textSecondary)
                Slider(value = wr.coerceIn(0.3f, 8f), onValueChange = { onSwipeArea(it, p.heightRatio) }, valueRange = 0.3f..8f)
                Text(text = "Tinggi tombol", color = colors.textSecondary)
                Slider(value = hr.coerceIn(0.3f, 8f), onValueChange = { onSwipeArea(p.widthRatio, it) }, valueRange = 0.3f..8f)
            }
            SettingRow(
                title = stringResource(if (selected.visible) R.string.editor_hide else R.string.editor_show),
                onClick = onToggleVisible,
            )
            if (selected.kind == PadControlKind.STICK_RIGHT) {
                StickModeRows(current = selected.params.stickMode, onSelect = onStickMode)
                if (selected.isSwipeZone) {
                    SwipeSettings(
                        selected = selected,
                        onSensitivity = onSensitivity,
                        onDeadZone = onDeadZone,
                        onSwipeArea = onSwipeArea,
                        onSwipeFill = onSwipeFill,
                        onAntiDeadZone = onAntiDeadZone,
                        onMouseQueueMax = onMouseQueueMax,
                        onMouseDrainSpeed = onMouseDrainSpeed,
                    )
                }
            }
            if (selected.kind == PadControlKind.STEERING) {
                val p = selected.params
                Text(text = "Sudut putar maksimum: " + p.steerMaxAngle.toInt() + "\u00B0", color = colors.textSecondary)
                Slider(
                    value = p.steerMaxAngle,
                    onValueChange = onSteerMaxAngle,
                    valueRange = PadControlParams.MIN_STEER_ANGLE..PadControlParams.MAX_STEER_ANGLE,
                )
                Text(text = "Sensitivitas: " + "%.2f".format(p.sensitivity), color = colors.textSecondary)
                Slider(value = p.sensitivity.coerceIn(0.25f, 3f), onValueChange = onSensitivity, valueRange = 0.25f..3f)
                Text(text = "Dead zone: " + "%.2f".format(p.deadZone), color = colors.textSecondary)
                Slider(value = p.deadZone.coerceIn(0f, 0.5f), onValueChange = onDeadZone, valueRange = 0f..0.5f)
            }
            val skinId = selected.params.skinId
            val knobKey = skinId + ButtonSkins.KNOB_SUFFIX
            when {
                selected.isSwipeZone -> SkinRows("Gambar area swipe", skinId, onPickSkin, onClearSkin)
                selected.kind.isStick -> {
                    SkinRows("Gambar dasar joystick", skinId, onPickSkin, onClearSkin)
                    SkinRows("Gambar bulatan joystick", knobKey, onPickSkin, onClearSkin)
                }
                selected.kind == PadControlKind.STICK_DPAD_TOGGLE -> {
                    SkinRows("Gambar dasar joystick", skinId, onPickSkin, onClearSkin)
                    SkinRows("Gambar bulatan joystick", knobKey, onPickSkin, onClearSkin)
                    SkinRows("Gambar mode D-pad", skinId + ButtonSkins.DPAD_SUFFIX, onPickSkin, onClearSkin)
                    SkinRows("Gambar tombol ganti mode", skinId + ButtonSkins.PILL_SUFFIX, onPickSkin, onClearSkin)
                }
                selected.kind == PadControlKind.STEERING -> SkinRows("Gambar setir", skinId, onPickSkin, onClearSkin)
                else -> SkinRows("Ganti gambar tombol", skinId, onPickSkin, onClearSkin)
            }
            if (selected.kind == PadControlKind.DPAD) {
                SettingRow(
                    title = "Pisahkan D-pad jadi 4 tombol",
                    subtitle = "Atas, bawah, kiri, kanan berdiri sendiri",
                    onClick = onSplitDpad,
                )
            }
            if (selected.kind == PadControlKind.COMBO) {
                val p = selected.params
                Text(text = "Jeda tombol kedua: ${p.comboStaggerMs} ms", color = colors.textSecondary)
                Slider(value = p.comboStaggerMs.toFloat(), onValueChange = { onComboTiming(it.toLong(), p.comboHoldMs) }, valueRange = 0f..1000f)
                Text(text = "Lama tahan saat diketuk: ${p.comboHoldMs} ms", color = colors.textSecondary)
                Slider(value = p.comboHoldMs.toFloat(), onValueChange = { onComboTiming(p.comboStaggerMs, it.toLong()) }, valueRange = 0f..3000f)
            }
            if (selected.kind == PadControlKind.COMBO || selected.kind.isDriving) {
                SettingRow(title = "Hapus tombol ini", onClick = onRemoveCombo)
            }
            if (selected.kind.supportsAutoActions) {
                val params = selected.params
                SettingRow(
                    title = "Tahan otomatis",
                    subtitle = "Ketuk sekali = tertahan terus, ketuk lagi = lepas",
                    value = if (params.autoHold) "Aktif" else "Mati",
                    onClick = { onAutoHold(!params.autoHold) },
                )
                SettingRow(
                    title = "Tekan otomatis (turbo)",
                    subtitle = "Ditekan-lepas sendiri selama ditahan",
                    value = if (params.turbo) "Aktif" else "Mati",
                    onClick = { onTurbo(!params.turbo) },
                )
                if (params.turbo) {
                    SettingRow(
                        title = "Kecepatan turbo",
                        value = params.turboHz.toString() + " kali/detik",
                        onClick = onTurboRate,
                    )
                }
            }
            if (selected.kind.supportsLayoutSwitch) {
                val params = selected.params
                val switchName = when {
                    params.switchLayoutId.isBlank() -> "Tidak ada"
                    else -> state.layoutChoices.firstOrNull { it.id == params.switchLayoutId }?.name
                        ?: "(layout tidak ditemukan)"
                }
                SettingRow(
                    title = "Pindah layout",
                    subtitle = if (selected.kind == PadControlKind.STICK_DPAD_TOGGLE) {
                        "Hanya saat dalam mode D-pad"
                    } else {
                        "Pindah ke layout lain saat tombol ini dipakai"
                    },
                    value = switchName,
                    onClick = onPickSwitchTarget,
                )
                if (params.switchLayoutId.isNotBlank()) {
                    SettingRow(
                        title = "Pindah saat",
                        value = if (params.switchTrigger == SwitchTrigger.PRESS) "Ditekan (menetap)" else "Ditahan (kembali saat dilepas)",
                        onClick = onSwitchTrigger,
                    )
                }
            }
        }

        SectionLabel(text = stringResource(R.string.editor_section_layout))
        SettingRow(title = stringResource(R.string.editor_presets), onClick = onPresetMenu)
        SettingRow(title = stringResource(R.string.editor_export), subtitle = stringResource(R.string.editor_export_subtitle), onClick = onExport)
        SettingRow(title = stringResource(R.string.editor_import), subtitle = stringResource(R.string.editor_import_subtitle), onClick = onImport)

        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(text = stringResource(R.string.editor_close), onClick = onDone)
            PrimaryButton(text = stringResource(R.string.editor_save), onClick = onSave, enabled = state.dirty)
        }
        if (state.dirty) {
            TextActionButton(text = stringResource(R.string.editor_unsaved), onClick = {}, enabled = false)
        }
    }
}

/** Pilih layout tujuan untuk tombol "pindah layout". */
@Composable
private fun SwitchTargetDialog(
    choices: List<LayoutChoice>,
    selectedId: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    RpDialog(
        title = "Pindah layout",
        text = "Pilih layout tujuan. Saat tombol ini dipakai, layar pindah ke layout tersebut.",
        confirmText = "Tutup",
        onConfirm = onDismiss,
        onDismissRequest = onDismiss,
        content = {
            Column(
                modifier = Modifier
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SettingRow(
                    title = "Tidak pindah layout",
                    value = if (selectedId.isBlank()) "dipilih" else null,
                    onClick = { onPick("") },
                    dense = true,
                )
                choices.forEach { choice ->
                    SettingRow(
                        title = choice.name,
                        value = if (choice.id == selectedId) "dipilih" else null,
                        onClick = { onPick(choice.id) },
                        dense = true,
                    )
                }
            }
        },
    )
}
