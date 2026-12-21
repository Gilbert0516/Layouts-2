package com.dylan.remotepad.core.input.touch

import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadStickSide
import com.dylan.remotepad.core.input.layout.StickDpadMode
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.input.layout.effectiveMask
import com.dylan.remotepad.core.input.layout.containsPoint
import com.dylan.remotepad.core.input.layout.togglePillContains
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.session.Motion
import com.dylan.remotepad.core.session.Touch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 引擎可調參數。 */
data class PadEngineOptions(
    /** 觸控板點擊判定：按下到抬起的最長時間。 */
    val tapMaxMillis: Long = 200L,
    /** 觸控板點擊判定：最大位移（畫布短邊比例）。 */
    val tapMaxMoveFraction: Float = 0.02f,
    /** 點擊送出的 TOUCHPAD 鍵脈衝長度。 */
    val tapPulseMillis: Long = 60L,
    /** 同時追蹤的 pointer 上限。 */
    val maxPointers: Int = 10,
)

/**
 * 虛擬手柄狀態機（01 §4.2、02 §6）。純 Kotlin，時間全部由呼叫端傳入。
 *
 * 規則：pointer 落下時綁到命中的控件，抬起前只影響該控件，所以多指互不干擾；
 * 每次事件後重新合成 [ControllerState]，只有實際變化時才更新 [output]。
 * 感測器資料透過 [setMotion] 併入，不參與變化判定以外的邏輯。
 */
