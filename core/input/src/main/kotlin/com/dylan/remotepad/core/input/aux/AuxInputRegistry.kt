package com.dylan.remotepad.core.input.aux

import com.dylan.remotepad.core.input.gamepad.mergeWith
import com.dylan.remotepad.core.session.ControllerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** 輔助輸入來源為什麼被停掉。 */
enum class AuxStopReason { HUMAN, BACKGROUND, TIMEOUT, MANUAL }

/**
 * 一個會持續輸出 [ControllerState] 的輔助來源（巨集回放、代理、日後任何「替使用者按鍵」的東西）。
 *
 * 來源只負責輸出自己的狀態；什麼時候被停、被誰停由 [AuxInputRegistry] 決定，來源收到 [stop]
 * 後要把 [state] 放回 [ControllerState.Idle]。
 */
interface AuxInputSource {
    val state: StateFlow<ControllerState>
    fun stop(reason: AuxStopReason)
}

/**
 * 輔助輸入登錄表（docs/23/06 §3.8、§4.2）。
 *
 * 串流頁的合併鏈把 [state] 當成多一個來源 OR 進去，所以這裡的任何輸入都只會「疊加」在使用者
 * 正按著的鍵上，壓不掉也放不開使用者的手。公開建置裡只有語音指令會呼叫 [pulse]；
 * [register] 的來源只存在於內部的 lab 模組，但安全閘寫在這裡：
 *
 * - 使用者碰了畫面手柄或實體手柄 → [onHumanInput]：所有來源 [AuxInputSource.stop]（HUMAN），狀態清空；
 * - 離開串流頁或螢幕關閉 → [onBackground]；
 * - 來源登錄時給的 `maxDurationMs` 到了 → TIMEOUT。
 *
 * 120ms 的語音脈衝也走同一條路，不受安全閘影響（它自己就結束了）。
 */
@Singleton
class AuxInputRegistry @Inject constructor() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private val _state = MutableStateFlow(ControllerState.Idle)

    /** 所有輔助來源合成後的狀態；Idle 代表沒有任何輔助輸入。 */
    val state: StateFlow<ControllerState> = _state.asStateFlow()

    private val _outgoing = MutableSharedFlow<Pair<Long, ControllerState>>(
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 串流頁真正送往主機的每一份狀態（含使用者自己的輸入），給巨集錄製用；沒人收就不留。 */
    val outgoing: SharedFlow<Pair<Long, ControllerState>> = _outgoing

    private class Registration(
        val source: AuxInputSource,
        val collectJob: Job,
        val timeoutJob: Job?,
    ) {
        @Volatile var latest: ControllerState = ControllerState.Idle
    }

    private val registrations = mutableListOf<Registration>()
    private var pulseState: ControllerState = ControllerState.Idle
    private var pulseSerial = 0L

    /** 登錄一個持續來源；回傳的 handle 用來解除。 */
    fun register(source: AuxInputSource, maxDurationMs: Long? = null): AutoCloseable {
        lateinit var registration: Registration
        // LAZY：Default 上的協程可能在 registration 指派前就收到 StateFlow 的第一個值，
        // 讀 lateinit 直接崩（2026-10-13 真機，第四次啟動代理時遇到）。先建好、登錄完再 start。
        val collectJob = scope.launch(start = CoroutineStart.LAZY) {
            source.state.collect { s ->
                registration.latest = s
                recompute()
            }
        }
        val timeoutJob = maxDurationMs?.let { ms ->
            scope.launch(start = CoroutineStart.LAZY) {
                delay(ms)
                source.stop(AuxStopReason.TIMEOUT)
                unregister(registration)
            }
        }
        registration = Registration(source, collectJob, timeoutJob)
        synchronized(lock) { registrations.add(registration) }
        collectJob.start()
        timeoutJob?.start()
        return AutoCloseable { unregister(registration) }
    }

    private fun unregister(registration: Registration) {
        synchronized(lock) { registrations.remove(registration) }
        registration.collectJob.cancel()
        registration.timeoutJob?.cancel()
        recompute()
    }

    /** 按下 [buttons]（位元遮罩）[holdMs] 毫秒後放開。 */
    fun pulse(buttons: Int, holdMs: Long = DEFAULT_PULSE_MS) {
        val serial = synchronized(lock) {
            pulseState = ControllerState.Idle.copy(buttons = pulseState.buttons or buttons)
            ++pulseSerial
        }
        recompute()
        scope.launch {
            delay(holdMs)
            synchronized(lock) {
                pulseState = ControllerState.Idle.copy(buttons = pulseState.buttons and buttons.inv())
                if (serial == pulseSerial && pulseState.buttons == 0) pulseState = ControllerState.Idle
            }
            recompute()
        }
    }

    /** 使用者自己動了手：停掉所有持續來源。脈衝不受影響。 */
    fun onHumanInput() = stopAll(AuxStopReason.HUMAN)

    /** 串流頁離開前景或螢幕關閉。 */
    fun onBackground() = stopAll(AuxStopReason.BACKGROUND)

    /** 面板上的停止鍵。 */
    fun stopAll(reason: AuxStopReason = AuxStopReason.MANUAL) {
        val snapshot = synchronized(lock) { registrations.toList() }
        if (snapshot.isEmpty()) return
        snapshot.forEach { it.source.stop(reason) }
        snapshot.forEach { unregister(it) }
    }

    /** 串流頁每送一份狀態到主機就回報一次（巨集錄製的素材）。 */
    fun reportOutgoing(state: ControllerState, uptimeMs: Long) {
        if (_outgoing.subscriptionCount.value == 0) return
        _outgoing.tryEmit(uptimeMs to state)
    }

    val hasActiveSources: Boolean
        get() = synchronized(lock) { registrations.isNotEmpty() }

    private fun recompute() {
        val merged = synchronized(lock) {
            var m = pulseState
            for (r in registrations) m = m.mergeWith(r.latest)
            m
        }
        _state.value = merged
    }

    companion object {
        const val DEFAULT_PULSE_MS: Long = 120
    }
}
