package com.dylan.remotepad.core.input.touch

import com.dylan.remotepad.core.input.layout.PadControlKind
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadStickSide
import com.dylan.remotepad.core.input.layout.StickDpadMode
import com.dylan.remotepad.core.input.layout.StickMode
import com.dylan.remotepad.core.input.layout.SwitchTrigger
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.input.layout.effectiveMask
import com.dylan.remotepad.core.input.layout.containsPoint
import com.dylan.remotepad.core.input.layout.supportsAutoActions
import com.dylan.remotepad.core.input.layout.supportsLayoutSwitch
import com.dylan.remotepad.core.input.layout.togglePillContains
import com.dylan.remotepad.core.session.ControllerButton
import com.dylan.remotepad.core.session.ControllerState
import com.dylan.remotepad.core.session.Motion
import com.dylan.remotepad.core.session.Touch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** 引擎可調參數。 */
data class PadEngineOptions(
    /** 觸控板點擊判定：按下到抬起的最長時間。 */
    val tapMaxMillis: Long = 200L,
    /** 觸控板點擊判定：最大位移（畫布短邊比例）。 */
    val tapMaxMoveFraction: Float = 0.02f,
    /** 點擊送出的 TOUCHPAD 鍵脈衝長度。 */
    val tapPulseMillis: Long = 60L,
    /** Klik singkat tombol COMBO dipertahankan minimal selama ini (ms) agar terbaca bersamaan. */
    val comboMinHoldMillis: Long = 60L,
    /** 同時追蹤的 pointer 上限。 */
    val maxPointers: Int = 10,
    /** SWIPE: tanpa gerak baru selama ini (ms) -> analog kanan di-reset ke (0, 0) walau jari masih menempel. */
    val swipeIdleResetMs: Long = 45L,
    /** SWIPE: filter anti-tremor; gerak lebih kecil dari ini (pecahan sisi pendek layar) tidak dihitung. */
    val swipeSlopFraction: Float = 0.0015f,
    /** SWIPE: kecepatan jari (sisi pendek layar per detik) yang memberi defleksi penuh pada sensitivity 1. */
    val swipeFullSpeed: Float = 2.5f,
    /** SWIPE: konstanta waktu smoothing ringan (ms); makin kecil makin responsif. */
    val swipeSmoothTauMs: Float = 8f,
    /** SWIPE: dorongan minimum bila deadZone = 0 (anti-deadzone game PS4, sekitar 0.15..0.20). */
    val swipeDefaultFloor: Float = 0.18f,
    /** SWIPE: selisih kecil di atas deadzone supaya output benar-benar melewatinya. */
    val swipeFloorMargin: Float = 0.02f,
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

    private class ActiveComboPulse(
        val mask: Int,
        val l2: Boolean,
        val r2: Boolean,
        val untilMs: Long,
    )

    private val comboPulses = ArrayList<ActiveComboPulse>()
    private var motion: Motion? = null
    private var lastOutput = PadEngineOutput()

    private val _output = MutableStateFlow(PadEngineOutput())

    private val _layoutSwitches = MutableSharedFlow<PadLayoutSwitch>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Permintaan pindah layout dari tombol (lihat PadControlParams.switchLayoutId). */
    val layoutSwitches: SharedFlow<PadLayoutSwitch> = _layoutSwitches.asSharedFlow()

    /** Event pindah layout yang menunggu dikirim setelah state engine selesai diubah. */
    private val pendingSwitches = ArrayList<PadLayoutSwitch>()

    /** Tombol tahan-otomatis yang sedang terkunci (indeks kontrol) dan kapan mulai terkunci. */
    private val latched = HashSet<Int>()
    private val latchStartMs = HashMap<Int, Long>()

    /** Kamera MOUSE_LIKE yang sedang aktif; tetap ada setelah jari diangkat sampai tabungannya habis. */
    private var mouse: MouseAim? = null

    /** 最新輸出；StateFlow 本身會合併連續更新。 */
    val output: StateFlow<PadEngineOutput> = _output.asStateFlow()

    val currentLayout: PadLayout get() = layout

    fun setLayout(newLayout: PadLayout) {
        layout = newLayout.sanitized()
        controls = layout.controls
        clearBindings()
        latched.clear()
        latchStartMs.clear()
        publish(0L)
        flushSwitches()
    }

    /**
     * Ganti layout tanpa memutus jari yang sedang menekan (dipakai tombol "pindah layout").
     *
     * Jari yang menekan tombol dicocokkan ke tombol yang sama di layout baru; kalau tombolnya tidak ada,
     * tombol tetap tertekan sampai jari diangkat. Tahan-otomatis tetap terkunci hanya bila layout baru
     * punya tombol yang sama dengan tahan-otomatis aktif, selain itu dilepas supaya tidak nyangkut.
     */
    fun switchLayout(newLayout: PadLayout) {
        val next = newLayout.sanitized()
        // Host boleh menerapkan ulang layout yang sama (mis. setelah pengaturan berubah).
        if (next == layout) return
        val oldControls = controls
        layout = next
        controls = next.controls
        mouse = null // ganti layout: hentikan sisa putaran

        val carriedLatches = HashMap<Int, Long>()
        for (index in latched) {
            val old = oldControls.getOrNull(index) ?: continue
            val target = findSameControl(old) ?: continue
            if (controls[target].params.autoHold) carriedLatches[target] = latchStartMs[index] ?: 0L
        }
        latched.clear()
        latchStartMs.clear()
        latched += carriedLatches.keys
        latchStartMs.putAll(carriedLatches)

        val iterator = bindings.entries.iterator()
        while (iterator.hasNext()) {
            val binding = iterator.next().value
            if (binding.detached) continue
            val old = oldControls.getOrNull(binding.controlIndex)
            var target = if (old == null) null else findSameControl(old)
            // D-pad yang pindah tempat akan membaca arah yang salah: pertahankan arah lama saja.
            if (target != null && old?.actsAsDpad() == true &&
                !controls[target].containsPoint(binding.lastX, binding.lastY, width, height)
            ) {
                target = null
            }
            if (target != null) {
                binding.controlIndex = target
                // Setir di layout baru bisa beda posisi: ambil ulang sudut jari supaya tidak melompat.
                binding.steerLastTouch = Float.NaN
                updateBinding(binding, binding.lastX, binding.lastY, binding.lastMotionMs)
            } else if (old != null && (old.kind.supportsLayoutSwitch || binding.holdSwitch)) {
                carry(binding, old)
            } else {
                iterator.remove()
            }
        }
        // Jari yang masih di area mouse mulai lagi dari tabungan kosong
        for (binding in bindings.values) {
            if (!binding.isMouse || binding.inert || binding.detached) continue
            val spec = controls.getOrNull(binding.controlIndex) ?: continue
            mouse = MouseAim(spec, binding.lastX, binding.lastY, -1L)
        }
        publish(0L)
    }

    /** Lepaskan jari dari kontrol lama, tapi tombolnya tetap tertekan sampai jari diangkat. */
    private fun carry(binding: PointerBinding, old: PadControlSpec) {
        val latching = old.kind.supportsAutoActions && old.params.autoHold
        if (!latching) {
            when {
                old.kind.isSteerButton -> binding.carrySteer = old.kind.steerDirection
                old.kind == PadControlKind.L2 -> binding.carryL2 = TRIGGER_MAX
                old.kind == PadControlKind.R2 -> binding.carryR2 = TRIGGER_MAX
                old.kind == PadControlKind.COMBO -> {
                    binding.carryMask = old.effectiveMask
                    if (old.params.comboL2) binding.carryL2 = TRIGGER_MAX
                    if (old.params.comboR2) binding.carryR2 = TRIGGER_MAX
                }
                old.actsAsDpad() -> binding.carryMask = binding.directions.toMask()
                else -> binding.carryMask = old.effectiveMask
            }
        }
        binding.detached = true
        binding.controlIndex = -1
    }

    fun setConsoleGeneration(ps5: Boolean) {
        isPs5 = ps5
        publish(0L)
    }

    fun setCanvasSize(width: Float, height: Float) {
        if (this.width == width && this.height == height) return
        this.width = width
        this.height = height
        clearBindings()
        publish(0L)
        flushSwitches()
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
        if (spec.isMouseZone) {
            binding.isMouse = true
            binding.inert = bindings.values.any { it.isMouse && !it.inert }
            // Sentuhan baru = jangkar baru dan tabungan nol, jadi putaran berhenti seketika
            if (!binding.inert) mouse = MouseAim(spec, x, y, nowMs)
        } else if (spec.isSwipeZone) {
            binding.isSwipe = true
            // Satu area SWIPE hanya melacak satu pointer aktif.
            binding.inert = bindings.values.any { it.isSwipe && !it.inert && it.controlIndex == index }
        } else if (spec.kind == PadControlKind.STEERING) {
            // Satu setir hanya mengikuti satu jari.
            binding.inert = bindings.values.any { !it.inert && it.controlIndex == index }
        }
        bindings[pointerId] = binding
        updateBinding(binding, x, y, nowMs)
        onControlPressed(index, spec, binding, nowMs)
        publish(nowMs)
        flushSwitches()
        return true
    }

    /** Tombol baru ditekan: kunci/lepas tahan-otomatis dan minta pindah layout bila diatur. */
    private fun onControlPressed(index: Int, spec: PadControlSpec, binding: PointerBinding, nowMs: Long) {
        if (spec.kind.supportsAutoActions && spec.params.autoHold) {
            if (!latched.remove(index)) {
                // Mengunci satu arah belok melepas kuncian arah lawannya.
                if (spec.kind.isSteerButton) releaseOppositeSteerLatch(spec.kind)
                latched += index
                latchStartMs[index] = nowMs
            } else {
                latchStartMs.remove(index)
            }
        }
        // Kontrol gabungan hanya dianggap tombol saat sedang dalam mode D-pad.
        val isButton = spec.kind.supportsLayoutSwitch && !spec.actsAsStick()
        val target = spec.params.switchLayoutId
        if (isButton && target.isNotBlank()) {
            val hold = spec.params.switchTrigger == SwitchTrigger.HOLD
            binding.holdSwitch = hold
            pendingSwitches += PadLayoutSwitch(target, hold)
        }
    }

    private fun releaseOppositeSteerLatch(kind: PadControlKind) {
        val opposite = latched.filter {
            val other = controls.getOrNull(it)?.kind
            other != null && other.steerDirection == -kind.steerDirection
        }
        for (index in opposite) {
            latched.remove(index)
            latchStartMs.remove(index)
        }
    }

    /** Tombol "pindah layout saat ditahan" dilepas: minta host kembali ke layout sebelumnya. */
    private fun releaseSwitch(binding: PointerBinding) {
        if (!binding.holdSwitch) return
        binding.holdSwitch = false
        // Kembali ke layout asal hanya setelah tombol "tahan" terakhir dilepas.
        if (bindings.values.none { it !== binding && it.holdSwitch }) {
            pendingSwitches += PadLayoutSwitch(null, true)
        }
    }

    /**
     * Kirim event pindah layout. Dipanggil paling akhir: host boleh langsung memanggil
     * [switchLayout] dari dalam collector, jadi state engine harus sudah konsisten.
     */
    private fun flushSwitches() {
        if (pendingSwitches.isEmpty()) return
        val events = pendingSwitches.toList()
        pendingSwitches.clear()
        for (event in events) _layoutSwitches.tryEmit(event)
    }

    private fun clearBindings() {
        for (binding in bindings.values) releaseSwitch(binding)
        bindings.clear()
        mouse = null
        comboPulses.clear()
    }

    private fun findSameControl(old: PadControlSpec): Int? {
        var best: Int? = null
        var bestDistance = Float.MAX_VALUE
        controls.forEachIndexed { index, spec ->
            if (!spec.visible || !spec.isSameControlAs(old)) return@forEachIndexed
            val distance = hypot(spec.centerX - old.centerX, spec.centerY - old.centerY)
            if (distance < bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }

    private fun PadControlSpec.isSameControlAs(other: PadControlSpec): Boolean =
        kind == other.kind &&
            isSwipeZone == other.isSwipeZone &&
            isMouseZone == other.isMouseZone &&
            (kind != PadControlKind.COMBO ||
                (params.comboMask == other.params.comboMask &&
                    params.comboL2 == other.params.comboL2 &&
                    params.comboR2 == other.params.comboR2))

    /** @return 這個 pointer 是否綁在控件上；沒綁的話上層不該吃掉事件（長按面板要靠它）。 */
    fun onPointerMove(pointerId: Int, x: Float, y: Float, nowMs: Long): Boolean {
        val binding = bindings[pointerId] ?: return false
        binding.lastX = x
        binding.lastY = y
        binding.maxMove = maxOf(binding.maxMove, hypot(x - binding.downX, y - binding.downY))
        updateBinding(binding, x, y, nowMs)
        publish(nowMs)
        return true
    }

    /** @return 這個 pointer 是否綁在控件上。 */
    fun onPointerUp(pointerId: Int, nowMs: Long): Boolean {
        val binding = bindings.remove(pointerId) ?: return false
        releaseSwitch(binding)
        if (binding.isMouse && !binding.inert) mouse?.down = false
        val spec = controls.getOrNull(binding.controlIndex)
        if (spec?.kind == PadControlKind.TOUCHPAD) {
            val shortSide = minOf(width, height)
            val isTap = nowMs - binding.downMs <= options.tapMaxMillis &&
                binding.maxMove <= shortSide * options.tapMaxMoveFraction
            if (isTap) tapPulseUntil = nowMs + options.tapPulseMillis
        }
        if (spec?.kind == PadControlKind.COMBO &&
            !binding.detached &&
            !spec.params.autoHold &&
            !spec.params.turbo &&
            (spec.effectiveMask != 0 || spec.params.comboL2 || spec.params.comboR2)
        ) {
            val untilMs = binding.downMs + options.comboMinHoldMillis
            if (nowMs < untilMs) {
                comboPulses += ActiveComboPulse(
                    mask = spec.effectiveMask,
                    l2 = spec.params.comboL2,
                    r2 = spec.params.comboR2,
                    untilMs = untilMs,
                )
            }
        }
        publish(nowMs)
        flushSwitches()
        return true
    }

    /** @return 這個 pointer 是否綁在控件上。 */
    fun onPointerCancel(pointerId: Int, nowMs: Long): Boolean {
        val binding = bindings.remove(pointerId) ?: return false
        releaseSwitch(binding)
        if (binding.isMouse && !binding.inert) mouse = null
        publish(nowMs)
        flushSwitches()
        return true
    }

    /** 沒有輸入事件時也要定期呼叫，讓點擊脈衝能結束。 */
    fun tick(nowMs: Long) {
        var changed = false
        if (tapPulseUntil != 0L && nowMs >= tapPulseUntil) {
            tapPulseUntil = 0L
            changed = true
        }
        if (comboPulses.isNotEmpty()) {
            val removed = comboPulses.removeAll { nowMs >= it.untilMs }
            if (removed) changed = true
        }
        // SWIPE: jari diam di layar tidak boleh membuat kamera nyangkut.
        for (binding in bindings.values) {
            if (!binding.isSwipe || binding.inert) continue
            val active = binding.stickX != 0f || binding.stickY != 0f
            if (active && nowMs - binding.lastMotionMs >= options.swipeIdleResetMs) {
                binding.stickX = 0f
                binding.stickY = 0f
                binding.smoothX = 0f
                binding.smoothY = 0f
                changed = true
            }
        }
        if (stepMouse(nowMs)) changed = true
        if (changed || turboRunning()) publish(nowMs)
    }

    /** Ada tombol turbo yang sedang aktif (ditekan jari atau terkunci): keluarannya berdenyut menurut waktu. */
    private fun turboRunning(): Boolean {
        for (binding in bindings.values) {
            if (binding.inert || binding.detached) continue
            val spec = controls.getOrNull(binding.controlIndex) ?: continue
            if (spec.kind.supportsAutoActions && spec.params.turbo && !spec.params.autoHold) return true
        }
        for (index in latched) {
            if (controls.getOrNull(index)?.params?.turbo == true) return true
        }
        return false
    }

    fun reset(nowMs: Long = 0L) {
        clearBindings()
        latched.clear()
        latchStartMs.clear()
        tapPulseUntil = 0L
        publish(nowMs)
        flushSwitches()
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
        val dropped = bindings.filterValues { it.controlIndex == index }
        for ((pointerId, binding) in dropped) {
            bindings.remove(pointerId)
            releaseSwitch(binding)
        }
        publish(nowMs)
        flushSwitches()
    }

    // ---- 內部 ----

    private class PointerBinding(
        var controlIndex: Int,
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

        /** Tombol "pindah layout saat ditahan" yang jarinya belum diangkat. */
        var holdSwitch: Boolean = false

        /** Jari terlepas dari kontrolnya karena layout berganti; tombolnya tetap tertekan (carry*) sampai jari diangkat. */
        var detached: Boolean = false
        var carryMask: Int = 0
        var carryL2: Int = 0
        var carryR2: Int = 0
        var carrySteer: Int = 0

        // ---- STEERING ----
        var steerAngle: Float = 0f

        /** Sudut jari terakhir terhadap pusat setir; NaN = belum ada acuan. */
        var steerLastTouch: Float = Float.NaN

        // ---- SWIPE (hanya dipakai bila isSwipe) ----
        var isSwipe: Boolean = false
        var isMouse: Boolean = false

        /** Pointer kedua di area SWIPE yang sama: ditelan supaya tidak memicu long-press, tapi tak menghasilkan output. */
        var inert: Boolean = false
        var anchorX: Float = downX
        var anchorY: Float = downY
        var anchorMs: Long = downMs
        var lastMotionMs: Long = downMs
        var smoothX: Float = 0f
        var smoothY: Float = 0f
    }

    /**
     * Area SWIPE ada di lapisan paling belakang: tombol dan kontrol lain dicari dulu,
     * area SWIPE baru dipakai bila sentuhan jatuh di ruang kosongnya.
     */
    private fun hitTest(x: Float, y: Float): Int? =
        nearestHit(x, y, swipeZones = false) ?: nearestHit(x, y, swipeZones = true)

    private fun nearestHit(x: Float, y: Float, swipeZones: Boolean): Int? {
        var best: Int? = null
        var bestDistance = Float.MAX_VALUE
        controls.forEachIndexed { index, spec ->
            if (!spec.visible) return@forEachIndexed
            if (spec.isSwipeZone != swipeZones) return@forEachIndexed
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

    private fun updateBinding(binding: PointerBinding, x: Float, y: Float, nowMs: Long) {
        if (binding.inert) return
        val spec = controls.getOrNull(binding.controlIndex) ?: return
        val box = spec.boxIn(width, height)
        when {
            binding.isMouse -> updateMouse(x, y)

            binding.isSwipe -> updateSwipe(binding, spec, x, y, nowMs)

            spec.kind == PadControlKind.STEERING -> updateSteering(binding, spec, box.centerX, box.centerY, box.inscribedRadius, x, y)

            spec.actsAsStick() -> {
                val radius = box.inscribedRadius
                if (radius <= 0f) return
                // SWIPE di kontrol selain STICK_RIGHT diperlakukan FIXED (hanya FOLLOW yang mengikuti jari).
                if (spec.params.stickMode != StickMode.FOLLOW) {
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

    /**
     * Setir: sudutnya mengikuti perubahan sudut jari terhadap pusat, jadi boleh dipegang di mana saja
     * tanpa melompat. Terlalu dekat pusat sudutnya tidak stabil, sehingga diabaikan.
     */
    private fun updateSteering(
        binding: PointerBinding,
        spec: PadControlSpec,
        centerX: Float,
        centerY: Float,
        radius: Float,
        x: Float,
        y: Float,
    ) {
        val maxAngle = spec.params.steerMaxAngle
        val dx = x - centerX
        val dy = y - centerY
        if (hypot(dx, dy) < radius * STEER_HUB_FRACTION) {
            binding.steerLastTouch = Float.NaN
        } else {
            val touch = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            val last = binding.steerLastTouch
            if (!last.isNaN()) {
                var delta = touch - last
                if (delta > 180f) delta -= 360f
                if (delta < -180f) delta += 360f
                binding.steerAngle += delta
            }
            binding.steerLastTouch = touch
        }
        binding.steerAngle = binding.steerAngle.coerceIn(-maxAngle, maxAngle)
        binding.stickX =
            applyDeadZone(binding.steerAngle / maxAngle, 0f, spec.params.deadZone, spec.params.sensitivity).first
    }

    /** MOUSE_LIKE: event sentuh hanya menabung gerak; analog dikirim oleh [stepMouse]. */
    private fun updateMouse(x: Float, y: Float) {
        val aim = mouse ?: return
        val shortSide = minOf(width, height)
        if (shortSide <= 0f) return
        val params = aim.spec.params
        val rawX = (x - aim.lastX) / shortSide
        val rawY = (y - aim.lastY) / shortSide
        aim.lastX = x
        aim.lastY = y
        val dx = rawX * params.sensitivity
        val dy = rawY * params.sensitivity
        // Ganti arah membuang tabungan lama. Getaran kecil (mis. saat jari diangkat) tidak dihitung.
        if (abs(rawX) > MOUSE_REVERSE_MIN && dx * aim.residualX < 0f) aim.residualX = 0f
        if (abs(rawY) > MOUSE_REVERSE_MIN && dy * aim.residualY < 0f) aim.residualY = 0f
        aim.residualX += dx
        aim.residualY += dy
        val length = hypot(aim.residualX, aim.residualY)
        if (length > params.mouseQueueMax) {
            val scale = params.mouseQueueMax / length
            aim.residualX *= scale
            aim.residualY *= scale
        }
    }

    /** Langkah ~60 Hz dari [tick]: kuras sebagian tabungan menjadi analog kanan. @return true bila output berubah. */
    private fun stepMouse(nowMs: Long): Boolean {
        val aim = mouse ?: return false
        if (aim.lastStepMs < 0L) {
            aim.lastStepMs = nowMs
            return false
        }
        val elapsed = nowMs - aim.lastStepMs
        if (elapsed < MOUSE_STEP_MS) return false
        aim.lastStepMs = nowMs
        val params = aim.spec.params
        val magnitude = hypot(aim.residualX, aim.residualY)
        val noise = maxOf(MOUSE_EPSILON, params.deadZone * MOUSE_NOISE_SCALE)
        var outX = 0f
        var outY = 0f
        if (elapsed > MOUSE_STALE_MS) {
            // Loop sempat berhenti: jangan lanjutkan putaran lama
            aim.residualX = 0f
            aim.residualY = 0f
        } else if (magnitude >= noise) {
            val dt = (elapsed / 1000f).coerceAtMost(MOUSE_MAX_DT)
            val maxDrain = params.mouseDrainSpeed * MOUSE_BASE_DRAIN * dt
            val drain = minOf(magnitude, maxDrain)
            val dirX = aim.residualX / magnitude
            val dirY = aim.residualY / magnitude
            val raw = (drain / maxDrain).coerceIn(0f, 1f)
            val level = params.antiDeadZone + raw * (1f - params.antiDeadZone)
            val shaped = clampToUnitCircle(dirX * level, dirY * level)
            outX = shaped.first
            outY = shaped.second
            aim.residualX -= dirX * drain
            aim.residualY -= dirY * drain
        } else if (!aim.down) {
            aim.residualX = 0f
            aim.residualY = 0f
        }
        // Selama jari menempel, sisa kecil di bawah ambang tetap disimpan supaya geseran pelan terkumpul
        val changed = outX != aim.outX || outY != aim.outY
        aim.outX = outX
        aim.outY = outY
        if (!aim.down && outX == 0f && outY == 0f) mouse = null
        return changed
    }

    private class MouseAim(
        val spec: PadControlSpec,
        var lastX: Float,
        var lastY: Float,
        var lastStepMs: Long,
    ) {
        var down: Boolean = true
        var residualX: Float = 0f
        var residualY: Float = 0f
        var outX: Float = 0f
        var outY: Float = 0f
    }

    /**
     * SWIPE: hitung analog kanan dari selisih gerak jari (bukan jarak dari titik awal).
     *
     * 1. delta dihitung terhadap sampel terakhir yang diterima; gerak di bawah ambang anti-tremor
     *    dikumpulkan dulu (anchor tidak maju) supaya gerak sangat pelan tidak hilang.
     * 2. delta dinormalisasi ke sisi pendek layar dan waktu (kecepatan), jadi rasanya sama di
     *    resolusi / kepadatan layar dan refresh rate 60 / 120 Hz yang berbeda.
     * 3. dikali sensitivity, dihaluskan EMA ringan, lalu diberi dorongan minimum anti-deadzone
     *    dan di-clamp radial.
     */
    private fun updateSwipe(binding: PointerBinding, spec: PadControlSpec, x: Float, y: Float, nowMs: Long) {
        val shortSide = minOf(width, height)
        if (shortSide <= 0f) return
        val dx = x - binding.anchorX
        val dy = y - binding.anchorY
        val distance = hypot(dx, dy)
        if (distance < shortSide * options.swipeSlopFraction) return

        val gap = nowMs - binding.anchorMs
        // Setelah jeda lama (jari diam lalu bergerak lagi) jangan hitung selisih waktu mentah:
        // itu akan membuat kecepatan terlihat sangat pelan.
        val dtMs = if (gap > options.swipeIdleResetMs) SWIPE_NOMINAL_DT_MS else gap.toFloat().coerceAtLeast(SWIPE_MIN_DT_MS)
        binding.anchorX = x
        binding.anchorY = y
        binding.anchorMs = nowMs
        binding.lastMotionMs = nowMs

        val speed = distance / shortSide / (dtMs / 1000f)
        val magnitude = (speed / options.swipeFullSpeed * spec.params.sensitivity).coerceIn(0f, 1f)
        val rawX = dx / distance * magnitude
        val rawY = dy / distance * magnitude

        if (binding.smoothX == 0f && binding.smoothY == 0f) {
            // Awal gerakan: tanpa smoothing supaya tidak ada lag di sentuhan pertama.
            binding.smoothX = rawX
            binding.smoothY = rawY
        } else {
            val alpha = 1f - exp(-dtMs / options.swipeSmoothTauMs)
            binding.smoothX += alpha * (rawX - binding.smoothX)
            binding.smoothY += alpha * (rawY - binding.smoothY)
        }
        val shaped = swipeOutput(binding.smoothX, binding.smoothY, spec.params.deadZone)
        binding.stickX = shaped.first
        binding.stickY = shaped.second
    }

    /**
     * Anti-deadzone: begitu ada gerak, output langsung melewati deadzone game
     * (deadZone bila > 0, kalau tidak [PadEngineOptions.swipeDefaultFloor]) lalu naik linear ke 1.0.
     */
    private fun swipeOutput(x: Float, y: Float, deadZone: Float): Pair<Float, Float> {
        val magnitude = hypot(x, y)
        if (magnitude < SWIPE_EPSILON) return Pair(0f, 0f)
        val base = if (deadZone > 0f) deadZone else options.swipeDefaultFloor
        val floor = (base + options.swipeFloorMargin).coerceAtMost(SWIPE_MAX_FLOOR)
        val level = floor + (1f - floor) * magnitude.coerceAtMost(1f)
        return clampToUnitCircle(x / magnitude * level, y / magnitude * level)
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
        val steerAngles = HashMap<Int, Float>()

        // Tombol belok: yang terakhir ditekan menang; ditekan persis bersamaan = netral.
        var steerDirection = 0
        var steerSince = Long.MIN_VALUE
        var steerOn = false

        fun offerSteer(direction: Int, sinceMs: Long, on: Boolean) {
            if (sinceMs > steerSince) {
                steerDirection = direction
                steerSince = sinceMs
                steerOn = on
            } else if (sinceMs == steerSince && direction != steerDirection) {
                steerDirection = 0
            }
        }

        fun addOutput(spec: PadControlSpec) {
            when (spec.kind) {
                PadControlKind.L2 -> l2 = maxOf(l2, TRIGGER_MAX)
                PadControlKind.R2 -> r2 = maxOf(r2, TRIGGER_MAX)
                PadControlKind.COMBO -> {
                    buttons = buttons or spec.effectiveMask
                    if (spec.params.comboL2) l2 = maxOf(l2, TRIGGER_MAX)
                    if (spec.params.comboR2) r2 = maxOf(r2, TRIGGER_MAX)
                }
                else -> buttons = buttons or spec.effectiveMask
            }
        }

        for (binding in bindings.values) {
            if (binding.inert) continue
            if (binding.detached) {
                // Layout berganti saat jari menekan: tombolnya tetap tertekan sampai jari diangkat
                buttons = buttons or binding.carryMask
                l2 = maxOf(l2, binding.carryL2)
                r2 = maxOf(r2, binding.carryR2)
                if (binding.carrySteer != 0) offerSteer(binding.carrySteer, binding.downMs, true)
                continue
            }
            val spec = controls.getOrNull(binding.controlIndex) ?: continue
            if (binding.isMouse) {
                pressed += binding.controlIndex
                continue
            }
            if (spec.kind.isSteerButton) {
                if (!spec.params.autoHold) {
                    pressed += binding.controlIndex
                    val on = !spec.params.turbo || turboPhaseOn(nowMs - binding.downMs, spec.params.turboHz)
                    offerSteer(spec.kind.steerDirection, binding.downMs, on)
                }
                continue
            }
            if (spec.kind.supportsAutoActions) {
                // Tahan-otomatis: keluarannya dari status terkunci (lihat di bawah), bukan dari jari
                if (spec.params.autoHold) continue
                if (spec.params.turbo) {
                    pressed += binding.controlIndex
                    if (turboPhaseOn(nowMs - binding.downMs, spec.params.turboHz)) addOutput(spec)
                    continue
                }
            }
            pressed += binding.controlIndex
            when {
                spec.kind == PadControlKind.STEERING -> {
                    leftX = pick(leftX, binding.stickX)
                    steerAngles[binding.controlIndex] = binding.steerAngle
                }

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

                else -> addOutput(spec)
            }
        }

        // Tombol tahan-otomatis yang terkunci tetap menekan walau jari sudah diangkat
        for (index in latched) {
            val spec = controls.getOrNull(index) ?: continue
            pressed += index
            val startMs = latchStartMs[index] ?: nowMs
            val on = !spec.params.turbo || turboPhaseOn(nowMs - startMs, spec.params.turboHz)
            if (spec.kind.isSteerButton) {
                offerSteer(spec.kind.steerDirection, startMs, on)
            } else if (on) {
                addOutput(spec)
            }
        }

        mouse?.let {
            rightX = pick(rightX, it.outX)
            rightY = pick(rightY, it.outY)
        }

        // Tombol belok mengalahkan joystick / setir selama ditekan.
        if (steerDirection != 0 && steerOn) leftX = steerDirection.toFloat()

        if (tapPulseUntil != 0L && nowMs < tapPulseUntil) {
            buttons = buttons or ControllerButton.TOUCHPAD
        }

        for (pulse in comboPulses) {
            if (nowMs < pulse.untilMs) {
                buttons = buttons or pulse.mask
                if (pulse.l2) l2 = maxOf(l2, TRIGGER_MAX)
                if (pulse.r2) r2 = maxOf(r2, TRIGGER_MAX)
            }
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
            steerAngles = steerAngles,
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

        /** Turbo: setengah siklus ON lalu setengah siklus OFF; siklus pertama selalu mulai ON. */
        fun turboPhaseOn(elapsedMs: Long, hz: Int): Boolean {
            val halfPeriodMs = 500f / hz.coerceIn(1, 20)
            return (elapsedMs.coerceAtLeast(0L) / halfPeriodMs).toLong() % 2L == 0L
        }

        /** Radius pusat setir (x radius) yang tidak dipakai membaca sudut. */
        const val STEER_HUB_FRACTION = 0.15f

        // SWIPE
        const val SWIPE_MIN_DT_MS = 4f
        const val SWIPE_NOMINAL_DT_MS = 16f
        const val SWIPE_EPSILON = 1e-4f
        const val SWIPE_MAX_FLOOR = 0.6f

        // MOUSE_LIKE
        const val MOUSE_STEP_MS = 16L
        const val MOUSE_STALE_MS = 250L
        const val MOUSE_MAX_DT = 0.05f
        const val MOUSE_BASE_DRAIN = 1f
        const val MOUSE_EPSILON = 0.001f
        const val MOUSE_NOISE_SCALE = 0.02f
        const val MOUSE_REVERSE_MIN = 0.004f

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
