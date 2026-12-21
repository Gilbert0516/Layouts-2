package com.dylan.remotepad.feature.controller

import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.repo.PadLayout as StoredPadLayout
import com.dylan.remotepad.core.input.layout.BuiltInLayouts
import com.dylan.remotepad.core.input.layout.PadLayoutJson
import com.dylan.remotepad.core.input.layout.toStored
import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.session.QuitReason
import com.dylan.remotepad.feature.controller.editor.EditorLogic
import com.dylan.remotepad.feature.controller.editor.SafeArea
import com.dylan.remotepad.feature.controller.layouts.PadLayoutsLogic
import com.dylan.remotepad.core.session.WakeRetryPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakeRetryPolicyTest {
    private val policy = WakeRetryPolicy(retryIntervalMs = 3_000L, maxTotalMs = 30_000L)

    @Test
    fun `first failure wakes then retries, later failures just retry`() {
        assertEquals(WakeRetryPolicy.Decision.WakeAndRetry(3_000L), policy.decide(QuitReason.CTRL_CONNECT_FAILED, 0, 0L))
        assertEquals(WakeRetryPolicy.Decision.Retry(3_000L), policy.decide(QuitReason.CTRL_CONNECT_FAILED, 1, 3_000L))
    }

    @Test
    fun `gives up after the budget or on non wakeable reasons`() {
        assertEquals(WakeRetryPolicy.Decision.GiveUp, policy.decide(QuitReason.CTRL_CONNECT_FAILED, 9, 28_000L))
        assertEquals(WakeRetryPolicy.Decision.GiveUp, policy.decide(QuitReason.SESSION_REQUEST_RP_IN_USE, 0, 0L))
        assertEquals(WakeRetryPolicy.Decision.GiveUp, policy.decide(QuitReason.SESSION_REQUEST_RP_VERSION_MISMATCH, 0, 0L))
        assertEquals(WakeRetryPolicy.Decision.GiveUp, policy.decide(QuitReason.STOPPED, 0, 0L))
    }
}

class EditorLogicTest {
    private val w = 2000f
    private val h = 1000f

    @Test
    fun `hit test returns topmost control`() {
        val a = PadControlSpec(PadControlKind.FACE_CROSS, 0.5f, 0.5f, 0.3f)
        val b = PadControlSpec(PadControlKind.FACE_MOON, 0.5f, 0.5f, 0.3f)
        val layout = PadLayout("t", "t", PadOrientation.LANDSCAPE, listOf(a, b))
        assertEquals(1, EditorLogic.hitTest(layout, w / 2f, h / 2f, w, h))
        assertNull(EditorLogic.hitTest(layout, 10f, 10f, w, h))
    }

    @Test
    fun `move clamps into the safe area`() {
        val spec = PadControlSpec(PadControlKind.FACE_CROSS, 0.5f, 0.5f, 0.2f)
        val safe = SafeArea(0.1f, 0.1f, 0.9f, 0.9f)
        val moved = EditorLogic.move(spec, -5_000f, -5_000f, safe, w, h)
        val box = moved.boxIn(w, h)
        assertTrue(box.left >= safe.left * w - 0.5f)
        assertTrue(box.top >= safe.top * h - 0.5f)
        val movedBack = EditorLogic.move(moved, 9_000f, 9_000f, safe, w, h)
        val box2 = movedBack.boxIn(w, h)
        assertTrue(box2.right <= safe.right * w + 0.5f)
        assertTrue(box2.bottom <= safe.bottom * h + 0.5f)
    }

    @Test
    fun `resize is clamped and keeps the control inside`() {
        val spec = PadControlSpec(PadControlKind.STICK_LEFT, 0.05f, 0.5f, 0.2f)
        val resized = EditorLogic.resize(spec, 5f, SafeArea.Full, w, h)
        assertEquals(EditorLogic.MAX_EDIT_SIZE, resized.size)
        assertTrue(resized.boxIn(w, h).left >= -0.5f)
        assertEquals(PadControlSpec.MIN_SIZE, EditorLogic.resize(spec, 0f, SafeArea.Full, w, h).size)
    }

    @Test
    fun `opacity clamp and built in fork`() {
        val spec = PadControlSpec(PadControlKind.PS, 0.5f, 0.5f, 0.1f)
        assertEquals(PadControlSpec.MIN_OPACITY, EditorLogic.setOpacity(spec, -1f).opacity)
        assertEquals(1f, EditorLogic.setOpacity(spec, 4f).opacity)
        val layout = PadLayout("builtin.x", "Standard", PadOrientation.LANDSCAPE, listOf(spec))
        val forked = EditorLogic.forkIfBuiltIn(layout, builtIn = true, newId = "user.1", copySuffix = "•")
        assertEquals("user.1", forked.id)
        assertEquals("Standard •", forked.name)
        assertEquals(layout, EditorLogic.forkIfBuiltIn(layout, builtIn = false, newId = "user.2", copySuffix = "•"))
    }

