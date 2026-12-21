package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.api.DegradeCause
import com.dylan.remotepad.core.live.api.DegradeStep
import com.dylan.remotepad.core.live.api.ThermalLevel

/**
 * 自適應碼率與降級階梯（docs/28 §8.2）。純狀態機：引擎每秒餵一次 [Input]，照 [Output] 去動編碼器、
 * 合成器與鏡頭，這裡不碰任何 Android 物件。
 *
 * 兩條線分開走：
 * - **網路**：看發送佇列。堆積就降碼率（每次 ×0.8，下限目標的 40%），到下限還堆就把幀率減半；
 *   連續 10 秒順暢才升回一格。起播時碼率先用目標的 70%，前 10 秒順暢才升到目標（docs/28 §7.3）。
 * - **發熱**：看系統熱狀態（API 29+），更舊的系統看編碼端幀率是不是長時間達不到目標。
 *   到 SEVERE（[ThermalLevel.HOT]）就依序：幀率減半 → 鏡頭 15 fps → 關鏡頭 → 關第二張畫布 →
 *   只提示過熱。回到 LIGHT 以下（[ThermalLevel.NORMAL]）並維持 60 秒才升回一階。
 *
 * 與 docs/28 §8.2 的差異：**直播中不降解析度**。改解析度要重建編碼器並重發 sequence header，
 * 很多平台的 ingest 看到中途換參數集會直接斷流，所以文件裡的「1080p30 → 720p30」那一階拿掉；
 * [DegradeStep.RESOLUTION_REDUCED] 只表示開播前自動選了比使用者設定低的檔位。
 */
