package com.dylan.remotepad.feature.controller.mapping

import android.view.MotionEvent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.input.gamepad.AxisTarget
import com.dylan.remotepad.core.input.gamepad.DefaultMappings
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry
import com.dylan.remotepad.core.input.gamepad.GamepadInfo
import com.dylan.remotepad.core.input.gamepad.GamepadMapping
import com.dylan.remotepad.core.input.gamepad.GamepadMappingStore
import com.dylan.remotepad.core.input.gamepad.GamepadTranslator
import com.dylan.remotepad.core.input.gamepad.PadAction
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.ui.input.GamepadEventSink
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GamepadMappingUiState(
    val devices: List<GamepadInfo> = emptyList(),
    val selected: GamepadInfo? = null,
    val mapping: GamepadMapping? = null,
    /** 正在等使用者按鍵的動作。 */
    val capturing: PadAction? = null,
    val dirty: Boolean = false,
    /** 即時測試：目前依映射算出的狀態。 */
    val live: ControllerState = ControllerState.Idle,
    val message: MappingMessage? = null,
)

enum class MappingMessage { SAVED, RESET }

/**
 * 實體手柄映射編輯（01 §4.2：按鍵映射與多組配置，按 vendorId:productId 各存一份）。
 */
@HiltViewModel
class GamepadMappingViewModel @Inject constructor(
    private val registry: GamepadDeviceRegistry,
    private val store: GamepadMappingStore,
) : ViewModel(), GamepadEventSink {

    private val _uiState = MutableStateFlow(GamepadMappingUiState())
    val uiState: StateFlow<GamepadMappingUiState> = _uiState.asStateFlow()

    private var translator: GamepadTranslator? = null

    init {
        viewModelScope.launch {
            registry.devices.collect { devices ->
                _uiState.update { it.copy(devices = devices) }
                val current = _uiState.value.selected
                if (current == null || devices.none { it.deviceId == current.deviceId }) {
                    devices.firstOrNull()?.let { select(it) } ?: _uiState.update { it.copy(selected = null, mapping = null) }
                }
            }
        }
    }

    fun select(device: GamepadInfo) {
        viewModelScope.launch {
            val mapping = store.mappingFor(device)
            translator = GamepadTranslator(mapping)
            _uiState.update { it.copy(selected = device, mapping = mapping, dirty = false, capturing = null, live = ControllerState.Idle) }
        }
    }

    fun startCapture(action: PadAction) = _uiState.update { it.copy(capturing = action) }

    fun cancelCapture() = _uiState.update { it.copy(capturing = null) }

    fun unbind(action: PadAction) = edit { MappingEditLogic.unbind(it, action) }

    fun toggleInvert(target: AxisTarget) = edit { MappingEditLogic.toggleInvert(it, target) }

    fun resetToDefault() {
        val device = _uiState.value.selected ?: return
        val mapping = DefaultMappings.forDevice(device.vendorId, device.productId)
        translator = GamepadTranslator(mapping)
        _uiState.update { it.copy(mapping = mapping, dirty = true, message = MappingMessage.RESET) }
    }

    fun save() {
        val state = _uiState.value
        val device = state.selected ?: return
        val mapping = state.mapping ?: return
        viewModelScope.launch {
            store.save(device, mapping)
            _uiState.update { it.copy(dirty = false, message = MappingMessage.SAVED) }
        }
    }

    fun dismissMessage() = _uiState.update { it.copy(message = null) }

    private fun edit(transform: (GamepadMapping) -> GamepadMapping) {
        val mapping = _uiState.value.mapping ?: return
        val edited = transform(mapping)
        translator?.mapping = edited
        _uiState.update { it.copy(mapping = edited, dirty = true) }
    }

    // ---- 手柄事件：綁定模式下第一個按下的鍵就是答案，否則餵給即時測試 ----

    override fun onGamepadKey(deviceId: Int, keyCode: Int, down: Boolean): Boolean {
        val state = _uiState.value
        if (state.selected?.deviceId != deviceId) return false
        val capturing = state.capturing
        if (capturing != null) {
            if (down) {
                edit { MappingEditLogic.bind(it, capturing, keyCode) }
                _uiState.update { it.copy(capturing = null) }
            }
            return true
        }
        val t = translator ?: return false
        // 未映射的鍵也吃掉，避免返回鍵之類的在測試時觸發導航
        t.onKey(keyCode, down)
        _uiState.update { it.copy(live = t.state.value) }
        return true
    }

    override fun onGamepadMotion(deviceId: Int, event: MotionEvent): Boolean {
        if (_uiState.value.selected?.deviceId != deviceId) return false
        val t = translator ?: return false
        t.onAxes(GamepadDeviceRegistry.axesOf(event, t.mapping.axes.keys))
        _uiState.update { it.copy(live = t.state.value) }
        return true
    }
}
