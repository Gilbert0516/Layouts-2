package com.dylan.remotepad.core.input

import com.dylan.remotepad.core.input.haptics.RumbleMapper
import com.dylan.remotepad.core.input.motion.MotionToStick
import com.dylan.remotepad.core.input.touch.InputMerger
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.session.Motion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InputMergerTest {

    private val a = ControllerState(buttons = ControllerButton.CROSS)
    private val b = ControllerState(buttons = ControllerButton.MOON)
    private val c = ControllerState(buttons = ControllerButton.BOX)

    @Test
    fun `first state goes out immediately`() {
        val m = InputMerger(250)
        assertEquals(a, m.offer(a, 0L))
    }

    @Test
    fun `states within the interval are merged and the last one wins`() {
        val m = InputMerger(250) // 4ms
        m.offer(a, 0L)
        assertNull(m.offer(b, 1L))
        assertNull(m.offer(c, 2L))
        assertTrue(m.hasPending)
        assertNull(m.flush(3L))
        assertEquals(c, m.flush(4L))
        assertNull(m.flush(10L))
    }

    @Test
    fun `identical state is not resent`() {
        val m = InputMerger(250)
        m.offer(a, 0L)
        assertNull(m.offer(a, 100L))
        assertNull(m.flush(200L))
    }

    @Test
    fun `pending state equal to last sent is dropped on flush`() {
        val m = InputMerger(250)
        m.offer(a, 0L)
        m.offer(b, 1L)
        m.offer(a, 2L)
        assertNull(m.flush(10L))
    }

    @Test
    fun `rate is bounded`() {
        val m = InputMerger(250)
        var sent = 0
        var t = 0L
        repeat(1000) { i ->
            val s = ControllerState(leftX = i)
            if (m.offer(s, t) != null) sent++
            t += 1
            if (m.flush(t) != null) sent++
        }
        assertTrue(sent <= 260, "sent=$sent")
    }
}

class RumbleMapperTest {

    @Test
    fun `zero is silent`() {
        assertTrue(RumbleMapper.rumble(0, 0).isSilent)
        assertTrue(RumbleMapper.buttonTap(0).isSilent)
    }

    @Test
    fun `amplitude is at least the minimum and at most 255`() {
        assertEquals(RumbleMapper.MIN_AMPLITUDE, RumbleMapper.rumble(1, 0).amplitude)
        assertEquals(255, RumbleMapper.rumble(999, 0).amplitude)
        assertEquals(RumbleMapper.RUMBLE_PULSE_MS, RumbleMapper.rumble(100, 0).durationMs)
    }

    @Test
    fun `low frequency motor weighs more than high frequency`() {
        assertTrue(RumbleMapper.rumble(200, 0).amplitude > RumbleMapper.rumble(0, 200).amplitude)
    }

    @Test
    fun `button tap strength grows`() {
        val s1 = RumbleMapper.buttonTap(1)
        val s3 = RumbleMapper.buttonTap(3)
        assertTrue(s3.amplitude > s1.amplitude && s3.durationMs > s1.durationMs)
        assertEquals(RumbleMapper.buttonTap(3), RumbleMapper.buttonTap(9))
    }
}

class MotionToStickTest {

    @Test
    fun `dead zone strips small angular velocity`() {
        val m = MotionToStick(sensitivity = 1f, deadZoneRadPerSec = 0.1f)
        assertEquals(Pair(0f, 0f), m.map(Motion.Neutral.copy(gyroX = 0.05f, gyroY = -0.05f)))
    }

    @Test
    fun `tilting forward moves stick up and yaw left moves stick left`() {
        val m = MotionToStick(sensitivity = 1f, deadZoneRadPerSec = 0f)
        val (x, y) = m.map(Motion.Neutral.copy(gyroX = 0.5f, gyroY = 0.5f))
        assertEquals(-0.5f, x)
        assertEquals(-0.5f, y)
        assertNotNull(x)
    }

    @Test
    fun `output is clamped`() {
        val m = MotionToStick(sensitivity = 10f, deadZoneRadPerSec = 0f)
        val (x, y) = m.map(Motion.Neutral.copy(gyroX = 3f, gyroY = -3f))
        assertEquals(1f, x)
        assertEquals(-1f, y)
    }
}