    /** 19 B2b：存檔時方向一律跟編輯方向，另存副本也一樣。 */
    @Test
    fun `save aligns orientation with the editing orientation`() {
        val spec = PadControlSpec(PadControlKind.PS, 0.5f, 0.5f, 0.1f)
        val landscape = PadLayout("user.a", "Mine", PadOrientation.LANDSCAPE, listOf(spec))
        assertEquals(PadOrientation.PORTRAIT, EditorLogic.forSave(landscape, PadOrientation.PORTRAIT).orientation)
        // 方向本來就一致時原物件回傳，id、名稱、控件都不動
        assertTrue(EditorLogic.forSave(landscape, PadOrientation.LANDSCAPE) === landscape)

        val builtInPortrait = BuiltInLayouts.standardPortrait()
        val fork = EditorLogic.forkIfBuiltIn(builtInPortrait, builtIn = true, newId = "user.p", copySuffix = "•")
        val saved = EditorLogic.forSave(fork, PadOrientation.PORTRAIT)
        assertEquals("user.p", saved.id)
        assertEquals(PadOrientation.PORTRAIT, saved.orientation)
        assertEquals(PadOrientation.PORTRAIT, saved.toStoredOrientation())
    }

    /**
     * Compact 也是內建佈局，走同一條 fork 規則（15 §2.5 第 5 點）。
     *
     * 這條測的是「編輯器認得它是內建」：`isBuiltIn` 在 ViewModel 裡是用
     * `BuiltInLayouts.byId(id) != null` 判的，Compact 只要沒進 `all` 就會被當成使用者佈局，
     * 使用者一改就直接蓋掉內建那一列，下次種子改版還會被覆寫回去。
     */
    @Test
    fun `compact is a built in layout and forks like the rest`() {
        val compact = assertNotNull(BuiltInLayouts.byId(BuiltInLayouts.STREAM_COMPACT_LANDSCAPE))
        val forked = EditorLogic.forkIfBuiltIn(compact, builtIn = true, newId = "user.3", copySuffix = "•")
        assertEquals("user.3", forked.id)
        assertEquals("Compact •", forked.name)
        assertEquals(compact.controls, forked.controls)
    }

    /** 合體控件在編輯器裡與其他控件沒有差別：選得到、拖得動、縮得了、調得了透明度。 */
    @Test
    fun `stick dpad toggle is editable like any other control`() {
        val compact = BuiltInLayouts.streamCompactLandscape()
        val index = compact.controls.indexOfFirst { it.kind == PadControlKind.STICK_DPAD_TOGGLE }
        val spec = compact.controls[index]
        val box = spec.boxIn(w, h)
        assertEquals(index, EditorLogic.hitTest(compact, box.centerX, box.centerY, w, h))

        val moved = EditorLogic.move(spec, 50f, -30f, SafeArea.Full, w, h)
        assertTrue(moved.centerX > spec.centerX && moved.centerY < spec.centerY)
        assertEquals(0.3f, EditorLogic.resize(spec, 0.3f, SafeArea.Full, w, h).size)
        assertEquals(0.5f, EditorLogic.setOpacity(spec, 0.5f).opacity)
        // 模式不該被編輯動作改掉
        assertEquals(spec.params.toggleMode, moved.params.toggleMode)
        assertEquals(spec.params.toggleSide, moved.params.toggleSide)
    }
}

class MappingEditLogicTest {
    private val k = com.dylan.remotepad.core.input.gamepad.AndroidInput

    @Test
    fun `bind replaces both the action's old key and the key's old action`() {
        val base = com.dylan.remotepad.core.input.gamepad.DefaultMappings.standard
        val edited = com.dylan.remotepad.feature.controller.mapping.MappingEditLogic.bind(
            base, com.dylan.remotepad.core.input.gamepad.PadAction.CROSS, k.KEYCODE_BUTTON_B,
        )
        assertEquals(listOf(k.KEYCODE_BUTTON_B), com.dylan.remotepad.feature.controller.mapping.MappingEditLogic.keysFor(edited, com.dylan.remotepad.core.input.gamepad.PadAction.CROSS))
        assertTrue(com.dylan.remotepad.feature.controller.mapping.MappingEditLogic.keysFor(edited, com.dylan.remotepad.core.input.gamepad.PadAction.MOON).isEmpty())
        assertNull(edited.keys[k.KEYCODE_BUTTON_A])
    }

