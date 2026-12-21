package com.dylan.remotepad.core.input.touch

import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlParams
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Mode SWIPE untuk STICK_RIGHT: delta, multi-touch, anti-deadzone, auto-reset. */
class VirtualPadEngineSwipeTest {

    private val width = 2000f
    private val height = 1000f
    private val axisMax = ControllerState.AXIS_MAX.toFloat()

    /**
     * Area SWIPE ditaruh paling akhir di daftar (paling "atas" kalau urutan list yang dipakai)
     * untuk membuktikan prioritas hit-test tidak bergantung pada urutan.
     * Area: x 1050..1950, y 0..1000 pada kanvas 2000 x 1000.
     */
    private fun swipeLayout() = PadLayout(
        id = "swipe",
        name = "Swipe",
        orientation = PadOrientation.LANDSCAPE,
        controls = listOf(
            PadControlSpec(PadControlKind.FACE_CROSS, 0.9f, 0.5f, 0.1f),
            PadControlSpec(PadControlKind.STICK_LEFT, 0.15f, 0.6f, 0.3f),
            PadControlSpec(
                PadControlKind.STICK_RIGHT,
                0.75f,
                0.5f,
                0.5f,
                opacity = 0f,
                params = PadControlParams(stickMode = StickMode.SWIPE, deadZone = 0.15f, sensitivity = 1f),
            ),
        ),
    )

    private fun engine(layout: PadLayout = swipeLayout()): VirtualPadEngine =
        VirtualPadEngine(layout, isPs5 = true).apply { setCanvasSize(width, height) }

    private val VirtualPadEngine.state: ControllerState get() = output.value.state

    @Test
    fun `touching down alone sends nothing and delta drives the right stick`() {
        val e = engine()
        assertTrue(e.onPointerDown(1, 1500f, 500f, 0L))
        assertEquals(0, e.state.rightX)
        assertEquals(0, e.state.rightY)

        e.onPointerMove(1, 1560f, 500f, 16L)
        assertTrue(e.state.rightX > 0)
        assertEquals(0, e.state.rightY)

        // Menggeser ke kiri harus memberi nilai negatif; sumbu Y mengikuti koordinat layar.
        e.onPointerMove(1, 1500f, 500f, 32L)
        assertTrue(e.state.rightX < 0)
        e.onPointerMove(1, 1500f, 440f, 48L)
        assertTrue(e.state.rightY < 0)
    }

    @Test
    fun `invisible zone with opacity 0 still receives touches`() {
        val e = engine()
        assertEquals(0f, e.currentLayout.controls.last().opacity)
        assertTrue(e.onPointerDown(1, 1500f, 500f, 0L))
    }

