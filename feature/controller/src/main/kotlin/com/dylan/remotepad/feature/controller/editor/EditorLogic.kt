package com.dylan.remotepad.feature.controller.editor

import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlParams
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.containsPoint

/** 安全區（畫布 0..1 比例）：挖孔與手勢區以外的範圍（05 §9 佈局編輯器）。 */
data class SafeArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    companion object {
        val Full: SafeArea = SafeArea(0f, 0f, 1f, 1f)
    }
}

/** 佈局編輯器的純邏輯，可單測。 */
object EditorLogic {

    /** 依畫布座標找最上層命中的控件（後畫的在上面，所以由後往前找）。 */
    fun hitTest(layout: PadLayout, x: Float, y: Float, width: Float, height: Float): Int? {
        for (index in layout.controls.indices.reversed()) {
            val spec = layout.controls[index]
            if (!spec.isSwipeZone && spec.containsPoint(x, y, width, height)) return index
        }
        // Area SWIPE digambar di lapisan paling belakang, jadi baru dipilih bila tidak ada kontrol lain di titik itu.
        for (index in layout.controls.indices.reversed()) {
            val spec = layout.controls[index]
            if (spec.isSwipeZone && spec.containsPoint(x, y, width, height)) return index
        }
        return null
    }

    /** 把控件整個推回安全區內；控件比安全區還大時貼齊左上。 */
    fun clampIntoSafeArea(spec: PadControlSpec, safe: SafeArea, width: Float, height: Float): PadControlSpec {
        if (width <= 0f || height <= 0f) return spec
        val box = spec.boxIn(width, height)
        val minX = safe.left * width + box.halfWidth
        val maxX = safe.right * width - box.halfWidth
        val minY = safe.top * height + box.halfHeight
        val maxY = safe.bottom * height - box.halfHeight
        val cx = if (minX <= maxX) box.centerX.coerceIn(minX, maxX) else minX
        val cy = if (minY <= maxY) box.centerY.coerceIn(minY, maxY) else minY
        return spec.copy(centerX = cx / width, centerY = cy / height)
    }

    /** 拖曳：以像素位移移動控件並夾進安全區。 */
    fun move(spec: PadControlSpec, dxPx: Float, dyPx: Float, safe: SafeArea, width: Float, height: Float): PadControlSpec {
        if (width <= 0f || height <= 0f) return spec
        val moved = spec.copy(centerX = spec.centerX + dxPx / width, centerY = spec.centerY + dyPx / height)
        return clampIntoSafeArea(moved.sanitized(), safe, width, height)
    }

    /** 縮放：尺寸夾在允許範圍後再推回安全區。 */
    fun resize(spec: PadControlSpec, size: Float, safe: SafeArea, width: Float, height: Float): PadControlSpec {
        val resized = spec.copy(size = size.coerceIn(PadControlSpec.MIN_SIZE, MAX_EDIT_SIZE))
        return clampIntoSafeArea(resized, safe, width, height)
    }

    /** Area SWIPE boleh sampai 0.0 (tak terlihat tapi tetap aktif); kontrol lain minimal [PadControlSpec.MIN_OPACITY]. */
    fun setOpacity(spec: PadControlSpec, opacity: Float): PadControlSpec =
        spec.copy(opacity = opacity.coerceIn(spec.minOpacity, 1f))

    /**
     * Ganti stickMode STICK_RIGHT (FIXED / FOLLOW / SWIPE). Kontrol lain tidak diubah.
     * Keluar dari SWIPE dengan opacity 0.0 menaikkan opacity ke minimum kontrol biasa.
     */
    fun setStickMode(spec: PadControlSpec, mode: StickMode): PadControlSpec {
        if (spec.kind != PadControlKind.STICK_RIGHT) return spec
        val updated = spec.copy(params = spec.params.copy(stickMode = mode))
        return updated.copy(opacity = updated.opacity.coerceAtLeast(updated.minOpacity))
    }

