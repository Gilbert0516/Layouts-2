package com.dylan.remotepad.core.input.gamepad

import com.dylan.remotepad.core.session.ControllerState
import kotlin.math.abs

/**
 * 合併兩個輸入來源的狀態（虛擬手柄 + 實體手柄，或兩支實體手柄）：
 * 按鍵取聯集、扳機取大、搖桿取幅度大的、觸控板與感測器以第一個為主。
 */
fun ControllerState.mergeWith(other: ControllerState): ControllerState = ControllerState(
    buttons = buttons or other.buttons,
    l2 = maxOf(l2, other.l2),
    r2 = maxOf(r2, other.r2),
    leftX = pick(leftX, other.leftX),
    leftY = pick(leftY, other.leftY),
    rightX = pick(rightX, other.rightX),
    rightY = pick(rightY, other.rightY),
    touches = if (touches.isNotEmpty()) touches else other.touches,
    motion = motion ?: other.motion,
)

private fun pick(a: Int, b: Int): Int = if (abs(b) > abs(a)) b else a
