package com.dylan.remotepad.core.input.motion

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.dylan.remotepad.core.session.Motion
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * 以 SensorManager 產生手柄座標系的 [Motion]（02 §6）。
 *
 * 座標假設：手機橫向握持、螢幕朝自己、充電口在右手邊（`Surface.ROTATION_90`）。
 * 手柄座標系為 X 向右、Y 向上、Z 朝向玩家；此時手機的 Y 軸對應手柄 X、手機 -X 對應手柄 Y。
 * 加速度以 g 為單位；陀螺儀 rad/s；姿態取遊戲旋轉向量的四元數。
 */
class SensorMotionSource(context: Context) : MotionSource {

    private val manager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val gyro: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accel: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val rotation: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    override val available: Boolean get() = manager != null && gyro != null && accel != null

    override val motion: Flow<Motion> = callbackFlow {
        val sensorManager = manager
        if (sensorManager == null || gyro == null || accel == null) {
            close()
            return@callbackFlow
        }
        var gyroX = 0f
        var gyroY = 0f
        var gyroZ = 0f
        var accelX = 0f
        var accelY = 1f
        var accelZ = 0f
        var orientX = 0f
        var orientY = 0f
        var orientZ = 0f
        var orientW = 1f
        val quaternion = FloatArray(4)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_GYROSCOPE -> {
                        // 手機 (x, y, z) → 手柄 (y, -x, z)
                        gyroX = event.values[1]
                        gyroY = -event.values[0]
                        gyroZ = event.values[2]
                    }

                    Sensor.TYPE_ACCELEROMETER -> {
                        accelX = event.values[1] / SensorManager.GRAVITY_EARTH
                        accelY = -event.values[0] / SensorManager.GRAVITY_EARTH
                        accelZ = event.values[2] / SensorManager.GRAVITY_EARTH
                    }

                    Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                        SensorManager.getQuaternionFromVector(quaternion, event.values)
                        // getQuaternionFromVector 回 (w, x, y, z)
                        orientW = quaternion[0]
                        orientX = quaternion[2]
                        orientY = -quaternion[1]
                        orientZ = quaternion[3]
                    }

                    else -> return
                }
                trySendBlocking(
                    Motion(gyroX, gyroY, gyroZ, accelX, accelY, accelZ, orientX, orientY, orientZ, orientW),
                )
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        sensorManager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
        rotation?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        awaitClose { sensorManager.unregisterListener(listener) }
    }.conflate()
}
