package com.dylan.remotepad.core.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 間距與尺寸（05 §6）。兩套主題共用，不隨主題變化。
 */
object RemotePadDimens {
    /** 基準格 */
    val base: Dp = 4.dp

    /** 頁面左右邊距：手機 */
    val pageHorizontal: Dp = 18.dp

    /** 頁面左右邊距：平板 */
    val pageHorizontalWide: Dp = 24.dp

    /** 區塊間距 */
    val sectionGap: Dp = 14.dp

    /** 分區標籤到內容 */
    val labelGap: Dp = 10.dp

    /** 卡片內距 */
    val cardPadding: Dp = 16.dp

    /** 大動作按鈕高 */
    val bigActionHeight: Dp = 92.dp

    /** 單行列高 */
    val rowHeight: Dp = 54.dp

    /** 雙行列高 */
    val rowHeightTwoLine: Dp = 64.dp

    /** 小按鈕高 */
    val smallButtonHeight: Dp = 34.dp

    /** 狀態 chip 高 */
    val chipHeight: Dp = 28.dp

    /** Pro 標籤高 */
    val tagHeight: Dp = 24.dp

    /** 最小點擊區 */
    val minTouch: Dp = 48.dp

    /** 列圖示 */
    val iconRow: Dp = 20.dp

    /** 卡片圖示 */
    val iconCard: Dp = 24.dp

    /** 大按鈕圖示 */
    val iconLarge: Dp = 34.dp

    /** 空狀態圖示 */
    val iconEmpty: Dp = 48.dp

    /** 手柄面鍵直徑下限 */
    val faceButton: Dp = 48.dp

    /** 手柄面鍵直徑上限（佈局編輯器） */
    val faceButtonMax: Dp = 96.dp

    /** 肩鍵尺寸 */
    val shoulderWidth: Dp = 96.dp
    val shoulderHeight: Dp = 34.dp

    /** 搖桿外環直徑 */
    val stickRing: Dp = 108.dp

    /** 搖桿頭直徑 */
    val stickKnob: Dp = 46.dp

    /** 方向鍵整體邊長 */
    val dpad: Dp = 132.dp

    /** 小長條鍵（Options／Share） */
    val smallPadWidth: Dp = 44.dp
    val smallPadHeight: Dp = 22.dp

    /** TV overscan 比例（5%） */
    const val tvOverscanFraction: Float = 0.05f
}
