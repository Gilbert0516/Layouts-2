package com.dylan.remotepad.feature.tv.stream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TvSurfaceBufferTest {

    @Test
    fun `4k view is capped to 1080p`() {
        assertEquals(1920 to 1080, tvSurfaceBufferSize(3840, 2160))
    }

    @Test
    fun `1080p and smaller views are left to the layout`() {
        assertNull(tvSurfaceBufferSize(1920, 1080))
        assertNull(tvSurfaceBufferSize(1280, 720))
    }

    /** 比例不是 16:9 時（例如裁切模式下的 21:9 片源框）以較緊的一邊為準，比例不變。 */
    @Test
    fun `non 16 by 9 views keep their aspect`() {
        val (width, height) = tvSurfaceBufferSize(3840, 1646)!!
        assertEquals(1920, width)
        assertEquals(822, height)
    }

    @Test
    fun `sizes are even`() {
        val (width, height) = tvSurfaceBufferSize(2881, 2161)!!
        assertEquals(0, width % 2)
        assertEquals(0, height % 2)
    }

    @Test
    fun `unmeasured views are ignored`() {
        assertNull(tvSurfaceBufferSize(0, 2160))
        assertNull(tvSurfaceBufferSize(3840, 0))
    }
}
