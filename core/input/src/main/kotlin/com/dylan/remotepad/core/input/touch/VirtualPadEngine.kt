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
    val comboMinHoldMillis: Long = 150L,
    /** COMBO 2+ tombol: tombol pertama ditekan dulu, sisanya menyusul setelah jeda ini (ms), lalu ditahan bersama. */
    val comboStaggerMillis: Long = 40L,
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
        // Kombinasi yang baru ditekan: tombol susulannya harus keluar walau tidak ada event sentuh baru
        for (binding in bindings.values) {
            if (binding.inert || binding.detached) continue
            val spec = controls.getOrNull(binding.controlIndex) ?: continue
            if (spec.kind == PadControlKind.COMBO && nowMs - binding.downMs <= options.comboStaggerMillis + 100L) {
                changed = true
            }
        }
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
        flushSwitch