    @Test
    fun `a slow swipe is pushed above the game dead zone`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1503f, 500f, 16L)
        assertTrue(e.state.rightX.toFloat() >= 0.15f * axisMax, "rightX=${e.state.rightX}")
        assertTrue(e.state.rightX < axisMax)
    }

    @Test
    fun `tremor below the slop is ignored`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1501f, 500f, 16L)
        assertEquals(0, e.state.rightX)
    }

    @Test
    fun `diagonal swipe is clamped radially`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1560f, 560f, 16L)
        val x = e.state.rightX.toFloat()
        val y = e.state.rightY.toFloat()
        assertTrue(x > 0f && y > 0f)
        assertTrue(hypot(x, y) <= axisMax + 1f, "magnitude=${hypot(x, y)}")
    }

    @Test
    fun `resting finger resets the stick after the idle timeout`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1560f, 500f, 16L)
        assertTrue(e.state.rightX > 0)

        e.tick(40L)
        assertTrue(e.state.rightX > 0, "belum lewat 45 ms sejak gerak terakhir")

        e.tick(70L)
        assertEquals(0, e.state.rightX)
        assertEquals(0, e.state.rightY)

        // Jari masih menempel dan terikat; gerak baru langsung bekerja lagi.
        assertTrue(e.onPointerMove(1, 1560f, 500f, 80L))
        e.onPointerMove(1, 1620f, 500f, 96L)
        assertTrue(e.state.rightX > 0)
    }

    @Test
    fun `lifting or cancelling the finger resets right away`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1560f, 500f, 16L)
        assertTrue(e.onPointerUp(1, 20L))
        assertEquals(0, e.state.rightX)

        e.onPointerDown(2, 1500f, 500f, 30L)
        e.onPointerMove(2, 1560f, 500f, 46L)
        assertTrue(e.state.rightX > 0)
        assertTrue(e.onPointerCancel(2, 50L))
        assertEquals(0, e.state.rightX)
    }

    @Test
    fun `reset releases a swipe in progress`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1560f, 500f, 16L)
        e.reset(20L)
        assertEquals(0, e.state.rightX)
        assertFalse(e.onPointerMove(1, 1620f, 500f, 30L))
    }

    @Test
    fun `a button on top of the swipe zone still wins`() {
        val e = engine()
        // FACE_CROSS ada di (1800, 500), di dalam area SWIPE
        assertTrue(e.onPointerDown(1, 1800f, 500f, 0L))
        assertEquals(ControllerButton.CROSS, e.state.buttons)
        assertEquals(0, e.state.rightX)

        // Sentuhan di ruang kosong area SWIPE menggerakkan kamera sementara tombol tetap ditekan
        assertTrue(e.onPointerDown(2, 1300f, 500f, 5L))
        e.onPointerMove(2, 1360f, 500f, 21L)
        assertTrue(e.state.rightX > 0)
        assertEquals(ControllerButton.CROSS, e.state.buttons)
    }

    @Test
    fun `left stick and swipe work together without conflict`() {
        val e = engine()
        e.onPointerDown(1, 1500f, 500f, 0L)
        e.onPointerMove(1, 1560f, 500f, 16L)
        val rightBefore = e.state.rightX

        // STICK_LEFT di (300, 600) dengan radius 150
        assertTrue(e.onPointerDown(2, 400f, 600f, 17L))
        assertTrue(e.state.leftX > 0)
        assertEquals(rightBefore, e.state.rightX)

        assertTrue(e.onPointerUp(2, 18L))
        assertEquals(0, e.state.leftX)
        assertEquals(rightBefore, e.state.rightX)
    }

    @Test
    fun `only one pointer drives a swipe zone`() {
        val e = engine()
        assertTrue(e.onPointerDown(1, 1500f, 500f, 0L))
        // Pointer kedua di zona yang sama ditelan (tidak memicu long-press) tapi tidak mengeluarkan apa pun
        assertTrue(e.onPointerDown(2, 1300f, 400f, 1L))
        assertTrue(e.onPointerMove(2, 1360f, 400f, 17L))
        assertEquals(0, e.state.rightX)

        e.onPointerMove(1, 1560f, 500f, 18L)
        assertTrue(e.state.rightX > 0)
        val driven = e.state.rightX
        e.onPointerMove(2, 1300f, 400f, 34L)
        assertEquals(driven, e.state.rightX)
    }

    @Test
    fun `touches outside the zone are not consumed`() {
        val e = engine()
        assertFalse(e.onPointerDown(1, 700f, 100f, 0L))
    }

    @Test
    fun `swipe on a non right stick behaves like fixed`() {
        val layout = PadLayout(
            id = "left-swipe",
            name = "x",
            orientation = PadOrientation.LANDSCAPE,
            controls = listOf(
                PadControlSpec(
                    PadControlKind.STICK_LEFT,
                    0.15f,
                    0.6f,
                    0.3f,
                    params = PadControlParams(stickMode = StickMode.SWIPE, deadZone = 0f),
                ),
            ),
        )
        val e = engine(layout)
        // Titik 100 px di kanan pusat (300, 600): FIXED langsung memberi nilai, tanpa menjadi area swipe.
        assertTrue(e.onPointerDown(1, 400f, 600f, 0L))
        assertTrue(e.state.leftX > 0)
    }
}
