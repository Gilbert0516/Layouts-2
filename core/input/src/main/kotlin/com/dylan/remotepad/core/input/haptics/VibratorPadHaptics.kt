package com.dylan.remotepad.core.input.haptics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 以手機震動器實作 [PadHaptics]。
 *
 * rumble 事件可能一秒來幾十次，每次都重排震動會卡頓，所以同振幅的事件在脈衝期間內不重排。
 */
class VibratorPadHaptics(context: Context) : PadHaptics {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    private val supportsAmplitude: Boolean = vibrator?.hasAmplitudeControl() == true

    private var lastAmplitude = 0
    private var lastUntilMs = 0L

    val available: Boolean get() = vibrator?.hasVibrator() == true

    override fun rumble(left: Int, right: Int) {
        val pulse = RumbleMapper.rumble(left, right)
        if (pulse.isSilent) {
            stop()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (pulse.amplitude == lastAmplitude && now < lastUntilMs) return
        play(pulse)
        lastAmplitude = pulse.amplitude
        lastUntilMs = now + pulse.durationMs
    }

    override fun buttonTap(strength: Int) {
        val pulse = RumbleMapper.buttonTap(strength)
        if (!pulse.isSilent) play(pulse)
    }

    override fun stop() {
        lastAmplitude = 0
        lastUntilMs = 0L
        runCatching { vibrator?.cancel() }
    }

    private fun play(pulse: RumblePulse) {
        val target = vibrator ?: return
        if (!target.hasVibrator()) return
        runCatching {
            val amplitude = if (supportsAmplitude) pulse.amplitude else VibrationEffect.DEFAULT_AMPLITUDE
            target.vibrate(VibrationEffect.createOneShot(pulse.durationMs, amplitude))
        }
    }
}
