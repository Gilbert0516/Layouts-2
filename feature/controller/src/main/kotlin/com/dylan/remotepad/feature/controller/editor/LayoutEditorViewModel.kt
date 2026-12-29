package com.dylan.remotepad.feature.controller.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.repo.PadLayoutRepository
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlParams
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadLayoutJson
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.SwitchTrigger
import com.dylan.remotepad.core.input.layout.separatedDpad
import com.dylan.remotepad.core.input.layout.toPadLayout
import com.dylan.remotepad.core.input.layout.toStored
import com.dylan.remotepad.feature.controller.ControllerRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EditorUiState(
    val layout: PadLayout? = null,
    val isBuiltIn: Boolean = false,
    val selectedIndex: Int? = null,
    val dirty: Boolean = false,
    val safeArea: SafeArea = SafeArea.Full,
    val presetMenuOpen: Boolean = false,
    val message: EditorMessage? = null,
    val saved: Boolean = false,
    /**
     * 這次進編輯器最後一次存檔的佈局 id；沒存過為 null。
     *
     * 內建佈局第一次改動會另存成新 id，離開時要把這個 id 交回手柄頁，
     * 否則手柄頁記的還是內建 id、畫面停在改之前的樣子（19 B2c）。
     */
    val savedLayoutId: String? = null,
    /** 面板展開中；收起後只剩邊緣的把手，整塊畫布都能點。 */
    val panelExpanded: Boolean = true,
    val panelSide: PanelSide = PanelSide.END,
    /** 使用者手動換過邊之後就不再自動跟著選取跑。 */
    val panelPinned: Boolean = false,
    val dragging: Boolean = false,
    val comboDialogOpen: Boolean = false,
    /** Daftar layout tujuan untuk tombol "pindah layout" (arah yang sama dengan layout yang diedit). */
    val layoutChoices: List<LayoutChoice> = emptyList(),
    val switchDialogOpen: Boolean = false,
)

/** Satu layout yang bisa dijadikan tujuan tombol "pindah layout". */
data class LayoutChoice(val id: String, val name: String)

/** 面板停靠的一側；START／END 交給 UI 依語系方向解讀。 */
enum class PanelSide { START, END }

enum class EditorMessage { SAVED, IMPORT_FAILED, IMPORTED, EXPORTED }

/**
 * 佈局編輯器（01 §4.2）：拖曳、縮放、透明度、隱藏、直橫向各自一份、預設、JSON 匯出匯入。
 * 內建佈局不可覆寫，第一次改動時複製成使用者佈局。
 */
