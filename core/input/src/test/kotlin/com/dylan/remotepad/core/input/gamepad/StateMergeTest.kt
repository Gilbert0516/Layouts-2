package com.dylan.remotepad.core.input.gamepad

import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.session.Motion
import com.dylan.remotepad.core.session.Touch
import kotlin.test.Test
import kotlin.test.assertEquals

class StateMergeTest {
    @Test
    fun `merge takes union, max and larger magnitude`() {
        val a = ControllerState(buttons = ControllerButton.CROSS, l2 = 10, leftX = 100, rightY = -300, touches = listOf(Touch(0, 1, 2)))
        val b = ControllerState(buttons = ControllerButton.L1, l2 = 200, r2 = 5, leftX = -400, rightY = 100, motion = Motion.Neutral)
        val m = a.mergeWith(b)
        assertEquals(ControllerButton.CROSS or ControllerButton.L1, m.buttons)
        assertEquals(200, m.l2)
        assertEquals(5, m.r2)
        assertEquals(-400, m.leftX)
        assertEquals(-300, m.rightY)
        assertEquals(a.touches, m.touches)
        assertEquals(Motion.Neutral, m.motion)
    }

    @Test
    fun `merging with idle is identity`() {
        val a = ControllerState(buttons = ControllerButton.PS, leftY = 7)
        assertEquals(a, a.mergeWith(ControllerState.Idle))
        assertEquals(a, ControllerState.Idle.mergeWith(a))
    }
}
