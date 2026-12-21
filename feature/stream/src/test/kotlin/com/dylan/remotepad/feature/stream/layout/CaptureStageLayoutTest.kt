package com.dylan.remotepad.feature.stream.layout

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class CaptureStageLayoutTest {

    private val landscapeCanvas = 16f / 9f
    private val portraitCanvas = 9f / 16f

    @Test
    fun `portrait screen puts a canvas-ratio preview on top and the console below`() {
        val plan = CaptureStageLayout.plan(1080f, 2400f, 0f, 100f, 0f, 60f, landscapeCanvas, gap = 16f)
        // 寬度先撞到：1080 寬的 16:9 是 607.5 高，沒超過安全區高度的一半
        assertEquals(LayoutRect(0f, 100f, 1080f, 100f + 607.5f), plan.preview)
        assertEquals(LayoutRect(0f, 100f + 607.5f + 16f, 1080f, 2340f), plan.console)
    }

    @Test
    fun `portrait canvas on a portrait screen is capped at half the safe height and centered`() {
        val plan = CaptureStageLayout.plan(1080f, 2400f, 0f, 0f, 0f, 0f, portraitCanvas, gap = 0f)
        assertEquals(1200f, plan.preview.height, 0.01f)
        assertEquals(1200f * portraitCanvas, plan.preview.width, 0.01f)
        assertEquals(540f, plan.preview.centerX, 0.01f)
        assertEquals(plan.preview.bottom, plan.console.top)
    }

    @Test
    fun `landscape screen puts the preview on the left and the console on the right`() {
        val plan = CaptureStageLayout.plan(2400f, 1080f, 80f, 0f, 0f, 0f, landscapeCanvas, gap = 16f)
        val safeWidth = 2400f - 80f
        val previewWidth = minOf(safeWidth * CaptureStageLayout.LANDSCAPE_PREVIEW_MAX, 1080f * landscapeCanvas)
        assertEquals(80f, plan.preview.left)
        assertEquals(previewWidth, plan.preview.width, 0.01f)
        assertEquals(previewWidth / landscapeCanvas, plan.preview.height, 0.01f)
        assertEquals(540f, plan.preview.centerY, 0.01f)
        assertEquals(plan.preview.right + 16f, plan.console.left, 0.01f)
        assertEquals(LayoutRect(plan.console.left, 0f, 2400f, 1080f), plan.console)
    }

    @Test
    fun `both areas stay inside the safe area`() {
        val plan = CaptureStageLayout.plan(1600f, 2560f, 24f, 90f, 24f, 48f, landscapeCanvas, gap = 12f)
        val safe = LayoutRect(24f, 90f, 1600f - 24f, 2560f - 48f)
        listOf(plan.preview, plan.console).forEach { rect ->
            assertTrue(rect.left >= safe.left && rect.top >= safe.top, "$rect")
            assertTrue(rect.right <= safe.right && rect.bottom <= safe.bottom, "$rect")
        }
        assertTrue(!plan.preview.intersects(plan.console))
    }

    @Test
    fun `bad aspect falls back to 16 by 9 and empty windows give empty rects`() {
        val plan = CaptureStageLayout.plan(1080f, 2400f, 0f, 0f, 0f, 0f, 0f, gap = 0f)
        assertEquals(1080f / (16f / 9f), plan.preview.height, 0.01f)
        val empty = CaptureStageLayout.plan(0f, 0f, 0f, 0f, 0f, 0f, landscapeCanvas, gap = 0f)
        assertTrue(empty.preview.isEmpty && empty.console.isEmpty)
    }
}
