package com.dylan.remotepad.feature.stream.layout

import com.dylan.remotepad.core.data.prefs.StreamPadPreset
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamPadLayoutResolverTest {

    private val mine = "user.my-layout"
    private val other = "user.other"

    @Test
    fun neverChosen_usesCompact() {
        val result = StreamPadLayoutResolver.resolve(null, null, emptyList(), compactTooSmall = false)
        assertEquals(StreamPadPreset.COMPACT, result.preset)
        assertEquals(BuiltInLayouts.STREAM_COMPACT_LANDSCAPE, result.landscapeId)
        assertEquals(BuiltInLayouts.STREAM_COMPACT_PORTRAIT, result.portraitId)
        assertNull(result.customLayoutId)
    }

    @Test
    fun standard_usesStandardBothOrientations() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.STANDARD, mine, listOf(mine), false)
        assertEquals(StreamPadPreset.STANDARD, result.preset)
        assertEquals(BuiltInLayouts.STANDARD_LANDSCAPE, result.landscapeId)
        assertEquals(BuiltInLayouts.STANDARD_PORTRAIT, result.portraitId)
        assertNull(result.customLayoutId)
    }

    @Test
    fun compactOnSmallScreen_fallsBackToStandard() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.COMPACT, null, emptyList(), compactTooSmall = true)
        assertEquals(StreamPadPreset.STANDARD, result.preset)
        assertEquals(BuiltInLayouts.STANDARD_LANDSCAPE, result.landscapeId)
    }

    @Test
    fun customFound_usesUserLayout_portraitStaysBuiltIn() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.CUSTOM, mine, listOf(other, mine), false)
        assertEquals(StreamPadPreset.CUSTOM, result.preset)
        assertEquals(mine, result.landscapeId)
        assertEquals(mine, result.customLayoutId)
        assertEquals(BuiltInLayouts.STREAM_COMPACT_PORTRAIT, result.portraitId)
    }

    @Test
    fun customFound_respectedOnSmallScreen() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.CUSTOM, mine, listOf(mine), compactTooSmall = true)
        assertEquals(StreamPadPreset.CUSTOM, result.preset)
        assertEquals(mine, result.landscapeId)
        // 直向仍照內建規則：小螢幕用標準
        assertEquals(BuiltInLayouts.STANDARD_PORTRAIT, result.portraitId)
    }

    @Test
    fun customDeleted_fallsBackToCompact() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.CUSTOM, mine, listOf(other), false)
        assertEquals(StreamPadPreset.COMPACT, result.preset)
        assertEquals(BuiltInLayouts.STREAM_COMPACT_LANDSCAPE, result.landscapeId)
        assertNull(result.customLayoutId)
    }

    @Test
    fun customWithoutId_fallsBackToCompact() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.CUSTOM, null, listOf(mine), false)
        assertEquals(StreamPadPreset.COMPACT, result.preset)
        assertEquals(BuiltInLayouts.STREAM_COMPACT_LANDSCAPE, result.landscapeId)
    }

    @Test
    fun customDeletedOnSmallScreen_followsBuiltInRule() {
        val result = StreamPadLayoutResolver.resolve(StreamPadPreset.CUSTOM, mine, emptyList(), compactTooSmall = true)
        assertEquals(StreamPadPreset.STANDARD, result.preset)
        assertEquals(BuiltInLayouts.STANDARD_LANDSCAPE, result.landscapeId)
    }

    @Test
    fun builtInIdStoredAsCustom_notInUserList_fallsBack() {
        // 自訂清單只收使用者佈局：存到內建 id 時（不該發生）不當自訂用
        val result = StreamPadLayoutResolver.resolve(
            StreamPadPreset.CUSTOM,
            BuiltInLayouts.FIGHTING_LANDSCAPE,
            listOf(mine),
            false,
        )
        assertEquals(StreamPadPreset.COMPACT, result.preset)
    }
}
