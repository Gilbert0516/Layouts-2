package com.dylan.remotepad.feature.stream.layout

import com.dylan.remotepad.core.data.prefs.StreamLayoutMode
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamLayoutPlannerTest {

    private val landscape = BuiltInLayouts.standardLandscape()
    private val portrait = BuiltInLayouts.standardPortrait()

    private fun input(
        window: StreamWindow,
        mode: StreamLayoutMode = StreamLayoutMode.AUTO,
        padShown: Boolean = true,
        aspect: Float = 16f / 9f,
        externalActive: Boolean = false,
    ) = StreamLayoutInput(
        window = window,
        mode = mode,
        padShown = padShown,
        videoAspect = aspect,
        landscape = landscape,
        portrait = portrait,
        externalActive = externalActive,
    )

    private val phoneLandscape = StreamWindow(width = 2400f, height = 1080f, largeScreen = false, gap = 24f)
    private val tabletLandscape = StreamWindow(width = 2560f, height = 1600f, largeScreen = true, gap = 24f)
    private val tabletPortrait = StreamWindow(width = 1600f, height = 2560f, largeScreen = true, gap = 24f)

    /** 主張：分割版面下畫面不碰任何看得見的控件，且整塊在安全區內。 */
    private fun assertSeparated(plan: StreamLayoutPlan, window: StreamWindow) {
        val video = assertNotNull(plan.video)
        val boxes = StreamLayoutPlanner.controlBoxes(plan.pad, window.width, window.height)
        assertTrue(boxes.isNotEmpty())
        for (box in boxes) {
            assertFalse(video.intersects(box), "video $video overlaps control $box")
        }
        assertTrue(video.left >= window.safeLeft - EPS && video.top >= window.safeTop - EPS)
        assertTrue(video.right <= window.width - window.safeRight + EPS)
        assertTrue(video.bottom <= window.height - window.safeBottom + EPS)
    }

    @Test
    fun `phones always overlay whatever the user picked`() {
        for (mode in StreamLayoutMode.entries) {
            val plan = StreamLayoutPlanner.plan(input(phoneLandscape, mode))
            assertEquals(StreamLayoutKind.OVERLAY, plan.kind)
            assertNull(plan.video)
            // 手機的手柄佈局要與以往一模一樣（同一個物件內容）
            assertEquals(landscape, plan.pad)
        }
        val phonePortrait = phoneLandscape.copy(width = 1080f, height = 2400f)
        assertEquals(StreamLayoutKind.OVERLAY, StreamLayoutPlanner.resolveKind(input(phonePortrait)))
    }

    @Test
    fun `tablet landscape stays overlay on auto and splits on request`() {
        assertEquals(StreamLayoutKind.OVERLAY, StreamLayoutPlanner.plan(input(tabletLandscape)).kind)

        val plan = StreamLayoutPlanner.plan(input(tabletLandscape, StreamLayoutMode.SPLIT))
        assertEquals(StreamLayoutKind.SIDE, plan.kind)
        assertSeparated(plan, tabletLandscape)
        val video = assertNotNull(plan.video)
        assertEquals(16f / 9f, video.width / video.height, 0.01f)
        assertTrue(video.width >= tabletLandscape.width * 0.5f - EPS, "video too small: $video")
    }

    @Test
    fun `tablet portrait stacks video above the pad`() {
        for (mode in listOf(StreamLayoutMode.AUTO, StreamLayoutMode.SPLIT)) {
            val plan = StreamLayoutPlanner.plan(input(tabletPortrait, mode))
            assertEquals(StreamLayoutKind.STACKED, plan.kind)
            assertSeparated(plan, tabletPortrait)
            val video = assertNotNull(plan.video)
            val boxes = StreamLayoutPlanner.controlBoxes(plan.pad, tabletPortrait.width, tabletPortrait.height)
            assertTrue(boxes.all { it.top >= video.bottom }, "every control should sit below the video")
        }
    }

    @Test
    fun `overlay choice and hidden pad keep the full screen picture`() {
        val hinge = Hinge(LayoutRect(0f, 900f, 2176f, 912f), vertical = false)
        val folded = StreamWindow(width = 2176f, height = 1812f, largeScreen = true, hinge = hinge, gap = 24f)
        assertEquals(StreamLayoutKind.OVERLAY, StreamLayoutPlanner.plan(input(folded, StreamLayoutMode.OVERLAY)).kind)
        assertEquals(StreamLayoutKind.OVERLAY, StreamLayoutPlanner.plan(input(tabletPortrait, padShown = false)).kind)
        assertNull(StreamLayoutPlanner.plan(input(folded, padShown = false)).video)
    }

    @Test
    fun `tabletop posture keeps the hinge empty`() {
        val hinge = Hinge(LayoutRect(0f, 900f, 2176f, 912f), vertical = false)
        val window = StreamWindow(width = 2176f, height = 1812f, largeScreen = true, hinge = hinge, gap = 24f)
        val plan = StreamLayoutPlanner.plan(input(window))
        assertEquals(StreamLayoutKind.STACKED, plan.kind)
        assertSeparated(plan, window)
        val video = assertNotNull(plan.video)
        assertTrue(video.bottom <= hinge.bounds.top + EPS)
        val boxes = StreamLayoutPlanner.controlBoxes(plan.pad, window.width, window.height)
        assertTrue(boxes.all { it.top >= hinge.bounds.bottom - EPS }, "controls must stay below the hinge")
    }

    @Test
    fun `book posture puts video and pad on either side of the hinge`() {
        val hinge = Hinge(LayoutRect(1082f, 0f, 1094f, 1812f), vertical = true)
        val window = StreamWindow(width = 2176f, height = 1812f, largeScreen = true, hinge = hinge, gap = 24f)
        val plan = StreamLayoutPlanner.plan(input(window))
        assertEquals(StreamLayoutKind.SIDE, plan.kind)
        assertSeparated(plan, window)
        val video = assertNotNull(plan.video)
        assertTrue(video.right <= hinge.bounds.left + EPS)
        val boxes = StreamLayoutPlanner.controlBoxes(plan.pad, window.width, window.height)
        assertTrue(boxes.all { it.left >= hinge.bounds.right - EPS }, "controls must stay right of the hinge")
    }

    @Test
    fun `split layouts respect cutout and gesture insets`() {
        val window = tabletPortrait.copy(safeLeft = 60f, safeTop = 80f, safeRight = 60f, safeBottom = 64f)
        val plan = StreamLayoutPlanner.plan(input(window))
        assertEquals(StreamLayoutKind.STACKED, plan.kind)
        assertSeparated(plan, window)
        val boxes = StreamLayoutPlanner.controlBoxes(plan.pad, window.width, window.height)
        for (box in boxes) {
            assertTrue(box.left >= window.safeLeft - EPS && box.right <= window.width - window.safeRight + EPS)
            assertTrue(box.bottom <= window.height - window.safeBottom + EPS)
        }
    }

    @Test
    fun `a window too small to split falls back to overlay`() {
        val tiny = StreamWindow(width = 300f, height = 500f, largeScreen = true, gap = 24f, safeTop = 260f, safeBottom = 230f)
        val plan = StreamLayoutPlanner.plan(input(tiny))
        assertEquals(StreamLayoutKind.OVERLAY, plan.kind)
        assertNull(plan.video)
    }

    @Test
    fun `largest free rect avoids obstacles and prefers the centre`() {
        val bounds = LayoutRect(0f, 0f, 1600f, 900f)
        // 中間一根柱子：左右兩塊一樣大，取離中心近的（兩邊等距時取先找到的左邊），而且都不碰柱子
        val pillar = LayoutRect(700f, 0f, 900f, 900f)
        val rect = assertNotNull(StreamLayoutPlanner.largestFreeRect(bounds, listOf(pillar), 16f / 9f))
        assertFalse(rect.intersects(pillar))
        assertEquals(700f, rect.width, 0.5f)

        // 底部一條橫帶：畫面放到上方並水平置中
        val band = LayoutRect(0f, 450f, 1600f, 900f)
        val top = assertNotNull(StreamLayoutPlanner.largestFreeRect(bounds, listOf(band), 16f / 9f))
        assertEquals(450f, top.height, 0.5f)
        assertEquals(800f, top.centerX, 0.5f)
    }

    private companion object {
        const val EPS = 0.5f
    }

    // ---- 外接顯示（13 §6 批次 2）----

    /** 外接接管時手機這一面沒有畫面要避讓：手柄拿整面，videoRect 為 null。 */
    @Test
    fun `external display takes the pad only layout`() {
        val plan = StreamLayoutPlanner.plan(input(phoneLandscape, externalActive = true))
        assertEquals(StreamLayoutKind.PAD_ONLY, plan.kind)
        assertNull(plan.video)
        assertEquals(landscape, plan.pad)
    }

    /** 外接優先於分割：平板選了分割，畫面也不在這個視窗裡，沒有東西可以分。 */
    @Test
    fun `external display wins over split on a tablet`() {
        val plan = StreamLayoutPlanner.plan(
            input(tabletLandscape, mode = StreamLayoutMode.SPLIT, externalActive = true),
        )
        assertEquals(StreamLayoutKind.PAD_ONLY, plan.kind)
        assertNull(plan.video)
    }

    /** 沒接外接螢幕時行為完全不變：這一批之前的所有版面判斷照舊。 */
    @Test
    fun `no external display keeps the previous behaviour`() {
        assertEquals(
            StreamLayoutKind.OVERLAY,
            StreamLayoutPlanner.plan(input(phoneLandscape)).kind,
        )
        assertEquals(
            StreamLayoutKind.SIDE,
            StreamLayoutPlanner.plan(input(tabletLandscape, mode = StreamLayoutMode.SPLIT)).kind,
        )
    }
}
