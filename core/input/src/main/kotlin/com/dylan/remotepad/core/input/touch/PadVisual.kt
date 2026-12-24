package com.dylan.remotepad.core.input.touch

import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.StickDpadMode
import com.dylan.remotepad.core.session.ControllerState

/** 十字鍵方向。 */
enum class DpadDirection { UP, DOWN, LEFT, RIGHT }

/** 觸控板上的一個觸點（畫布內的 0..1 比例座標，供繪製）。 */
data class TouchpadPoint(val id: Int, val u: Float, val v: Float)

/**
 * 供繪製用的控件狀態，索引對應 [com.dylan.remotepad.core.input.layout.PadLayout.controls]。
 */
data class PadVisual(
    /** 被按下的控件索引。 */
    val pressed: Set<Int> = emptySet(),
    /** 搖桿索引 → 偏移（-1..1，Y 向下為正）。 */
    val stickOffsets: Map<Int, StickOffset> = emptyMap(),
    /** 十字鍵索引 → 目前方向。 */
    val dpadDirections: Map<Int, Set<DpadDirection>> = emptyMap(),
    /** 類比扳機索引 → 0..255。 */
    val triggerValues: Map<Int, Int> = emptyMap(),
    /** 觸控板索引 → 觸點。 */
    val touchpadPoints: Map<Int, List<TouchpadPoint>> = emptyMap(),
    /**
     * 合體控件索引 → 這一刻是搖桿還是十字鍵（15 §2.5）。
     *
     * 模式的真身在佈局的 `params`，但佈局是上層存檔用的那一份、切換不會即時回寫，
     * 所以畫布要畫什麼看這裡：引擎每次組合輸出都把當下的模式一起帶出來。
     */
    val toggleModes: Map<Int, StickDpadMode> = emptyMap(),
    /** Indeks setir yang sedang dipegang → sudut putar (derajat, positif = searah jarum jam). */
    val steerAngles: Map<Int, Float> = emptyMap(),
) {
    companion object {
        val Empty: PadVisual = PadVisual()
    }
}

/** 搖桿偏移與 FOLLOW 模式下的原點（畫布 0..1 比例），原點為 null 表示用控件中心。 */
data class StickOffset(
    val x: Float,
    val y: Float,
    val originU: Float? = null,
    val originV: Float? = null,
)

/** 引擎每次狀態變化的輸出。 */
data class PadEngineOutput(
    val state: ControllerState = ControllerState.Idle,
    val visual: PadVisual = PadVisual.Empty,
    /** 麥克風鍵是否被按住（協定沒有位元，由上層切換靜音）。 */
    val micPressed: Boolean = false,
) {
    /** 是否有任何控件被按著。 */
    val isActive: Boolean get() = visual.pressed.isNotEmpty()
}

/** 控件是否屬於「按下即送位元」的簡單按鍵。 */
internal val PadControlKind.isSimpleButton: Boolean
    get() = buttonMask != 0