internal class DegradeLadder(
    rampUp: Boolean,
    private val resolutionReduced: Boolean = false,
    private val config: Config = Config(),
) {

    data class Config(
        val congestedQueueMs: Int = 1_000,
        val smoothQueueMs: Int = 300,
        val dropFactor: Float = 0.8f,
        val floorRatio: Float = 0.4f,
        val raiseStep: Float = 0.1f,
        val rampStartRatio: Float = 0.7f,
        /** 連續順暢多久才升一格。 */
        val smoothHoldMs: Long = 10_000,
        /**
         * 兩次降碼率至少隔多久。編碼器改碼率是下一張就生效，但佇列要時間才消得下去；
         * 每秒都降會一路降到底才發現其實第一刀就夠了。
         */
        val dropSpacingMs: Long = 2_000,
        /** 到下限之後還持續堆積多久才把幀率減半。 */
        val floorFpsAfterMs: Long = 3_000,
        /** 熱降級兩階之間至少隔多久：熱狀態變化慢，降完要給機器一點時間冷下來。 */
        val thermalStepSpacingMs: Long = 30_000,
        /** 冷下來要維持多久才升回一階。 */
        val thermalRecoverMs: Long = 60_000,
        /** 沒有熱狀態 API 時：編碼幀率低於目標的這個比例算「跟不上」。 */
        val encoderLagRatio: Float = 0.8f,
        /** 跟不上要持續多久才當成過熱。 */
        val encoderLagMs: Long = 15_000,
    )

    data class Input(
        val nowMs: Long,
        /** 所有推流裡發送佇列最深的那一路；沒有推流為 0。 */
        val queuedMs: Int,
        /** 佇列最深那一路最近一秒實際送出的碼率；不知道為 null。 */
        val sentKbps: Int?,
        /** 主畫布的目標碼率（不含自適應），用來把 [sentKbps] 換成比例。 */
        val targetKbps: Int,
        /** 系統熱狀態；系統太舊沒有這個 API 為 null，改看 [encodedFps]。 */
        val thermal: ThermalLevel?,
        val encodedFps: Float,
        /** 主畫布現在設定的輸出幀率（已含減半）。 */
        val targetFps: Int,
        /** 使用者要鏡頭（不管現在有沒有因為降級關掉）。 */
        val cameraWanted: Boolean,
        val hasSecondCanvas: Boolean,
    )

    data class Output(
        /** 目前碼率佔目標的比例，各張畫布都乘這個數。 */
        val bitrateRatio: Float,
        val fpsHalved: Boolean,
        val cameraLowFps: Boolean,
        val cameraOff: Boolean,
        val secondCanvasOff: Boolean,
        val step: DegradeStep,
        val cause: DegradeCause,
    )

    private enum class Rung(val step: DegradeStep) {
        FPS_HALVED(DegradeStep.FPS_HALVED),
        CAMERA_SLOWED(DegradeStep.CAMERA_SLOWED),
        CAMERA_OFF(DegradeStep.CAMERA_OFF),
        SECOND_CANVAS_OFF(DegradeStep.SECOND_CANVAS_OFF),
        OVERHEATED(DegradeStep.OVERHEATED),
    }

    // ---- 網路 ----
    private var ratio = if (rampUp) config.rampStartRatio else 1f
    private var rampPending = rampUp
    private var smoothSinceMs: Long? = null
    private var lastDropMs: Long? = null
    private var floorSinceMs: Long? = null
    private var networkFpsHalved = false

    // ---- 發熱 ----
    private val applied = ArrayList<Rung>()
    private var thermalCause = DegradeCause.THERMAL
    private var lastThermalStepMs: Long? = null
    private var calmSinceMs: Long? = null
    private var lagSinceMs: Long? = null

    /** 往下降的次數（總結頁與 `live_end` 用）。 */
    var downgrades: Int = 0
        private set

    var output: Output = snapshot()
        private set

    fun tick(input: Input): Output {
        tickNetwork(input)
        tickThermal(input)
        output = snapshot()
        return output
    }

    private fun tickNetwork(input: Input) {
        val now = input.nowMs
        val queued = input.queuedMs
        when {
            queued > config.congestedQueueMs -> {
                smoothSinceMs = null
                // 起播爬升途中就塞住了：目標本來就太高，照一般規則往下降
                rampPending = false
                if (ratio > config.floorRatio + EPSILON) {
                    floorSinceMs = null
                    val last = lastDropMs
                    if (last == null || now - last >= config.dropSpacingMs) {
                        var next = ratio * config.dropFactor
                        // 塞住的那一路實際送得出去的量就是上行的上限，直接降到它的九成，少走幾刀
                        val sent = input.sentKbps
                        if (sent != null && sent > 0 && input.targetKbps > 0) {
                            next = minOf(next, sent * 0.9f / input.targetKbps)
                        }
                        ratio = next.coerceAtLeast(config.floorRatio)
                        lastDropMs = now
                        downgrades++
                    }
                } else {
                    val since = floorSinceMs ?: now.also { floorSinceMs = it }
                    if (!networkFpsHalved && now - since >= config.floorFpsAfterMs) {
                        networkFpsHalved = true
                        downgrades++
                    }
                }
            }

            queued < config.smoothQueueMs -> {
                floorSinceMs = null
                val since = smoothSinceMs ?: now.also { smoothSinceMs = it }
                if (now - since >= config.smoothHoldMs) {
                    // 升完一格重新計時：每一格都要再順暢 10 秒，避免一口氣升回去又塞住
                    smoothSinceMs = now
                    when {
                        rampPending -> {
                            ratio = 1f
                            rampPending = false
                        }
                        // 先把幀率還回去，再升碼率：幀率減半對觀眾最明顯
                        networkFpsHalved -> networkFpsHalved = false
                        ratio < 1f - EPSILON -> ratio = minOf(1f, ratio + config.raiseStep)
                        else -> ratio = 1f
                    }
                }
            }

            else -> {
                smoothSinceMs = null
                floorSinceMs = null
            }
        }
    }

    private fun tickThermal(input: Input) {
        val now = input.nowMs
        val thermal = input.thermal
        val pressure: Boolean
        val calm: Boolean
        if (thermal != null) {
            lagSinceMs = null
            pressure = thermal >= ThermalLevel.HOT
            calm = thermal <= ThermalLevel.NORMAL
        } else {
            val lagging = input.targetFps > 0 && input.encodedFps < input.targetFps * config.encoderLagRatio
            if (lagging) {
                val since = lagSinceMs ?: now.also { lagSinceMs = it }
                pressure = now - since >= config.encoderLagMs
            } else {
                lagSinceMs = null
                pressure = false
            }
            calm = !lagging
        }

        if (pressure) {
            calmSinceMs = null
            val last = lastThermalStepMs
            if (last == null || now - last >= config.thermalStepSpacingMs) {
                val next = nextRung(input)
                if (next != null) {
                    applied += next
                    thermalCause = if (thermal != null) DegradeCause.THERMAL else DegradeCause.ENCODER
                    lastThermalStepMs = now
                    downgrades++
                    // 沒有熱狀態時，降完幀率要重新累計「跟不上」，不然下一秒就接著降
                    lagSinceMs = null
                }
            }
            return
        }

        if (calm && applied.isNotEmpty()) {
            val since = calmSinceMs ?: now.also { calmSinceMs = it }
            if (now - since >= config.thermalRecoverMs) {
                applied.removeAt(applied.lastIndex)
                calmSinceMs = now
                // 升回之後要是馬上又熱，至少隔一個間隔才再降，避免來回跳
                lastThermalStepMs = now
            }
        } else if (!calm) {
            calmSinceMs = null
        }
    }

    private fun nextRung(input: Input): Rung? {
        val after = applied.lastOrNull()?.ordinal ?: -1
        return Rung.entries.firstOrNull { rung ->
            rung.ordinal > after && when (rung) {
                Rung.CAMERA_SLOWED, Rung.CAMERA_OFF -> input.cameraWanted
                Rung.SECOND_CANVAS_OFF -> input.hasSecondCanvas
                else -> true
            }
        }
    }

    private fun snapshot(): Output {
        val top = applied.lastOrNull()
        val (step, cause) = when {
            top != null -> top.step to thermalCause
            networkFpsHalved -> DegradeStep.FPS_HALVED to DegradeCause.NETWORK
            !rampPending && ratio < 1f - EPSILON -> DegradeStep.BITRATE_REDUCED to DegradeCause.NETWORK
            resolutionReduced -> DegradeStep.RESOLUTION_REDUCED to DegradeCause.NONE
            else -> DegradeStep.NONE to DegradeCause.NONE
        }
        return Output(
            bitrateRatio = ratio,
            fpsHalved = networkFpsHalved || Rung.FPS_HALVED in applied,
            cameraLowFps = Rung.CAMERA_SLOWED in applied,
            cameraOff = Rung.CAMERA_OFF in applied,
            secondCanvasOff = Rung.SECOND_CANVAS_OFF in applied,
            step = step,
            cause = cause,
        )
    }

    private companion object {
        const val EPSILON = 1e-3f
    }
}
