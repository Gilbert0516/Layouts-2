package com.dylan.remotepad.core.input.touch

import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlParams
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.SwitchTrigger
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.input.layout.togglePillIn
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class VirtualPadEngineTest {

    private val width = 2000f
    private val height = 1000f

    private fun engine(layout: PadLayout = BuiltInLayouts.standardLandscape(), ps5: Boolean = true): VirtualPadEngine =
        VirtualPadEngine(layout, ps5).apply { setCanvasSize(width, height) }

    private fun PadLayout.center(kind: PadControlKind): Pair<Float, Float> {
        val spec = controls.first { it.kind == kind }
        val box = spec.boxIn(width, height)
        return box.centerX to box.centerY
    }

    private fun PadLayout.index(kind: PadControlKind): Int = controls.indexOfFirst { it.kind == kind }

    private fun PadLayout.radius(kind: PadControlKind): Float =
        controls.first { it.kind == kind }.boxIn(width, height).inscribedRadius

    @Test
    fun `idle output before any input`() {
        val e = engine()
        assertEquals(ControllerState.Idle, e.output.value.state)
        assertFalse(e.output.value.isActive)
    }

    @Test
    fun `releasing one finger keeps the other button held`() {
        val layout = BuiltInLayouts.standardLandscape()
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.FACE_CROSS)
        val (mx, my) = layout.center(PadControlKind.FACE_MOON)
        assertTrue(e.onPointerDown(1, cx, cy, 0L))
        assertTrue(e.onPointerDown(2, mx, my, 1L))
        assertEquals(ControllerButton.CROSS or ControllerButton.MOON, e.output.value.state.buttons)
        // 放開第二根手指，第一根必須還按著（畫布層曾經把整個事件當成 Release，兩根一起掉）
        assertTrue(e.onPointerUp(2, 2L))
        assertEquals(ControllerButton.CROSS, e.output.value.state.buttons)
        assertTrue(e.onPointerMove(1, cx, cy, 3L))
        assertEquals(ControllerButton.CROSS, e.output.value.state.buttons)
    }

    @Test
    fun `events of an unbound pointer are not consumed`() {
        val e = engine()
        assertFalse(e.onPointerMove(9, width / 2f, height / 2f, 1L))
        assertFalse(e.onPointerUp(9, 2L))
        assertFalse(e.onPointerCancel(9, 3L))
    }

    @Test
    fun `face button press and release`() {
        val layout = BuiltInLayouts.standardLandscape()
        val e = engine(layout)
        val (x, y) = layout.center(PadControlKind.FACE_CROSS)
        assertTrue(e.onPointerDown(1, x, y, 0L))
        assertEquals(ControllerButton.CROSS, e.output.value.state.buttons)
        assertTrue(layout.index(PadControlKind.FACE_CROSS) in e.output.value.visual.pressed)
        e.onPointerUp(1, 50L)
        assertEquals(0, e.output.value.state.buttons)
        assertTrue(e.output.value.visual.pressed.isEmpty())
    }

    @Test
    fun `pointer outside any control is not consumed`() {
        val e = engine()
        assertFalse(e.onPointerDown(1, width / 2f, height / 2f, 0L))
        assertEquals(ControllerState.Idle, e.output.value.state)
    }

    @Test
    fun `two buttons and a stick at the same time do not interfere`() {
        val layout = BuiltInLayouts.standardLandscape()
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.FACE_CROSS)
        val (r1x, r1y) = layout.center(PadControlKind.R1)
        val (sx, sy) = layout.center(PadControlKind.STICK_LEFT)
        val r = layout.radius(PadControlKind.STICK_LEFT)

        e.onPointerDown(1, cx, cy, 0L)
        e.onPointerDown(2, r1x, r1y, 1L)
        e.onPointerDown(3, sx, sy, 2L)
        e.onPointerMove(3, sx + r, sy, 3L)

        val state = e.output.value.state
        assertEquals(ControllerButton.CROSS or ControllerButton.R1, state.buttons)
        assertEquals(ControllerState.AXIS_MAX, state.leftX)
        assertEquals(0, state.leftY)

        // 放開一根手指，其餘不受影響
        e.onPointerUp(1, 4L)
        assertEquals(ControllerButton.R1, e.output.value.state.buttons)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.leftX)
    }

    @Test
    fun `pointer stays bound to its control after leaving it`() {
        val layout = BuiltInLayouts.standardLandscape()
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.FACE_CROSS)
        val (mx, my) = layout.center(PadControlKind.FACE_MOON)
        e.onPointerDown(1, cx, cy, 0L)
        e.onPointerMove(1, mx, my, 1L)
        assertEquals(ControllerButton.CROSS, e.output.value.state.buttons)
    }

    @Test
    fun `fixed stick dead zone and full deflection`() {
        val stick = PadControlSpec(
            kind = PadControlKind.STICK_LEFT,
            centerX = 0.5f,
            centerY = 0.5f,
            size = 0.4f,
            params = PadControlParams(stickMode = StickMode.FIXED, deadZone = 0.2f, sensitivity = 1f),
        )
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(stick))
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.STICK_LEFT)
        val r = layout.radius(PadControlKind.STICK_LEFT)

        e.onPointerDown(1, cx, cy, 0L)
        e.onPointerMove(1, cx + r * 0.1f, cy, 1L)
        assertEquals(0, e.output.value.state.leftX, "inside dead zone")

        e.onPointerMove(1, cx, cy + r, 2L)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.leftY, "down is positive")

        e.onPointerMove(1, cx - r * 3f, cy, 3L)
        assertEquals(-ControllerState.AXIS_MAX, e.output.value.state.leftX, "clamped beyond radius")

        // 死區外線性重新映射：deadZone 0.2、位置 0.6 → (0.6-0.2)/(0.8) = 0.5
        e.onPointerMove(1, cx + r * 0.6f, cy, 4L)
        val expected = (0.5f * ControllerState.AXIS_MAX).toInt()
        assertTrue(abs(e.output.value.state.leftX - expected) <= 1)
    }

    @Test
    fun `sensitivity scales and clamps`() {
        val stick = PadControlSpec(
            kind = PadControlKind.STICK_RIGHT,
            centerX = 0.5f,
            centerY = 0.5f,
            size = 0.4f,
            params = PadControlParams(stickMode = StickMode.FIXED, deadZone = 0f, sensitivity = 2f),
        )
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(stick))
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.STICK_RIGHT)
        val r = layout.radius(PadControlKind.STICK_RIGHT)
        e.onPointerDown(1, cx, cy, 0L)
        e.onPointerMove(1, cx + r * 0.3f, cy, 1L)
        val expected = (0.6f * ControllerState.AXIS_MAX).toInt()
        assertTrue(abs(e.output.value.state.rightX - expected) <= 1)
        e.onPointerMove(1, cx + r * 0.9f, cy, 2L)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.rightX)
    }

    @Test
    fun `follow stick uses first touch as origin and drags it`() {
        val stick = PadControlSpec(
            kind = PadControlKind.STICK_LEFT,
            centerX = 0.5f,
            centerY = 0.5f,
            size = 0.6f,
            params = PadControlParams(stickMode = StickMode.FOLLOW, deadZone = 0f),
        )
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(stick))
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.STICK_LEFT)
        val r = layout.radius(PadControlKind.STICK_LEFT)

        // 落在偏離中心的位置：原點就是那裡，所以輸出為 0
        e.onPointerDown(1, cx - r * 0.5f, cy, 0L)
        assertEquals(0, e.output.value.state.leftX)

        // 往右拉半個半徑 → 0.5
        e.onPointerMove(1, cx, cy, 1L)
        assertTrue(abs(e.output.value.state.leftX - (0.5f * ControllerState.AXIS_MAX).toInt()) <= 1)

        // 拉出半徑之外，原點跟著走，輸出維持滿值
        e.onPointerMove(1, cx + r * 2f, cy, 2L)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.leftX)
        val offset = e.output.value.visual.stickOffsets.values.first()
        assertTrue(offset.originU!! > 0.5f, "origin moved right")

        // 往回移一點就不是滿值了
        e.onPointerMove(1, cx + r * 1.5f, cy, 3L)
        assertTrue(e.output.value.state.leftX < ControllerState.AXIS_MAX)
    }

    @Test
    fun `dpad resolves eight directions`() {
        val layout = custom(PadControlSpec(PadControlKind.DPAD, 0.25f, 0.5f, 0.3f))
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.DPAD)
        val box = layout.controls.first { it.kind == PadControlKind.DPAD }.boxIn(width, height)
        val d = box.halfWidth * 0.8f

        fun press(dx: Float, dy: Float): Int {
            e.onPointerDown(1, cx + dx, cy + dy, 0L)
            val buttons = e.output.value.state.buttons
            e.onPointerUp(1, 1L)
            return buttons
        }
        assertEquals(ControllerButton.DPAD_UP, press(0f, -d))
        assertEquals(ControllerButton.DPAD_DOWN, press(0f, d))
        assertEquals(ControllerButton.DPAD_LEFT, press(-d, 0f))
        assertEquals(ControllerButton.DPAD_RIGHT, press(d, 0f))
        assertEquals(ControllerButton.DPAD_UP or ControllerButton.DPAD_RIGHT, press(d, -d))
        assertEquals(ControllerButton.DPAD_DOWN or ControllerButton.DPAD_LEFT, press(-d, d))
        assertEquals(0, press(0f, 0f), "center dead zone")
    }

    @Test
    fun `analog trigger is full when pressure is off and graded when on`() {
        val plain = PadControlSpec(PadControlKind.R2, 0.3f, 0.5f, 0.2f)
        val graded = PadControlSpec(
            PadControlKind.L2, 0.7f, 0.5f, 0.2f,
            params = PadControlParams(pressure = true, pressureBase = 0.5f, heightRatio = 1f),
        )
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(plain, graded))
        val e = engine(layout)
        val (x, y) = layout.center(PadControlKind.R2)
        e.onPointerDown(1, x, y, 0L)
        assertEquals(255, e.output.value.state.r2)
        e.onPointerUp(1, 1L)
        assertEquals(0, e.output.value.state.r2)

        val box = graded.boxIn(width, height)
        e.onPointerDown(2, box.centerX, box.top, 2L)
        assertTrue(abs(e.output.value.state.l2 - 128) <= 1, "top edge is pressureBase")
        e.onPointerMove(2, box.centerX, box.bottom, 3L)
        assertEquals(255, e.output.value.state.l2, "bottom edge is full")
    }

    @Test
    fun `touchpad maps to console space and tap sends pulse`() {
        val pad = PadControlSpec(
            kind = PadControlKind.TOUCHPAD,
            centerX = 0.5f,
            centerY = 0.5f,
            size = 0.8f,
            params = PadControlParams(widthRatio = 1f, heightRatio = 0.5f),
        )
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(pad))
        val box = pad.boxIn(width, height)

        val ps5 = engine(layout, ps5 = true)
        ps5.onPointerDown(7, box.right, box.bottom, 0L)
        val touch = ps5.output.value.state.touches.single()
        assertEquals(ControllerButton.TOUCHPAD_WIDTH_PS5 - 1, touch.x)
        assertEquals(ControllerButton.TOUCHPAD_HEIGHT_PS5 - 1, touch.y)

        val ps4 = engine(layout, ps5 = false)
        ps4.onPointerDown(7, box.right, box.bottom, 0L)
        val touch4 = ps4.output.value.state.touches.single()
        assertEquals(ControllerButton.TOUCHPAD_WIDTH - 1, touch4.x)
        assertEquals(ControllerButton.TOUCHPAD_HEIGHT - 1, touch4.y)

        // 短按不移動 → 抬起後送 TOUCHPAD 脈衝，tick 過期後結束
        ps5.onPointerUp(7, 100L)
        assertEquals(ControllerButton.TOUCHPAD, ps5.output.value.state.buttons)
        assertTrue(ps5.output.value.state.touches.isEmpty())
        ps5.tick(200L)
        assertEquals(0, ps5.output.value.state.buttons)
    }

    @Test
    fun `touchpad long drag is not a tap and keeps two touches max`() {
        val pad = PadControlSpec(
            kind = PadControlKind.TOUCHPAD,
            centerX = 0.5f,
            centerY = 0.5f,
            size = 0.8f,
            params = PadControlParams(widthRatio = 1f, heightRatio = 0.5f),
        )
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(pad))
        val e = engine(layout)
        val box = pad.boxIn(width, height)
        e.onPointerDown(1, box.centerX, box.centerY, 0L)
        e.onPointerDown(2, box.centerX + 10f, box.centerY, 1L)
        e.onPointerDown(3, box.centerX + 20f, box.centerY, 2L)
        assertEquals(2, e.output.value.state.touches.size)
        val ids = e.output.value.state.touches.map { it.id }
        assertEquals(ids.distinct().size, ids.size)

        e.onPointerMove(1, box.centerX + 300f, box.centerY, 50L)
        e.onPointerUp(1, 100L)
        assertEquals(0, e.output.value.state.buttons and ControllerButton.TOUCHPAD)
    }

    @Test
    fun `hidden controls are not hit`() {
        val layout = BuiltInLayouts.standardLandscape()
        val idx = layout.index(PadControlKind.FACE_CROSS)
        val hidden = layout.copy(
            controls = layout.controls.mapIndexed { i, c -> if (i == idx) c.copy(visible = false) else c },
        )
        val e = engine(hidden)
        val (x, y) = layout.center(PadControlKind.FACE_CROSS)
        assertFalse(e.onPointerDown(1, x, y, 0L))
    }

    @Test
    fun `mic key is reported separately`() {
        val mic = PadControlSpec(PadControlKind.MIC, 0.5f, 0.5f, 0.2f)
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(mic))
        val e = engine(layout)
        e.onPointerDown(1, width / 2f, height / 2f, 0L)
        assertTrue(e.output.value.micPressed)
        assertEquals(0, e.output.value.state.buttons)
    }

    @Test
    fun `pointer limit is respected`() {
        val face = PadControlSpec(PadControlKind.FACE_CROSS, 0.5f, 0.5f, 0.5f)
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(face))
        val e = VirtualPadEngine(layout, true, PadEngineOptions(maxPointers = 2)).apply { setCanvasSize(width, height) }
        assertTrue(e.onPointerDown(1, width / 2f, height / 2f, 0L))
        assertTrue(e.onPointerDown(2, width / 2f, height / 2f, 0L))
        assertFalse(e.onPointerDown(3, width / 2f, height / 2f, 0L))
    }

    @Test
    fun `cancel and reset clear everything`() {
        val layout = BuiltInLayouts.standardLandscape()
        val e = engine(layout)
        val (x, y) = layout.center(PadControlKind.OPTIONS)
        e.onPointerDown(1, x, y, 0L)
        e.onPointerCancel(1, 1L)
        assertEquals(0, e.output.value.state.buttons)
        e.onPointerDown(2, x, y, 2L)
        e.reset()
        assertEquals(ControllerState.Idle, e.output.value.state)
    }

    // ---- 搖桿／十字鍵合體控件（15 §2.5） ----

    private fun toggleLayout(
        side: com.dylan.remotepad.core.input.layout.PadStickSide,
        mode: com.dylan.remotepad.core.input.layout.StickDpadMode =
            com.dylan.remotepad.core.input.layout.StickDpadMode.STICK,
    ): PadLayout = PadLayout(
        id = "t",
        name = "t",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            PadControlSpec(
                kind = PadControlKind.STICK_DPAD_TOGGLE,
                centerX = 0.5f,
                centerY = 0.5f,
                size = 0.4f,
                params = PadControlParams(toggleMode = mode, toggleSide = side),
            ),
        ),
    )

    /** 搖桿模式：推到右邊就是對應那一根搖桿的 X 軸，另一根不動。 */
    @Test
    fun `toggle in stick mode drives the side it is bound to`() {
        for (side in com.dylan.remotepad.core.input.layout.PadStickSide.entries) {
            val layout = toggleLayout(side)
            val e = engine(layout)
            val (cx, cy) = layout.center(PadControlKind.STICK_DPAD_TOGGLE)
            val r = layout.radius(PadControlKind.STICK_DPAD_TOGGLE)
            assertTrue(e.onPointerDown(1, cx, cy, 0L))
            e.onPointerMove(1, cx + r, cy, 1L)
            val state = e.output.value.state
            if (side == com.dylan.remotepad.core.input.layout.PadStickSide.LEFT) {
                assertTrue(state.leftX > ControllerState.AXIS_MAX / 2, "left axis")
                assertEquals(0, state.rightX)
            } else {
                assertTrue(state.rightX > ControllerState.AXIS_MAX / 2, "right axis")
                assertEquals(0, state.leftX)
            }
            assertEquals(0, state.buttons, "搖桿模式不該送方向鍵位元")
        }
    }

    /** 十字鍵模式：同一個控件改送方向鍵位元，搖桿軸歸零。 */
    @Test
    fun `toggle in dpad mode sends direction buttons`() {
        val layout = toggleLayout(
            com.dylan.remotepad.core.input.layout.PadStickSide.RIGHT,
            com.dylan.remotepad.core.input.layout.StickDpadMode.DPAD,
        )
        val e = engine(layout)
        val (cx, cy) = layout.center(PadControlKind.STICK_DPAD_TOGGLE)
        val r = layout.radius(PadControlKind.STICK_DPAD_TOGGLE)
        assertTrue(e.onPointerDown(1, cx + r * 0.9f, cy, 0L))
        val state = e.output.value.state
        assertEquals(ControllerButton.DPAD_RIGHT, state.buttons)
        assertEquals(0, state.rightX)
        assertEquals(0, state.leftX)
    }

    /**
     * 點下緣膠囊只切模式，不推搖桿；切換要立刻反映在輸出上（15 §2.5）。
     *
     * 順帶驗「切換時要放掉還按著的手指」：不放的話那根手指會帶著舊模式的狀態繼續跑，
     * 按鍵在切完模式之後就黏住了。
     */
    @Test
    fun `tapping the pill switches mode without moving the stick`() {
        val layout = toggleLayout(com.dylan.remotepad.core.input.layout.PadStickSide.LEFT)
        val e = engine(layout)
        val spec = layout.controls[0]
        val (cx, cy) = layout.center(PadControlKind.STICK_DPAD_TOGGLE)
        val r = layout.radius(PadControlKind.STICK_DPAD_TOGGLE)
        val pill = spec.togglePillIn(width, height)!!

        // 先用搖桿模式推一把，確認手指還按著
        assertTrue(e.onPointerDown(1, cx, cy, 0L))
        e.onPointerMove(1, cx + r, cy, 1L)
        assertTrue(e.output.value.state.leftX > 0)

        // 另一根手指點膠囊：吃掉事件、切成十字鍵、原本那根手指的搖桿值要歸零
        assertTrue(e.onPointerDown(2, pill.centerX, pill.centerY, 2L))
        assertEquals(
            com.dylan.remotepad.core.input.layout.StickDpadMode.DPAD,
            e.currentLayout.controls[0].params.toggleMode,
        )
        assertEquals(
            com.dylan.remotepad.core.input.layout.StickDpadMode.DPAD,
            e.output.value.visual.toggleModes[0],
        )
        assertEquals(0, e.output.value.state.leftX, "切模式要放掉還按著的手指")

        // 這一刻按同一個位置送的是方向鍵
        assertTrue(e.onPointerDown(3, cx + r * 0.9f, cy, 3L))
        assertEquals(ControllerButton.DPAD_RIGHT, e.output.value.state.buttons)

        // 再點一次膠囊切回搖桿
        e.onPointerUp(3, 4L)
        assertTrue(e.onPointerDown(4, pill.centerX, pill.centerY, 5L))
        assertEquals(
            com.dylan.remotepad.core.input.layout.StickDpadMode.STICK,
            e.output.value.visual.toggleModes[0],
        )
    }

    /** Dua kontrol gabungan di layout harus menghasilkan dua mode untuk digambar. */
    @Test
    fun `two toggle controls report both toggle modes for drawing`() {
        fun toggle(x: Float, side: com.dylan.remotepad.core.input.layout.PadStickSide) = PadControlSpec(
            kind = PadControlKind.STICK_DPAD_TOGGLE,
            centerX = x,
            centerY = 0.5f,
            size = 0.3f,
            params = PadControlParams(toggleSide = side),
        )
        val e = engine(
            custom(
                toggle(0.2f, com.dylan.remotepad.core.input.layout.PadStickSide.LEFT),
                toggle(0.8f, com.dylan.remotepad.core.input.layout.PadStickSide.RIGHT),
            ),
        )
        assertEquals(2, e.output.value.visual.toggleModes.size)
    }

    // ---- auto-hold, turbo, pindah layout ----

    private fun custom(vararg controls: PadControlSpec): PadLayout =
        BuiltInLayouts.standardLandscape().copy(controls = controls.toList())

    private fun button(kind: PadControlKind, x: Float, params: PadControlParams = PadControlParams()) =
        PadControlSpec(kind = kind, centerX = x, centerY = 0.5f, size = 0.1f, params = params)

    private fun switches(e: VirtualPadEngine, block: () -> Unit): List<PadLayoutSwitch> = runBlocking {
        val events = ArrayList<PadLayoutSwitch>()
        val job = launch(Dispatchers.Unconfined) { e.layoutSwitches.collect { events += it } }
        block()
        job.cancel()
        events
    }

    @Test
    fun `auto hold latches until tapped again`() {
        val e = engine(custom(button(PadControlKind.R2, 0.5f, PadControlParams(autoHold = true))))
        e.onPointerDown(1, 1000f, 500f, 0L)
        e.onPointerUp(1, 10L)
        assertEquals(255, e.output.value.state.r2)
        e.onPointerDown(2, 1000f, 500f, 20L)
        e.onPointerUp(2, 30L)
        assertEquals(0, e.output.value.state.r2)
    }

    @Test
    fun `steering wheel is proportional, clamped and returns to center`() {
        val params = PadControlParams(deadZone = 0f, steerMaxAngle = 90f)
        val e = engine(custom(PadControlSpec(PadControlKind.STEERING, 0.5f, 0.5f, 0.4f, params = params)))
        e.onPointerDown(1, 1000f, 350f, 0L)
        assertEquals(0, e.output.value.state.leftX)
        // Dari atas ke kanan atas = 45 derajat = setengah defleksi
        e.onPointerMove(1, 1106f, 394f, 10L)
        assertTrue(abs(e.output.value.state.leftX - ControllerState.AXIS_MAX / 2) < 300)
        e.onPointerMove(1, 1150f, 500f, 20L)
        e.onPointerMove(1, 1000f, 650f, 30L)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.leftX)
        e.onPointerUp(1, 40L)
        assertEquals(0, e.output.value.state.leftX)
        assertTrue(e.output.value.visual.steerAngles.isEmpty())
    }

    @Test
    fun `last pressed steer button wins and works together with gas`() {
        val e = engine(
            custom(
                button(PadControlKind.STEER_LEFT, 0.2f),
                button(PadControlKind.STEER_RIGHT, 0.5f),
                button(PadControlKind.R2, 0.8f),
            ),
        )
        e.onPointerDown(1, 400f, 500f, 0L)
        e.onPointerDown(2, 1600f, 500f, 1L)
        assertTrue(e.output.value.state.leftX < -32000)
        assertEquals(255, e.output.value.state.r2)
        e.onPointerDown(3, 1000f, 500f, 2L)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.leftX)
        e.onPointerUp(3, 3L)
        assertTrue(e.output.value.state.leftX < -32000)
        e.onPointerUp(1, 4L)
        assertEquals(0, e.output.value.state.leftX)
        assertEquals(255, e.output.value.state.r2)
    }

    @Test
    fun `auto held steer button is released by the opposite one`() {
        val hold = PadControlParams(autoHold = true)
        val e = engine(
            custom(button(PadControlKind.STEER_LEFT, 0.2f, hold), button(PadControlKind.STEER_RIGHT, 0.8f, hold)),
        )
        e.onPointerDown(1, 400f, 500f, 0L)
        e.onPointerUp(1, 1L)
        e.onPointerDown(2, 1600f, 500f, 2L)
        e.onPointerUp(2, 3L)
        assertEquals(ControllerState.AXIS_MAX, e.output.value.state.leftX)
        e.onPointerDown(3, 1600f, 500f, 4L)
        e.onPointerUp(3, 5L)
        assertEquals(0, e.output.value.state.leftX)
    }

    @Test
    fun `turbo pulses while held`() {
        val params = PadControlParams(turbo = true, turboHz = 10)
        val e = engine(custom(button(PadControlKind.FACE_CROSS, 0.5f, params)))
        e.onPointerDown(1, 1000f, 500f, 0L)
        assertEquals(ControllerButton.CROSS, e.output.value.state.buttons)
        e.tick(60L)
        assertEquals(0, e.output.value.state.buttons)
        e.tick(110L)
        assertEquals(ControllerButton.CROSS, e.output.value.state.buttons)
        e.onPointerUp(1, 120L)
        assertEquals(0, e.output.value.state.buttons)
    }

    @Test
    fun `any button kind can switch layout but sticks cannot`() {
        val params = PadControlParams(switchLayoutId = "car")
        val kinds = PadControlKind.entries.filter { it != PadControlKind.STICK_DPAD_TOGGLE }
        for (kind in kinds) {
            val e = engine(custom(button(kind, 0.5f, params)))
            val events = switches(e) { e.onPointerDown(1, 1000f, 500f, 0L) }
            val expected = if (kind.isStick || kind == PadControlKind.STEERING) emptyList() else listOf(PadLayoutSwitch("car", false))
            assertEquals(expected, events, kind.name)
        }
    }

    @Test
    fun `hold switch returns only after the last holding button is released`() {
        val params = PadControlParams(switchLayoutId = "aim", switchTrigger = SwitchTrigger.HOLD)
        val e = engine(custom(button(PadControlKind.L1, 0.2f, params), button(PadControlKind.R1, 0.8f, params)))
        val events = switches(e) {
            e.onPointerDown(1, 400f, 500f, 0L)
            e.onPointerDown(2, 1600f, 500f, 1L)
            e.onPointerUp(1, 2L)
            e.onPointerUp(2, 3L)
        }
        assertEquals(1, events.count { it.targetId == null })
        assertEquals(PadLayoutSwitch(null, true), events.last())
    }

    @Test
    fun `button stays pressed when the next layout does not have it`() {
        val e = engine(custom(button(PadControlKind.FACE_PYRAMID, 0.5f)))
        e.onPointerDown(1, 1000f, 500f, 0L)
        e.switchLayout(custom(button(PadControlKind.FACE_CROSS, 0.2f)))
        assertEquals(ControllerButton.PYRAMID, e.output.value.state.buttons)
        e.onPointerUp(1, 10L)
        assertEquals(0, e.output.value.state.buttons)
    }

    @Test
    fun `reapplying the same layout keeps auto hold`() {
        val layout = custom(button(PadControlKind.R2, 0.5f, PadControlParams(autoHold = true)))
        val e = engine(layout)
        e.onPointerDown(1, 1000f, 500f, 0L)
        e.onPointerUp(1, 10L)
        e.switchLayout(layout)
        assertEquals(255, e.output.value.state.r2)
    }

    @Test
    fun `host may switch layout from inside the collector during reset`() {
        val params = PadControlParams(switchLayoutId = "aim", switchTrigger = SwitchTrigger.HOLD)
        val base = custom(button(PadControlKind.L1, 0.2f, params), button(PadControlKind.R1, 0.8f, params))
        val e = engine(base)
        runBlocking {
            val job = launch(Dispatchers.Unconfined) {
                e.layoutSwitches.collect { e.switchLayout(custom(button(PadControlKind.FACE_CROSS, 0.5f))) }
            }
            e.onPointerDown(1, 400f, 500f, 0L)
            e.onPointerDown(2, 1600f, 500f, 1L)
            e.reset(2L)
            job.cancel()
        }
        assertEquals(0, e.output.value.state.buttons)
    }
}