@HiltViewModel
class LayoutEditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repository: PadLayoutRepository,
) : ViewModel() {

    private val orientation: PadOrientation =
        if (savedState.get<String>(ControllerRoutes.ARG_ORIENTATION) == "portrait") PadOrientation.PORTRAIT else PadOrientation.LANDSCAPE
    private val requestedId: String? = savedState.get<String>(ControllerRoutes.ARG_LAYOUT)?.ifBlank { null }

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    val isLandscape: Boolean get() = orientation == PadOrientation.LANDSCAPE

    private var width = 0f
    private var height = 0f

    init {
        viewModelScope.launch {
            val stored = requestedId?.let { repository.load(it) }
            val layout = stored?.toPadLayout()
                ?: requestedId?.let(BuiltInLayouts::byId)
                ?: BuiltInLayouts.defaultFor(orientation)
            val builtIn = stored?.isBuiltIn ?: (BuiltInLayouts.byId(layout.id) != null)
            _uiState.update { it.copy(layout = layout, isBuiltIn = builtIn) }
        }
        viewModelScope.launch {
            val dataOrientation =
                if (orientation == PadOrientation.PORTRAIT) LayoutOrientation.PORTRAIT else LayoutOrientation.LANDSCAPE
            repository.observeLayouts(dataOrientation).collect { rows ->
                _uiState.update { state -> state.copy(layoutChoices = rows.map { LayoutChoice(it.layoutId, it.name) }) }
            }
        }
    }

    fun onCanvasSize(w: Float, h: Float) {
        width = w
        height = h
    }

    fun setSafeArea(area: SafeArea) = _uiState.update { it.copy(safeArea = area) }

    fun select(x: Float, y: Float) {
        val layout = _uiState.value.layout ?: return
        val index = EditorLogic.hitTest(layout, x, y, width, height)
        _uiState.update { state ->
            state.copy(
                selectedIndex = index,
                // 點中控件就展開面板；點空白處收起面板，把整塊畫布讓出來
                panelExpanded = index != null,
                panelSide = sideAvoiding(state, index?.let(layout.controls::getOrNull)),
            )
        }
    }

    fun onDragStart(x: Float, y: Float) {
        select(x, y)
        _uiState.update { it.copy(dragging = true) }
    }

    /** 放手時再判一次停靠邊：把控件拖過中線後，面板要讓到另一側去。 */
    fun onDragEnd() = _uiState.update { state ->
        state.copy(
            dragging = false,
            panelSide = sideAvoiding(state, state.selectedIndex?.let { state.layout?.controls?.getOrNull(it) }),
        )
    }

    fun setPanelExpanded(expanded: Boolean) = _uiState.update { it.copy(panelExpanded = expanded) }

    /** 手動換邊：換過就固定住，不再自動跟著選取跑。 */
    fun togglePanelSide() = _uiState.update {
        it.copy(
            panelSide = if (it.panelSide == PanelSide.END) PanelSide.START else PanelSide.END,
            panelPinned = true,
        )
    }

    /** 面板停到選取控件的對側，免得擋住正在編輯的那顆鍵。 */
    private fun sideAvoiding(state: EditorUiState, spec: com.dylan.remotepad.core.input.layout.PadControlSpec?): PanelSide = when {
        state.panelPinned || spec == null -> state.panelSide
        spec.centerX >= 0.5f -> PanelSide.START
        else -> PanelSide.END
    }

    fun drag(dxPx: Float, dyPx: Float) = editSelected { spec, safe ->
        EditorLogic.move(spec, dxPx, dyPx, safe, width, height)
    }

    fun setSize(size: Float) = editSelected { spec, safe -> EditorLogic.resize(spec, size, safe, width, height) }

    fun setOpacity(opacity: Float) = editSelected { spec, _ -> EditorLogic.setOpacity(spec, opacity) }

    fun toggleVisible() = editSelected { spec, _ -> spec.copy(visible = !spec.visible) }

    /** Mode joystick kanan (FIXED / FOLLOW / SWIPE). */
    fun setStickMode(mode: StickMode) = editSelected { spec, _ -> EditorLogic.setStickMode(spec, mode) }

    fun setSensitivity(value: Float) = editSelected { spec, _ -> EditorLogic.setSensitivity(spec, value) }

    fun setDeadZone(value: Float) = editSelected { spec, _ -> EditorLogic.setDeadZone(spec, value) }

    fun setAntiDeadZone(value: Float) = editSelected { spec, _ ->
        val stepped = kotlin.math.round(value * 100f) / 100f
        spec.copy(params = spec.params.copy(antiDeadZone = stepped.coerceIn(0f, 0.4f)))
    }

    fun setMouseQueueMax(value: Float) = editSelected { spec, _ ->
        spec.copy(params = spec.params.copy(mouseQueueMax = value.coerceIn(0.5f, 8f)))
    }

    fun setMouseDrainSpeed(value: Float) = editSelected { spec, _ ->
        spec.copy(params = spec.params.copy(mouseDrainSpeed = value.coerceIn(0.25f, 3f)))
    }

    /** Pindahkan area SWIPE ke separuh kanan layar dengan ukuran bawaan. */
    fun setComboTiming(staggerMs: Long, holdMs: Long) = editSelected { spec, _ ->
        spec.copy(params = spec.params.copy(comboStaggerMs = staggerMs, comboHoldMs = holdMs))
    }

    fun setSkin(id: String) = editSelected { spec, _ -> spec.copy(params = spec.params.copy(skinId = id)) }

    fun fillSwipeRightHalf() = editSelected { spec, safe ->
        EditorLogic.swipeFillRightHalf(spec, safe, width, height)
    }

    /** Ukuran area SWIPE; 0 pada salah satu sisi berarti pakai ukuran bawaan sisi itu. */
    fun setSwipeArea(widthRatio: Float, heightRatio: Float) = editSelected { spec, safe ->
        EditorLogic.setSwipeArea(spec, widthRatio, heightRatio, safe, width, height)
    }

    private fun editSelected(transform: (spec: com.dylan.remotepad.core.input.layout.PadControlSpec, safe: SafeArea) -> com.dylan.remotepad.core.input.layout.PadControlSpec) {
        val state = _uiState.value
        val layout = state.layout ?: return
        val index = state.selectedIndex ?: return
        val edited = layout.copy(
            controls = layout.controls.mapIndexed { i, c -> if (i == index) transform(c, state.safeArea) else c },
        )
        _uiState.update { it.copy(layout = fork(edited, it), isBuiltIn = false, dirty = true) }
    }

    private fun fork(layout: PadLayout, state: EditorUiState): PadLayout =
        EditorLogic.forkIfBuiltIn(layout, state.isBuiltIn, "user.${UUID.randomUUID()}", COPY_SUFFIX)

    fun setComboDialogOpen(open: Boolean) = _uiState.update { it.copy(comboDialogOpen = open) }

    /** Tambah tombol baru (satu tombol = tombol tambahan, beberapa = kombinasi) di tengah layar. */
    fun addCombo(mask: Int, label: String, l2: Boolean = false, r2: Boolean = false) {
        val layout = _uiState.value.layout ?: return
        if (mask == 0 && !l2 && !r2 && label.isBlank()) return
        val spec = PadControlSpec(
            kind = PadControlKind.COMBO,
            centerX = 0.5f,
            centerY = 0.5f,
            size = 0.12f,
            params = PadControlParams(
                comboMask = mask,
                comboLabel = label,
                comboId = UUID.randomUUID().toString().replace("-", "").take(8),
                comboL2 = l2,
                comboR2 = r2,
            ),
        )
        val edited = layout.copy(controls = layout.controls + spec)
        _uiState.update {
            it.copy(
                layout = fork(edited, it),
                isBuiltIn = false,
                dirty = true,
                selectedIndex = edited.controls.lastIndex,
                comboDialogOpen = false,
            )
        }
    }

    /** Tambah setir atau tombol belok ke layout. */
    fun addDriving(kind: PadControlKind) {
        val layout = _uiState.value.layout ?: return
        if (!kind.isDriving) return
        val edited = layout.copy(controls = layout.controls + EditorLogic.newDrivingControl(kind))
        _uiState.update {
            it.copy(layout = fork(edited, it), isBuiltIn = false, dirty = true, selectedIndex = edited.controls.lastIndex)
        }
    }

    fun setSteerMaxAngle(value: Float) = editSelected { spec, _ ->
        val stepped = kotlin.math.round(value / 5f) * 5f
        spec.copy(
            params = spec.params.copy(
                steerMaxAngle = stepped.coerceIn(PadControlParams.MIN_STEER_ANGLE, PadControlParams.MAX_STEER_ANGLE),
            ),
        )
    }

    /** Hapus tombol terpilih; hanya tombol COMBO dan kontrol mengemudi yang boleh dihapus. */
    fun removeSelected() {
        val state = _uiState.value
        val layout = state.layout ?: return
        val index = state.selectedIndex ?: return
        val kind = layout.controls.getOrNull(index)?.kind ?: return
        if (kind != PadControlKind.COMBO && !kind.isDriving) return
        val edited = layout.copy(controls = layout.controls.filterIndexed { i, _ -> i != index })
        _uiState.update { it.copy(layout = fork(edited, it), isBuiltIn = false, dirty = true, selectedIndex = null) }
    }

    /** Pecah D-pad terpilih menjadi 4 tombol terpisah (atas, bawah, kiri, kanan). */
    fun splitSelectedDpad() {
        val state = _uiState.value
        val layout = state.layout ?: return
        val index = state.selectedIndex ?: return
        val spec = layout.controls.getOrNull(index) ?: return
        if (spec.kind != PadControlKind.DPAD) return
        val parts = spec.separatedDpad(width, height)
        val edited = layout.copy(controls = layout.controls.filterIndexed { i, _ -> i != index } + parts)
        _uiState.update { it.copy(layout = fork(edited, it), isBuiltIn = false, dirty = true, selectedIndex = null) }
    }

    /** Tahan otomatis: ketuk sekali = tertahan terus, ketuk lagi = lepas. */
    fun setAutoHold(on: Boolean) = editSelected { spec, _ -> spec.copy(params = spec.params.copy(autoHold = on)) }

    /** Tekan otomatis (turbo): ditekan-lepas sendiri selama ditahan. */
    fun setTurbo(on: Boolean) = editSelected { spec, _ -> spec.copy(params = spec.params.copy(turbo = on)) }

    /** Ganti kecepatan turbo bergilir: 5, 10, 15, 20 kali per detik. */
    fun cycleTurboHz() = editSelected { spec, _ ->
        val hz = spec.params.turboHz
        val next = when {
            hz < 5 -> 5
            hz < 10 -> 10
            hz < 15 -> 15
            hz < 20 -> 20
            else -> 5
        }
        spec.copy(params = spec.params.copy(turboHz = next))
    }

    /** Layout tujuan tombol terpilih; string kosong = tidak pindah layout. */
    fun setSwitchTarget(layoutId: String) =
        editSelected { spec, _ -> spec.copy(params = spec.params.copy(switchLayoutId = layoutId)) }

    fun toggleSwitchTrigger() = editSelected { spec, _ ->
        val next = if (spec.params.switchTrigger == SwitchTrigger.PRESS) SwitchTrigger.HOLD else SwitchTrigger.PRESS
        spec.copy(params = spec.params.copy(switchTrigger = next))
    }

    fun setSwitchDialogOpen(open: Boolean) = _uiState.update { it.copy(switchDialogOpen = open) }

    fun setPresetMenuOpen(open: Boolean) = _uiState.update { it.copy(presetMenuOpen = open) }

    /** 以某套內建佈局重置（保留目前 id 與名稱，內建則複製）。 */
    fun resetToPreset(presetId: String) {
        val preset = BuiltInLayouts.byId(presetId) ?: return
        _uiState.update { state ->
            val current = state.layout
            val base = if (current != null && !state.isBuiltIn) preset.copy(id = current.id, name = current.name) else preset
            state.copy(
                layout = if (state.isBuiltIn || current == null) fork(base, state.copy(isBuiltIn = true)) else base,
                isBuiltIn = false,
                dirty = true,
                selectedIndex = null,
                presetMenuOpen = false,
            )
        }
    }

    fun exportJson(): String? = _uiState.value.layout?.let(PadLayoutJson::encodePretty)

    fun onExported() = _uiState.update { it.copy(message = EditorMessage.EXPORTED) }

    fun importJson(text: String) {
        val imported = PadLayoutJson.decode(text).getOrNull()
        if (imported == null) {
            _uiState.update { it.copy(message = EditorMessage.IMPORT_FAILED) }
            return
        }
        // 匯入的佈局一律成為新的使用者佈局，避免覆蓋內建或他人的 id
        val layout = imported.copy(id = "user.${UUID.randomUUID()}", orientation = orientation)
        _uiState.update { it.copy(layout = layout, isBuiltIn = false, dirty = true, selectedIndex = null, message = EditorMessage.IMPORTED) }
    }

    fun save() {
        val state = _uiState.value
        val layout = state.layout ?: return
        viewModelScope.launch {
            val existing = repository.load(layout.id)
            val sortOrder = existing?.sortOrder ?: (repository.count() + 1)
            val toSave = EditorLogic.forSave(layout, orientation)
            repository.save(toSave.toStored(sortOrder, System.currentTimeMillis(), builtIn = false))
            _uiState.update {
                it.copy(
                    // 存檔後畫面上的佈局也換成存進去的那份，下一次存檔的方向與 id 才一致
                    layout = it.layout?.takeIf { l -> l.id == toSave.id }?.copy(orientation = toSave.orientation) ?: it.layout,
                    dirty = false,
                    saved = true,
                    savedLayoutId = toSave.id,
                    message = EditorMessage.SAVED,
                )
            }
        }
    }

    fun dismissMessage() = _uiState.update { it.copy(message = null) }

    private companion object {
        const val COPY_SUFFIX = "•"
    }
}