    @Test
    fun `unbind and invert toggle`() {
        val logic = com.dylan.remotepad.feature.controller.mapping.MappingEditLogic
        val base = com.dylan.remotepad.core.input.gamepad.DefaultMappings.standard
        val cleared = logic.unbind(base, com.dylan.remotepad.core.input.gamepad.PadAction.PS)
        assertTrue(logic.keysFor(cleared, com.dylan.remotepad.core.input.gamepad.PadAction.PS).isEmpty())
        val inverted = logic.toggleInvert(base, com.dylan.remotepad.core.input.gamepad.AxisTarget.LEFT_Y)
        assertTrue(logic.isInverted(inverted, com.dylan.remotepad.core.input.gamepad.AxisTarget.LEFT_Y))
        assertTrue(!logic.isInverted(logic.toggleInvert(inverted, com.dylan.remotepad.core.input.gamepad.AxisTarget.LEFT_Y), com.dylan.remotepad.core.input.gamepad.AxisTarget.LEFT_Y))
        assertEquals("L3", logic.keyName(k.KEYCODE_BUTTON_THUMBL))
        assertEquals("KEY 4242", logic.keyName(4242))
    }
}

private fun PadLayout.toStoredOrientation(): PadOrientation =
    if (toStored(sortOrder = 0, updatedAt = 0L, builtIn = false).orientation == LayoutOrientation.PORTRAIT) {
        PadOrientation.PORTRAIT
    } else {
        PadOrientation.LANDSCAPE
    }

class PadLayoutsLogicTest {
    private fun stored(
        id: String,
        orientation: LayoutOrientation,
        builtIn: Boolean,
        layout: PadLayout? = null,
    ) = StoredPadLayout(
        layoutId = id,
        name = layout?.name ?: id,
        orientation = orientation,
        isBuiltIn = builtIn,
        layoutJson = layout?.let(PadLayoutJson::encode) ?: "{}",
        sortOrder = 0,
        updatedAt = 1L,
    )

    @Test
    fun `portrait tab only on large screens`() {
        assertFalse(PadLayoutsLogic.showPortraitTab(411))
        assertFalse(PadLayoutsLogic.showPortraitTab(599))
        assertTrue(PadLayoutsLogic.showPortraitTab(600))
        assertTrue(PadLayoutsLogic.showPortraitTab(800))
    }

    @Test
    fun `items are split by orientation and keep order`() {
        val list = listOf(
            stored("builtin.a", LayoutOrientation.LANDSCAPE, builtIn = true),
            stored("builtin.b", LayoutOrientation.PORTRAIT, builtIn = true),
            stored("user.c", LayoutOrientation.LANDSCAPE, builtIn = false),
        )
        val landscape = PadLayoutsLogic.itemsFor(list, LayoutOrientation.LANDSCAPE)
        assertEquals(listOf("builtin.a", "user.c"), landscape.map { it.id })
        assertFalse(landscape[0].editable)
        assertTrue(landscape[1].editable)
        assertEquals(listOf("builtin.b"), PadLayoutsLogic.itemsFor(list, LayoutOrientation.PORTRAIT).map { it.id })
    }

    @Test
    fun `name is trimmed, capped and must not be blank`() {
        assertNull(PadLayoutsLogic.normalizeName("   "))
        assertEquals("Racing", PadLayoutsLogic.normalizeName("  Racing "))
        assertEquals(PadLayoutsLogic.MAX_NAME_LENGTH, PadLayoutsLogic.normalizeName("x".repeat(100))?.length)
    }

    @Test
    fun `rename rewrites both the column and the json name`() {
        val layout = PadLayout("user.1", "Old", PadOrientation.LANDSCAPE, BuiltInLayouts.standardLandscape().controls)
        val row = stored("user.1", LayoutOrientation.LANDSCAPE, builtIn = false, layout = layout)
        val renamed = assertNotNull(PadLayoutsLogic.renamed(row, " New name ", now = 42L))
        assertEquals("New name", renamed.name)
        assertEquals(42L, renamed.updatedAt)
        assertEquals("New name", PadLayoutJson.decode(renamed.layoutJson).getOrThrow().name)
        assertEquals(layout.controls.size, PadLayoutJson.decode(renamed.layoutJson).getOrThrow().controls.size)
    }

    @Test
    fun `rename refuses built in, blank and unchanged names`() {
        val builtIn = stored("builtin.x", LayoutOrientation.LANDSCAPE, builtIn = true, layout = BuiltInLayouts.standardLandscape())
        assertNull(PadLayoutsLogic.renamed(builtIn, "Mine", now = 1L))
        val user = stored("user.2", LayoutOrientation.LANDSCAPE, builtIn = false)
        assertNull(PadLayoutsLogic.renamed(user, "  ", now = 1L))
        assertNull(PadLayoutsLogic.renamed(user, "user.2", now = 1L))
        // JSON 壞掉時只改欄位，不丟例外
        val broken = assertNotNull(PadLayoutsLogic.renamed(user, "Fixed", now = 1L))
        assertEquals("Fixed", broken.name)
        assertEquals("{}", broken.layoutJson)
    }
}
