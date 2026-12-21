package com.dylan.remotepad.core.input.gamepad

import com.dylan.remotepad.core.input.gamepad.AndroidInput as K
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GamepadMappingJsonTest {
    @Test
    fun `defaults round trip`() {
        for (m in listOf(DefaultMappings.standard, DefaultMappings.nintendo, DefaultMappings.sony)) {
            assertEquals(m, GamepadMappingJson.decode(GamepadMappingJson.encode(m)).getOrThrow())
        }
    }

    @Test
    fun `wrong version fails`() {
        val text = GamepadMappingJson.encode(DefaultMappings.standard.copy(version = 9))
        assertTrue(GamepadMappingJson.decode(text).isFailure)
        assertTrue(GamepadMappingJson.decode("nope").isFailure)
    }

    @Test
    fun `vendor selects layout`() {
        assertEquals("Nintendo", DefaultMappings.forDevice(DefaultMappings.VENDOR_NINTENDO, 0x2009).name)
        assertEquals("Official", DefaultMappings.forDevice(DefaultMappings.VENDOR_SONY, 0x0ce6).name)
        assertEquals("Standard", DefaultMappings.forDevice(DefaultMappings.VENDOR_MICROSOFT, 0x02fd).name)
        assertEquals("Generic", DefaultMappings.forDevice(0, 0).name)
    }
}

class GamepadTranslatorTest {

    @Test
    fun `face buttons follow the mapping`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        assertTrue(t.onKey(K.KEYCODE_BUTTON_A, true))
        assertEquals(ControllerButton.CROSS, t.state.value.buttons)
        t.onKey(K.KEYCODE_BUTTON_A, false)
        assertEquals(ControllerState.Idle, t.state.value)

        val n = GamepadTranslator(DefaultMappings.nintendo)
        n.onKey(K.KEYCODE_BUTTON_A, true)
        assertEquals(ControllerButton.MOON, n.state.value.buttons)
    }

    @Test
    fun `unmapped keys are not consumed`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        assertFalse(t.onKey(9999, true))
        assertEquals(ControllerState.Idle, t.state.value)
    }

    @Test
    fun `select plus start becomes PS and suppresses the individual keys`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        t.onKey(K.KEYCODE_BUTTON_SELECT, true)
        assertEquals(ControllerButton.SHARE, t.state.value.buttons)
        t.onKey(K.KEYCODE_BUTTON_START, true)
        assertEquals(ControllerButton.PS, t.state.value.buttons)
        t.onKey(K.KEYCODE_BUTTON_START, false)
        assertEquals(ControllerButton.SHARE, t.state.value.buttons)
    }

    @Test
    fun `digital and analog triggers`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        t.onKey(K.KEYCODE_BUTTON_R2, true)
        assertEquals(255, t.state.value.r2)
        t.onKey(K.KEYCODE_BUTTON_R2, false)
        t.onAxes(mapOf(K.AXIS_LTRIGGER to 0.5f))
        assertEquals(128, t.state.value.l2)
        t.onAxes(mapOf(K.AXIS_BRAKE to 1f))
        assertEquals(255, t.state.value.l2)
    }

    @Test
    fun `sticks with dead zone and inversion`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        t.onAxes(mapOf(K.AXIS_X to 0.05f, K.AXIS_Y to -1f, K.AXIS_Z to 1f, K.AXIS_RZ to 0.55f))
        val s = t.state.value
        assertEquals(0, s.leftX)
        assertEquals(-ControllerState.AXIS_MAX, s.leftY)
        assertEquals(ControllerState.AXIS_MAX, s.rightX)
        assertTrue(kotlin.math.abs(s.rightY - (0.5f * ControllerState.AXIS_MAX).toInt()) <= 1)

        val inverted = DefaultMappings.standard.copy(
            axes = DefaultMappings.standard.axes + (K.AXIS_Y to AxisBinding(AxisTarget.LEFT_Y, invert = true, deadZone = 0f)),
        )
        val ti = GamepadTranslator(inverted)
        ti.onAxes(mapOf(K.AXIS_Y to -1f))
        assertEquals(ControllerState.AXIS_MAX, ti.state.value.leftY)
    }

    @Test
    fun `hat switch becomes dpad`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        t.onAxes(mapOf(K.AXIS_HAT_X to -1f, K.AXIS_HAT_Y to 1f))
        assertEquals(ControllerButton.DPAD_LEFT or ControllerButton.DPAD_DOWN, t.state.value.buttons)
        t.onAxes(mapOf(K.AXIS_HAT_X to 0f, K.AXIS_HAT_Y to 0f))
        assertEquals(0, t.state.value.buttons)
    }

    @Test
    fun `swapping the mapping recomputes and reset clears`() {
        val t = GamepadTranslator(DefaultMappings.standard)
        t.onKey(K.KEYCODE_BUTTON_B, true)
        assertEquals(ControllerButton.MOON, t.state.value.buttons)
        t.mapping = DefaultMappings.nintendo
        assertEquals(ControllerButton.CROSS, t.state.value.buttons)
        t.reset()
        assertEquals(ControllerState.Idle, t.state.value)
    }
}
