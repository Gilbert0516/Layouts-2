package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ControllerStateTest {

    @Test
    fun `button toggling is immutable`() {
        val idle = ControllerState.Idle
        val pressed = idle.withButton(ControllerButton.CROSS, true)

        assertEquals(0, idle.buttons)
        assertTrue(pressed.isPressed(ControllerButton.CROSS))
        assertFalse(pressed.isPressed(ControllerButton.MOON))

        val released = pressed.withButton(ControllerButton.CROSS, false)
        assertEquals(0, released.buttons)
    }

    @Test
    fun `multiple buttons combine as a bit mask`() {
        val state = ControllerState.Idle
            .withButton(ControllerButton.L1, true)
            .withButton(ControllerButton.R1, true)
            .withButton(ControllerButton.DPAD_UP, true)

        assertEquals(
            ControllerButton.L1 or ControllerButton.R1 or ControllerButton.DPAD_UP,
            state.buttons,
        )
    }

    @Test
    fun `empty touch slots are marked with minus one`() {
        assertContentEquals(
            intArrayOf(-1, 0, 0, -1, 0, 0),
            ControllerState.Idle.toNativeTouches(),
        )
    }

    @Test
    fun `touches are laid out as id x y pairs`() {
        val state = ControllerState(touches = listOf(Touch(3, 100, 200)))
        assertContentEquals(intArrayOf(3, 100, 200, -1, 0, 0), state.toNativeTouches())
    }

    @Test
    fun `touch coordinates are clamped to the touch pad space`() {
        val state = ControllerState(touches = listOf(Touch(0, 5000, -20)))
        val touches = state.toNativeTouches()
        assertEquals(ControllerButton.TOUCHPAD_MAX_X, touches[1])
        assertEquals(0, touches[2])
    }

    @Test
    fun `touch pad size follows console generation`() {
        assertEquals(1920, ControllerButton.touchpadWidth(isPs5 = false))
        assertEquals(942, ControllerButton.touchpadHeight(isPs5 = false))
        assertEquals(1919, ControllerButton.touchpadWidth(isPs5 = true))
        assertEquals(1079, ControllerButton.touchpadHeight(isPs5 = true))
    }

    @Test
    fun `only the first two touches are sent`() {
        val state = ControllerState(
            touches = listOf(Touch(0, 1, 1), Touch(1, 2, 2), Touch(2, 3, 3)),
        ).normalized()
        assertEquals(2, state.touches.size)
        assertContentEquals(intArrayOf(0, 1, 1, 1, 2, 2), state.toNativeTouches())
    }

    @Test
    fun `motion defaults to the neutral vector`() {
        assertContentEquals(
            floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f),
            ControllerState.Idle.toNativeMotion(),
        )
    }

    @Test
    fun `motion is forwarded in contract order`() {
        val motion = Motion(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f)
        assertContentEquals(
            floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f),
            ControllerState(motion = motion).toNativeMotion(),
        )
    }

    @Test
    fun `axes and triggers are clamped`() {
        val state = ControllerState(
            l2 = 500,
            r2 = -10,
            leftX = 99_999,
            leftY = -99_999,
        ).normalized()

        assertEquals(255, state.l2)
        assertEquals(0, state.r2)
        assertEquals(ControllerState.AXIS_MAX, state.leftX)
        assertEquals(ControllerState.AXIS_MIN, state.leftY)
    }

    @Test
    fun `toNativeArgs returns both contract arrays`() {
        val (touches, motion) = ControllerState.Idle.toNativeArgs()
        assertEquals(6, touches.size)
        assertEquals(10, motion.size)
    }

    @Test
    fun `equal states compare equal so the throttle can skip them`() {
        assertEquals(
            ControllerState(buttons = ControllerButton.PS, leftX = 10),
            ControllerState(buttons = ControllerButton.PS, leftX = 10),
        )
    }
}
