package com.dylan.remotepad.core.input.gamepad

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.VibrationEffect
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.dylan.remotepad.core.data.repo.ControllerMapping
import com.dylan.remotepad.core.data.repo.ControllerMappingRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** 一支已連上的實體手柄。 */
data class GamepadInfo(
    val deviceId: Int,
    val name: String,
    val vendorId: Int,
    val productId: Int,
) {
    val deviceKey: String get() = ControllerMapping.deviceKey(vendorId, productId)
}

/**
 * 列舉與監聽實體手柄（`SOURCE_GAMEPAD | SOURCE_JOYSTICK`，02 §6）。
 */
class GamepadDeviceRegistry(context: Context) {

    private val inputManager: InputManager? = context.getSystemService(InputManager::class.java)

    fun current(): List<GamepadInfo> =
        InputDevice.getDeviceIds().toList().mapNotNull { id: Int -> InputDevice.getDevice(id)?.toInfo() }

    /** 每次有手柄插拔就重新列舉。 */
    val devices: Flow<List<GamepadInfo>> = callbackFlow {
        val manager = inputManager
        trySend(current())
        if (manager == null) {
            awaitClose { }
            return@callbackFlow
        }
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { trySend(current()) }
            override fun onInputDeviceRemoved(deviceId: Int) { trySend(current()) }
            override fun onInputDeviceChanged(deviceId: Int) { trySend(current()) }
        }
        manager.registerInputDeviceListener(listener, null)
        awaitClose { manager.unregisterInputDeviceListener(listener) }
    }

    private fun InputDevice.toInfo(): GamepadInfo? {
        if (isVirtual) return null
        if (!AndroidInput.isGamepadSource(sources)) return null
        return GamepadInfo(deviceId = id, name = name, vendorId = vendorId, productId = productId)
    }

    companion object {
        /** 把 MotionEvent 的軸值整批取出，交給 [GamepadTranslator.onAxes]。 */
        fun axesOf(event: MotionEvent, axes: Collection<Int>): Map<Int, Float> {
            val values = HashMap<Int, Float>(axes.size)
            for (axis in axes) values[axis] = event.getAxisValue(axis)
            return values
        }

        fun isGamepadKey(event: KeyEvent): Boolean =
            AndroidInput.isGamepadSource(event.source) || KeyEvent.isGamepadButton(event.keyCode)

        fun isGamepadMotion(event: MotionEvent): Boolean =
            AndroidInput.isGamepadSource(event.source) && event.action == MotionEvent.ACTION_MOVE

        /**
         * 真正的手柄：帶手柄按鍵或搖桿來源。只有方向鍵來源的裝置不算。
         *
         * [AndroidInput.isGamepadSource] 把 `SOURCE_DPAD` 也算進去，是為了手機上只有十字鍵的小手柄；
         * 但 TV 遙控器的來源正是「鍵盤 + 方向鍵」，照那條規則它也會被當成手柄。TV 串流頁
         * （docs/11 批次 9）要分清楚「接了手柄沒有」與「這個按鍵是不是遙控器按的」，所以另立這一條。
         */
        fun isFullController(deviceId: Int): Boolean {
            val device = InputDevice.getDevice(deviceId) ?: return false
            if (device.isVirtual) return false
            return device.supportsSource(InputDevice.SOURCE_GAMEPAD) ||
                device.supportsSource(InputDevice.SOURCE_JOYSTICK)
        }
    }
}

/** 主機 rumble 轉到手柄本身的震動器（Android 12 以上），沒有就回 false 讓呼叫端退回手機震動。 */
class GamepadRumble {
    fun rumble(deviceId: Int, left: Int, right: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val device = InputDevice.getDevice(deviceId) ?: return false
        val manager = device.vibratorManager
        val ids = manager.vibratorIds
        if (ids.isEmpty()) return false
        val amplitude = maxOf(left, right).coerceIn(0, 255)
        runCatching {
            if (amplitude == 0) {
                manager.cancel()
            } else {
                manager.defaultVibrator.vibrate(VibrationEffect.createOneShot(RUMBLE_MS, amplitude))
            }
        }
        return true
    }

    private companion object {
        const val RUMBLE_MS = 80L
    }
}

/**
 * 映射表來源：core-data 有使用者自訂就用它，否則依 vendor 給預設（01 §4.2 多組配置）。
 */
@Singleton
class GamepadMappingStore @Inject constructor(
    private val repository: ControllerMappingRepository,
) {
    suspend fun mappingFor(device: GamepadInfo): GamepadMapping {
        val stored = repository.load(device.deviceKey)?.mappingJson?.let { GamepadMappingJson.decode(it).getOrNull() }
        return stored ?: DefaultMappings.forDevice(device.vendorId, device.productId)
    }

    suspend fun save(device: GamepadInfo, mapping: GamepadMapping, now: Long = System.currentTimeMillis()) {
        repository.save(
            ControllerMapping(
                deviceKey = device.deviceKey,
                displayName = device.name,
                mappingJson = GamepadMappingJson.encode(mapping),
                updatedAt = now,
            ),
        )
    }

    suspend fun reset(device: GamepadInfo) = repository.delete(device.deviceKey)
}
