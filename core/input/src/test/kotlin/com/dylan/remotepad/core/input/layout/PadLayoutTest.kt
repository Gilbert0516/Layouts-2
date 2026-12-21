package com.dylan.remotepad.core.input.layout

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PadLayoutTest {

    @Test
    fun `json round trip keeps every control`() {
        for (layout in BuiltInLayouts.all) {
            val text = PadLayoutJson.encode(layout)
            val back = PadLayoutJson.decode(text).getOrThrow()
            assertEquals(layout.sanitized(), back, layout.id)
        }
    }

    @Test
    fun `unknown fields are ignored and missing params get defaults`() {
        val text = """
            {"id":"x","name":"X","orientation":"LANDSCAPE","version":1,"extra":true,
             "controls":[{"kind":"FACE_CROSS","centerX":0.5,"centerY":0.5,"size":0.1,"future":1}]}
        """.trimIndent()
        val layout = PadLayoutJson.decode(text).getOrThrow()
        assertEquals(1, layout.controls.size)
        assertEquals(PadControlParams(), layout.controls[0].params)
        assertEquals(1f, layout.controls[0].opacity)
    }

    @Test
    fun `wrong version, empty controls and garbage fail`() {
        assertTrue(PadLayoutJson.decode("""{"id":"x","name":"X","orientation":"LANDSCAPE","version":2,"controls":[{"kind":"PS","centerX":0.5,"centerY":0.5,"size":0.1}]}""").isFailure)
        assertTrue(PadLayoutJson.decode("""{"id":"x","name":"X","orientation":"LANDSCAPE","controls":[]}""").isFailure)
        assertTrue(PadLayoutJson.decode("not json").isFailure)
        assertTrue(PadLayoutJson.decode("").isFailure)
    }

    /**
     * 未知的 kind 只丟掉那一個控件（15 §2.5）。
     *
     * 以前是整份失敗，等於「新版存的檔在舊版一定打不開」；`STICK_DPAD_TOGGLE` 上線之後
     * 這會變成常態，使用者拿到的是一句「匯入失敗」而不是八成可用的佈局。
     */
    @Test
    fun `unknown control kinds are dropped, not the whole layout`() {
        val text = """
            {"id":"x","name":"X","orientation":"LANDSCAPE","version":1,"controls":[
             {"kind":"NOPE","centerX":0.2,"centerY":0.2,"size":0.1},
             {"kind":"PS","centerX":0.5,"centerY":0.5,"size":0.1}]}
        """.trimIndent()
        val layout = PadLayoutJson.decode(text).getOrThrow()
        assertEquals(listOf(PadControlKind.PS), layout.controls.map { it.kind })
    }

    /** 整份都是不認得的 kind 時，丟完就沒有控件了，那才算失敗。 */
    @Test
    fun `a layout made only of unknown kinds still fails`() {
        val text = """{"id":"x","name":"X","orientation":"LANDSCAPE","controls":[{"kind":"NOPE","centerX":0.5,"centerY":0.5,"size":0.1}]}"""
        assertTrue(PadLayoutJson.decode(text).isFailure)
    }

    /** 合體控件的模式與左右腳位要能往返，舊檔沒有這兩個欄位時補預設（15 §2.5）。 */
    @Test
    fun `stick dpad toggle survives a json round trip`() {
        val layout = PadLayout(
            id = "x",
            name = "X",
            orientation = PadOrientation.LANDSCAPE,
            controls = listOf(
                PadControlSpec(
                    kind = PadControlKind.STICK_DPAD_TOGGLE,
                    centerX = 0.2f,
                    centerY = 0.7f,
                    size = 0.24f,
                    params = PadControlParams(toggleMode = StickDpadMode.DPAD, toggleSide = PadStickSide.RIGHT),
                ),
            ),
        )
        val back = PadLayoutJson.decode(PadLayoutJson.encode(layout)).getOrThrow()
        assertEquals(StickDpadMode.DPAD, back.controls[0].params.toggleMode)
        assertEquals(PadStickSide.RIGHT, back.controls[0].params.toggleSide)

        val legacy = """{"id":"x","name":"X","orientation":"LANDSCAPE","version":1,
            "controls":[{"kind":"STICK_DPAD_TOGGLE","centerX":0.2,"centerY":0.7,"size":0.24}]}"""
        val defaults = PadLayoutJson.decode(legacy).getOrThrow().controls[0].params
        assertEquals(StickDpadMode.STICK, defaults.toggleMode)
        assertEquals(PadStickSide.LEFT, defaults.toggleSide)
    }

    /** 切換膠囊落在控件盒子內側的下緣，不會把命中框撐大（15 §2.5）。 */
    @Test
    fun `toggle pill sits inside the control box`() {
        val spec = PadControlSpec(PadControlKind.STICK_DPAD_TOGGLE, 0.5f, 0.5f, 0.3f)
        val box = spec.boxIn(1000f, 1000f)
        val pill = assertNotNull(spec.togglePillIn(1000f, 1000f))
        assertTrue(pill.left >= box.left && pill.right <= box.right)
        assertTrue(pill.top >= box.top && pill.bottom <= box.bottom)
        assertTrue(spec.togglePillContains(box.centerX, pill.centerY, 1000f, 1000f))
        // 控件正中央是搖桿／十字鍵本體，不該被判成膠囊
        assertTrue(!spec.togglePillContains(box.centerX, box.centerY, 1000f, 1000f))
        // 其他 kind 沒有膠囊
        assertNull(PadControlSpec(PadControlKind.STICK_LEFT, 0.5f, 0.5f, 0.3f).togglePillIn(1000f, 1000f))
    }

    /** 串流精簡佈局的硬性條件（15 §2.5）：0.35 透明度、兩個合體控件、面鍵仍然獨立存在。 */
    @Test
    fun `stream compact layouts follow the 15 spec`() {
        for (layout in listOf(BuiltInLayouts.streamCompactLandscape(), BuiltInLayouts.streamCompactPortrait())) {
            assertTrue(layout.controls.all { it.opacity == 0.35f }, layout.id)
            val toggles = layout.controls.filter { it.kind == PadControlKind.STICK_DPAD_TOGGLE }
            assertEquals(2, toggles.size, layout.id)
            // 左右各一根，兩邊都預設搖桿模式（右邊只有使用者自己切過去才當第二組方向鍵）
            assertEquals(
                listOf(PadStickSide.LEFT, PadStickSide.RIGHT),
                toggles.map { it.params.toggleSide }.sortedBy { it.ordinal },
                layout.id,
            )
            assertTrue(toggles.all { it.params.toggleMode == StickDpadMode.STICK }, layout.id)
            // 合體控件取代的是 D-pad 與搖桿，不是面鍵
            assertTrue(layout.controls.none { it.kind == PadControlKind.DPAD }, layout.id)
            assertTrue(layout.controls.none { it.kind.isStick }, layout.id)
            assertEquals(
                4,
                layout.controls.count { it.kind.name.startsWith("FACE_") },
                layout.id,
            )
            assertEquals(0.18f, layout.controls.first { it.kind == PadControlKind.TOUCHPAD }.size, layout.id)
        }
    }

    /** 所有控件都是標準佈局對應控件的 0.7 倍（觸控板除外，15 §2.5 直接定 0.18）。 */
    @Test
    fun `stream compact sizes are 0_7 of standard`() {
        val pairs = listOf(
            BuiltInLayouts.streamCompactLandscape() to BuiltInLayouts.standardLandscape(),
            BuiltInLayouts.streamCompactPortrait() to BuiltInLayouts.standardPortrait(),
        )
        for ((compact, standard) in pairs) {
            for (spec in compact.controls) {
                if (spec.kind == PadControlKind.TOUCHPAD) continue
                // 合體控件對應標準佈局的左／右搖桿
                val reference = when (spec.kind) {
                    PadControlKind.STICK_DPAD_TOGGLE ->
                        standard.controls.first { it.kind == PadControlKind.STICK_LEFT }
                    else -> standard.controls.first { it.kind == spec.kind }
                }
                assertEquals(reference.size * 0.7f, spec.size, 1e-5f, "${compact.id} ${spec.kind}")
            }
        }
    }

    @Test
    fun `out of range values are clamped on decode`() {
        val text = """{"id":"x","name":"X","orientation":"PORTRAIT","controls":[{"kind":"STICK_LEFT","centerX":1.5,"centerY":-1,"size":9,"opacity":0,
            "params":{"deadZone":0.9,"sensitivity":5}}]}"""
        val c = PadLayoutJson.decode(text).getOrThrow().controls[0]
        assertEquals(1f, c.centerX)
        assertEquals(0f, c.centerY)
        assertEquals(PadControlSpec.MAX_SIZE, c.size)
        assertEquals(PadControlSpec.MIN_OPACITY, c.opacity)
        assertEquals(0.5f, c.params.deadZone)
        assertEquals(2f, c.params.sensitivity)
    }

    @Test
    fun `peekVersion reads the version without full parse`() {
        assertEquals(3, PadLayoutJson.peekVersion("""{"version":3,"controls":"broken"}"""))
        assertNull(PadLayoutJson.peekVersion("nope"))
    }

    @Test
    fun `built in layouts are eight, unique, and within bounds`() {
        assertEquals(8, BuiltInLayouts.all.size)
        assertEquals(BuiltInLayouts.all.size, BuiltInLayouts.all.map { it.id }.distinct().size)
        for (layout in BuiltInLayouts.all) {
            assertTrue(layout.controls.isNotEmpty(), layout.id)
            for (c in layout.controls) {
                assertTrue(c.centerX in 0f..1f && c.centerY in 0f..1f, "${layout.id} ${c.kind}")
                assertTrue(c.size in PadControlSpec.MIN_SIZE..PadControlSpec.MAX_SIZE, "${layout.id} ${c.kind}")
            }
        }
        assertNotNull(BuiltInLayouts.byId(BuiltInLayouts.STANDARD_LANDSCAPE))
        assertNotNull(BuiltInLayouts.byId(BuiltInLayouts.STREAM_COMPACT_LANDSCAPE))
        assertNotNull(BuiltInLayouts.byId(BuiltInLayouts.STREAM_COMPACT_PORTRAIT))
        assertEquals(PadOrientation.PORTRAIT, BuiltInLayouts.defaultFor(PadOrientation.PORTRAIT).orientation)
        // 串流頁的預設與控制器頁不是同一套（15 §2.5）
        assertEquals(BuiltInLayouts.STREAM_COMPACT_LANDSCAPE, BuiltInLayouts.streamDefaultIdFor(PadOrientation.LANDSCAPE))
        assertEquals(BuiltInLayouts.STREAM_COMPACT_PORTRAIT, BuiltInLayouts.streamDefaultIdFor(PadOrientation.PORTRAIT))
    }

    @Test
    fun `built in layout controls do not overlap`() {
        val canvases = mapOf(PadOrientation.LANDSCAPE to (2000f to 1000f), PadOrientation.PORTRAIT to (1000f to 2000f))
        for (layout in BuiltInLayouts.all) {
            val (w, h) = canvases.getValue(layout.orientation)
            val boxes = layout.activeControls.map { it to it.boxIn(w, h) }
            for (i in boxes.indices) for (j in i + 1 until boxes.size) {
                val (a, ba) = boxes[i]
                val (b, bb) = boxes[j]
                val distance = hypot(ba.centerX - bb.centerX, ba.centerY - bb.centerY)
                val minDistance = (ba.inscribedRadius + bb.inscribedRadius) * 0.9f
                assertTrue(distance >= minDistance, "${layout.id}: ${a.kind} overlaps ${b.kind}")
            }
        }
    }

    @Test
    fun `hit test uses ellipse for round and rect for others`() {
        val round = PadControlSpec(PadControlKind.FACE_BOX, 0.5f, 0.5f, 0.2f)
        val rect = PadControlSpec(PadControlKind.L1, 0.5f, 0.5f, 0.2f)
        val box = round.boxIn(1000f, 1000f)
        val corner = box.centerX + box.halfWidth * 0.95f to box.centerY + box.halfHeight * 0.95f
        assertTrue(!round.containsPoint(corner.first, corner.second, 1000f, 1000f))
        val rectBox = rect.boxIn(1000f, 1000f)
        assertTrue(rect.containsPoint(rectBox.right - 1f, rectBox.bottom - 1f, 1000f, 1000f))
    }
}