class VirtualPadEngine(
    layout: PadLayout,
    isPs5: Boolean,
    private val options: PadEngineOptions = PadEngineOptions(),
) {
    private var layout: PadLayout = layout.sanitized()
    private var controls: List<PadControlSpec> = this.layout.controls
    private var isPs5: Boolean = isPs5
    private var width = 0f
    private var height = 0f

    private val bindings = HashMap<Int, PointerBinding>()
    private var touchIdNext = 0
    private var tapPulseUntil = 0L
    private var motion: Motion? = null
    private var lastOutput = PadEngineOutput()

    private val _output = MutableStateFlow(PadEngineOutput())

    /** 最新輸出；StateFlow 本身會合併連續更新。 */
    val output: StateFlow<PadEngineOutput> = _output.asStateFlow()

    val currentLayout: PadLayout get() = layout

    fun setLayout(newLayout: PadLayout) {
        layout = newLayout.sanitized()
        controls = layout.controls
        bindings.clear()
        publish(0L)
    }

    fun setConsoleGeneration(ps5: Boolean) {
        isPs5 = ps5
        publish(0L)
    }

    fun setCanvasSize(width: Float, height: Float) {
        if (this.width == width && this.height == height) return
        this.width = width
        this.height = height
        bindings.clear()
        publish(0L)
    }

    /** 併入最新的感測器資料；null 表示沒有感測器。 */
    fun setMotion(motion: Motion?, nowMs: Long) {
        this.motion = motion
        publish(nowMs)
    }

    /** @return 是否有控件吃掉這個 pointer（沒命中時回 false，讓上層把事件留給疊層按鈕）。 */
    fun onPointerDown(pointerId: Int, x: Float, y: Float, nowMs: Long): Boolean {
        if (width <= 0f || height <= 0f) return false
        if (bindings.size >= options.maxPointers) return false
        val index = hitTest(x, y) ?: return false
        val spec = controls[index]
        // 合體控件下緣的膠囊：吃掉這一下，只切模式，不綁成搖桿／十字鍵的推動（15 §2.5）
        if (spec.kind == PadControlKind.STICK_DPAD_TOGGLE && spec.togglePillContains(x, y, width, height)) {
            toggleMode(index, nowMs)
            return true
        }
        val binding = PointerBinding(index, x, y, nowMs, originX = x, originY = y)
        if (spec.kind == PadControlKind.TOUCHPAD) {
            binding.touchId = allocateTouchId()
        }
        bindings[pointerId] = binding
        updateBinding(binding, x, y)
        publish(nowMs)
        return true
    }

    /** @return 這個 pointer 是否綁在控件上；沒綁的話上層不該吃掉事件（長按面板要靠它）。 */
    fun onPointerMove(pointerId: Int, x: Float, y: Float, nowMs: Long): Boolean {
        val binding = bindings[pointerId] ?: return false
        binding.lastX = x
        binding.lastY = y
        binding.maxMove = maxOf(binding.maxMove, hypot(x - binding.downX, y - binding.downY))
        updateBinding(binding, x, y)
        publish(nowMs)
        return true
    }

    /** @return 這個 pointer 是否綁在控件上。 */
    fun onPointerUp(pointerId: Int, nowMs: Long): Boolean {
        val binding = bindings.remove(pointerId) ?: return false
        val spec = controls.getOrNull(binding.controlIndex)
        if (spec?.kind == PadControlKind.TOUCHPAD) {
            val shortSide = minOf(width, height)
            val isTap = nowMs - binding.downMs <= options.tapMaxMillis &&
                binding.maxMove <= shortSide * options.tapMaxMoveFraction
            if (isTap) tapPulseUntil = nowMs + options.tapPulseMillis
        }
        publish(nowMs)
        return true
    }

    /** @return 這個 pointer 是否綁在控件上。 */
    fun onPointerCancel(pointerId: Int, nowMs: Long): Boolean {
        bindings.remove(pointerId) ?: return false
        publish(nowMs)
        return true
    }

    /** 沒有輸入事件時也要定期呼叫，讓點擊脈衝能結束。 */
    fun tick(nowMs: Long) {
        if (tapPulseUntil != 0L && nowMs >= tapPulseUntil) {
            tapPulseUntil = 0L
            publish(nowMs)
        }
    }

    fun reset(nowMs: Long = 0L) {
        bindings.clear()
        tapPulseUntil = 0L
        publish(nowMs)
    }

    /**
     * 切換合體控件的模式（15 §2.5）。
     *
     * 狀態寫回佈局的 `params`，所以編輯器另存或匯出時帶得走；同時把還按在這個控件上的
     * 手指放掉——不放的話那根手指會帶著舊模式的狀態繼續跑（搖桿軸卡在最後一格、
     * 或方向鍵一直按著），切完模式按鍵就黏住了。
     */
    private fun toggleMode(index: Int, nowMs: Long) {
        val spec = controls.getOrNull(index) ?: return
        if (spec.kind != PadControlKind.STICK_DPAD_TOGGLE) return
        val next = spec.params.toggleMode.toggled()
        val updated = spec.copy(params = spec.params.copy(toggleMode = next))
        layout = layout.copy(controls = layout.controls.mapIndexed { i, c -> if (i == index) updated else c })
        controls = layout.controls
        bindings.entries.removeAll { it.value.controlIndex == index }
        publish(nowMs)
    }

    // ---- 內部 ----

    private class PointerBinding(
        val controlIndex: Int,
        val downX: Float,
        val downY: Float,
        val downMs: Long,
        var originX: Float,
        var originY: Float,
    ) {
        var lastX: Float = downX
        var lastY: Float = downY
        var maxMove: Float = 0f
        var touchId: Int = -1
        var stickX: Float = 0f
        var stickY: Float = 0f
        var directions: Set<DpadDirection> = emptySet()
        var triggerValue: Int = 0
    }

    private fun hitTest(x: Float, y: Float): Int? {
        var best: Int? = null
        var bestDistance = Float.MAX_VALUE
        controls.forEachIndexed { index, spec ->
            if (!spec.visible) return@forEachIndexed
            if (!spec.containsPoint(x, y, width, height)) return@forEachIndexed
            val box = spec.boxIn(width, height)
            val distance = hypot(x - box.centerX, y - box.centerY)
            if (distance < bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }

    private fun allocateTouchId(): Int {
        val id = touchIdNext
        touchIdNext = (touchIdNext + 1) and 0x7f
        return id
    }

    /** 合體控件這一刻算搖桿；其餘 kind 照原本的 [PadControlKind.isStick]。 */
    private fun PadControlSpec.actsAsStick(): Boolean =
        kind.isStick || (kind == PadControlKind.STICK_DPAD_TOGGLE && params.toggleMode == StickDpadMode.STICK)

    /** 合體控件這一刻算十字鍵。 */
    private fun PadControlSpec.actsAsDpad(): Boolean =
        kind == PadControlKind.DPAD || (kind == PadControlKind.STICK_DPAD_TOGGLE && params.toggleMode == StickDpadMode.DPAD)

    /** 合體控件驅動哪一根搖桿；非合體控件回 null。 */
    private fun PadControlSpec.stickSideOf(): PadStickSide? =
        if (kind == PadControlKind.STICK_DPAD_TOGGLE) params.toggleSide else null

    private fun updateBinding(binding: PointerBinding, x: Float, y: Float) {
        val spec = controls.getOrNull(binding.controlIndex) ?: return
        val box = spec.boxIn(width, height)
        when {
            spec.actsAsStick() -> {
                val radius = box.inscribedRadius
                if (radius <= 0f) return
                if (spec.params.stickMode == StickMode.FIXED) {
                    binding.originX = box.centerX
                    binding.originY = box.centerY
                } else {
                    // FOLLOW：手指拉出半徑時原點跟著走
                    val dx = x - binding.originX
                    val dy = y - binding.originY
                    val distance = hypot(dx, dy)
                    if (distance > radius) {
                        val overshoot = (distance - radius) / distance
                        binding.originX += dx * overshoot
                        binding.originY += dy * overshoot
                    }
                }
                val raw = clampToUnitCircle((x - binding.originX) / radius, (y - binding.originY) / radius)
                val shaped = applyDeadZone(raw.first, raw.second, spec.params.deadZone, spec.params.sensitivity)
                binding.stickX = shaped.first
                binding.stickY = shaped.second
            }

            spec.actsAsDpad() -> {
                binding.directions = dpadDirections(
                    dx = (x - box.centerX) / box.halfWidth,
                    dy = (y - box.centerY) / box.halfHeight,
                    centerDeadZone = spec.params.centerDeadZone,
                )
            }

            spec.kind.isAnalogTrigger -> {
                binding.triggerValue = if (!spec.params.pressure) {
                    TRIGGER_MAX
                } else {
                    val t = ((y - box.top) / box.height).coerceIn(0f, 1f)
                    val base = spec.params.pressureBase
                    ((base + (1f - base) * t) * TRIGGER_MAX).roundToInt().coerceIn(0, TRIGGER_MAX)
                }
            }

            else -> Unit
        }
    }

    private fun publish(nowMs: Long) {
        val next = compose(nowMs)
        if (next == lastOutput) return
        lastOutput = next
        _output.value = next
    }

    private fun compose(nowMs: Long): PadEngineOutput {
        var buttons = 0
        var l2 = 0
        var r2 = 0
        var leftX = 0f
        var leftY = 0f
        var rightX = 0f
        var rightY = 0f
        var micPressed = false
        val pressed = HashSet<Int>()
        val stickOffsets = HashMap<Int, StickOffset>()
        val dpad = HashMap<Int, Set<DpadDirection>>()
        val triggers = HashMap<Int, Int>()
        val touchpadPoints = HashMap<Int, MutableList<TouchpadPoint>>()
        val touches = ArrayList<Touch>(ControllerButton.TOUCHES_MAX)

        for (binding in bindings.values) {
            val spec = controls.getOrNull(binding.controlIndex) ?: continue
            pressed += binding.controlIndex
            when {
                // 合體控件在搖桿模式時就是它 params 指定的那一根（左或右），與 STICK_* 同一條路徑
                spec.kind == PadControlKind.STICK_LEFT ||
                    (spec.actsAsStick() && spec.stickSideOf() == PadStickSide.LEFT) -> {
                    leftX = pick(leftX, binding.stickX)
                    leftY = pick(leftY, binding.stickY)
                    stickOffsets[binding.controlIndex] = stickOffset(binding, spec)
                }

                spec.kind == PadControlKind.STICK_RIGHT ||
                    (spec.actsAsStick() && spec.stickSideOf() == PadStickSide.RIGHT) -> {
                    rightX = pick(rightX, binding.stickX)
                    rightY = pick(rightY, binding.stickY)
                    stickOffsets[binding.controlIndex] = stickOffset(binding, spec)
                }

                // 十字鍵模式的合體控件送的就是方向鍵位元，與獨立的 DPAD 控件一模一樣
                spec.actsAsDpad() -> {
                    dpad[binding.controlIndex] = binding.directions
                    buttons = buttons or binding.directions.toMask()
                }

                spec.kind == PadControlKind.L2 -> {
                    l2 = maxOf(l2, binding.triggerValue)
                    triggers[binding.controlIndex] = binding.triggerValue
                }

                spec.kind == PadControlKind.R2 -> {
                    r2 = maxOf(r2, binding.triggerValue)
                    triggers[binding.controlIndex] = binding.triggerValue
                }

                spec.kind == PadControlKind.TOUCHPAD -> {
                    val box = spec.boxIn(width, height)
                    val u = ((binding.lastX - box.left) / box.width).coerceIn(0f, 1f)
                    val v = ((binding.lastY - box.top) / box.height).coerceIn(0f, 1f)
                    touchpadPoints.getOrPut(binding.controlIndex) { ArrayList() }
                        .add(TouchpadPoint(binding.touchId, u, v))
                    if (touches.size < ControllerButton.TOUCHES_MAX) {
                        touches += Touch(
                            id = binding.touchId,
                            x = (u * (ControllerButton.touchpadWidth(isPs5) - 1)).roundToInt(),
                            y = (v * (ControllerButton.touchpadHeight(isPs5) - 1)).roundToInt(),
                        )
                    }
                }

                spec.kind == PadControlKind.MIC -> micPressed = true

                else -> buttons = buttons or spec.effectiveMask
            }
        }

        if (tapPulseUntil != 0L && nowMs < tapPulseUntil) {
            buttons = buttons or ControllerButton.TOUCHPAD
        }

        val state = ControllerState(
            buttons = buttons,
            l2 = l2,
            r2 = r2,
            leftX = toAxis(leftX),
            leftY = toAxis(leftY),
            rightX = toAxis(rightX),
            rightY = toAxis(rightY),
            touches = touches,
            motion = motion,
        )
        // 模式不是「按下才有」的狀態，所以不從 bindings 拿：每次都直接從佈局讀一遍，
        // 沒人碰的時候畫布也畫得出當下是搖桿還是十字鍵
        val toggleModes = HashMap<Int, StickDpadMode>()
        controls.forEachIndexed { index, spec ->
            if (spec.kind == PadControlKind.STICK_DPAD_TOGGLE) toggleModes[index] = spec.params.toggleMode
        }
        val visual = PadVisual(
            pressed = pressed,
            stickOffsets = stickOffsets,
            dpadDirections = dpad,
            triggerValues = triggers,
            touchpadPoints = touchpadPoints,
            toggleModes = toggleModes,
        )
        return PadEngineOutput(state = state, visual = visual, micPressed = micPressed)
    }

    private fun stickOffset(binding: PointerBinding, spec: PadControlSpec): StickOffset =
        if (spec.params.stickMode == StickMode.FOLLOW && width > 0f && height > 0f) {
            StickOffset(binding.stickX, binding.stickY, binding.originX / width, binding.originY / height)
        } else {
            StickOffset(binding.stickX, binding.stickY)
        }

    /** 兩個 pointer 綁到同一根搖桿時取幅度大的。 */
    private fun pick(current: Float, candidate: Float): Float =
        if (abs(candidate) > abs(current)) candidate else current

    private companion object {
        const val TRIGGER_MAX = 255

        fun clampToUnitCircle(x: Float, y: Float): Pair<Float, Float> {
            val magnitude = hypot(x, y)
            return if (magnitude > 1f) Pair(x / magnitude, y / magnitude) else Pair(x, y)
        }

        /** 死區內歸零，死區外線性重新映射到 0..1 再乘靈敏度。 */
        fun applyDeadZone(x: Float, y: Float, deadZone: Float, sensitivity: Float): Pair<Float, Float> {
            val magnitude = hypot(x, y)
            if (magnitude <= deadZone || magnitude == 0f) return Pair(0f, 0f)
            val scaled = ((magnitude - deadZone) / (1f - deadZone) * sensitivity).coerceIn(0f, 1f)
            val factor = scaled / magnitude
            return Pair(x * factor, y * factor)
        }

        fun dpadDirections(dx: Float, dy: Float, centerDeadZone: Float): Set<DpadDirection> {
            val magnitude = sqrt(dx * dx + dy * dy)
            if (magnitude < centerDeadZone) return emptySet()
            // 角度以右為 0°、逆時針為正（螢幕 y 向下，所以取 -dy）
            var degrees = Math.toDegrees(atan2(-dy, dx).toDouble()).toFloat()
            if (degrees < 0f) degrees += 360f
            val sector = ((degrees + 22.5f) / 45f).toInt() % 8
            return when (sector) {
                0 -> setOf(DpadDirection.RIGHT)
                1 -> setOf(DpadDirection.RIGHT, DpadDirection.UP)
                2 -> setOf(DpadDirection.UP)
                3 -> setOf(DpadDirection.UP, DpadDirection.LEFT)
                4 -> setOf(DpadDirection.LEFT)
                5 -> setOf(DpadDirection.LEFT, DpadDirection.DOWN)
                6 -> setOf(DpadDirection.DOWN)
                else -> setOf(DpadDirection.DOWN, DpadDirection.RIGHT)
            }
        }

        fun Set<DpadDirection>.toMask(): Int {
            var mask = 0
            for (direction in this) {
                mask = mask or when (direction) {
                    DpadDirection.UP -> ControllerButton.DPAD_UP
                    DpadDirection.DOWN -> ControllerButton.DPAD_DOWN
                    DpadDirection.LEFT -> ControllerButton.DPAD_LEFT
                    DpadDirection.RIGHT -> ControllerButton.DPAD_RIGHT
                }
            }
            return mask
        }

        fun toAxis(value: Float): Int =
            (value * ControllerState.AXIS_MAX).roundToInt().coerceIn(ControllerState.AXIS_MIN, ControllerState.AXIS_MAX)
    }
}