    fun setSensitivity(spec: PadControlSpec, value: Float): PadControlSpec =
        spec.copy(params = spec.params.copy(sensitivity = value.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)))

    fun setDeadZone(spec: PadControlSpec, value: Float): PadControlSpec =
        spec.copy(params = spec.params.copy(deadZone = value.coerceIn(0f, MAX_DEAD_ZONE)))

    /**
     * Atur ukuran area SWIPE lewat widthRatio / heightRatio (0 = pakai ukuran bawaan), lalu
     * dorong kembali ke dalam safe area.
     */
    fun setSwipeArea(
        spec: PadControlSpec,
        widthRatio: Float,
        heightRatio: Float,
        safe: SafeArea,
        width: Float,
        height: Float,
    ): PadControlSpec {
        val resized = spec.copy(
            params = spec.params.copy(
                widthRatio = areaRatio(widthRatio),
                heightRatio = areaRatio(heightRatio),
            ),
        )
        return clampIntoSafeArea(resized, safe, width, height)
    }

    /**
     * Pindahkan area SWIPE ke separuh kanan layar dengan ukuran bawaan (ratio 0), lalu
     * dorong ke dalam safe area. Pada layar landscape 16:9 hasilnya kira-kira menutup separuh kanan.
     */
    fun swipeFillRightHalf(spec: PadControlSpec, safe: SafeArea, width: Float, height: Float): PadControlSpec {
        if (!spec.isSwipeZone) return spec
        val filled = spec.copy(
            centerX = 0.75f,
            centerY = 0.5f,
            size = SWIPE_FILL_SIZE,
            params = spec.params.copy(widthRatio = 0f, heightRatio = 0f),
        )
        return clampIntoSafeArea(filled, safe, width, height)
    }

    /** Setir atau tombol belok baru, di tengah layar. */
    fun newDrivingControl(kind: PadControlKind): PadControlSpec {
        val wheel = kind == PadControlKind.STEERING
        return PadControlSpec(
            kind = kind,
            centerX = when (kind) {
                PadControlKind.STEER_LEFT -> 0.4f
                PadControlKind.STEER_RIGHT -> 0.6f
                else -> 0.5f
            },
            centerY = 0.5f,
            size = if (wheel) 0.45f else 0.16f,
            params = if (wheel) PadControlParams(deadZone = 0.05f) else PadControlParams(),
        )
    }

    private fun areaRatio(value: Float): Float = if (value <= 0f) 0f else value.coerceIn(MIN_AREA_RATIO, MAX_AREA_RATIO)

    /** 使用者佈局的 id 與名稱：內建佈局不能被覆寫，編輯時複製一份。 */
    fun forkIfBuiltIn(layout: PadLayout, builtIn: Boolean, newId: String, copySuffix: String): PadLayout =
        if (builtIn) layout.copy(id = newId, name = "${layout.name} $copySuffix") else layout

    /**
     * 存檔前把佈局的方向對齊編輯方向（19 B2b）。
     *
     * 編輯器鎖在路由指定的方向裡擺位置，座標是照那個方向的畫布比例排的，存檔就必須標成那個方向；
     * 以前只有匯入 JSON 時才設方向，從預設、內建副本或另一個方向的佈局開始改時，
     * 存進去的方向跟著來源走，清單頁與串流頁會把它分到錯的那一邊。
     */
    fun forSave(layout: PadLayout, orientation: PadOrientation): PadLayout =
        if (layout.orientation == orientation) layout else layout.copy(orientation = orientation)

    /** 05 §6：手柄面鍵可放大到 96dp；以短邊比例表示的上限。 */
    const val MAX_EDIT_SIZE: Float = 0.6f

    const val MIN_SENSITIVITY: Float = 0.25f
    const val MAX_SENSITIVITY: Float = 20f
    const val MAX_DEAD_ZONE: Float = 0.9f
    const val MIN_AREA_RATIO: Float = 0.3f
    const val SWIPE_FILL_SIZE: Float = 0.5f
    const val MAX_AREA_RATIO: Float = 8f
}
