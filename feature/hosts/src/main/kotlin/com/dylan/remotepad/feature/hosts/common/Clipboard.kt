package com.dylan.remotepad.feature.hosts.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/**
 * 寫一段純文字進剪貼簿；寫不進去回 false。
 *
 * 帳號頁的「複製 Account ID」要用（TV 帳號步照著抄，docs/11 D3）。
 */
internal fun writeClipboard(context: Context, label: String, text: String): Boolean =
    runCatching {
        val manager = context.getSystemService(ClipboardManager::class.java)
            ?: return@runCatching false
        manager.setPrimaryClip(ClipData.newPlainText(label, text))
        true
    }.getOrDefault(false)

/**
 * 系統會不會自己彈「已複製」提示。
 *
 * Android 13 起系統一律會彈；呼叫端只在更舊的版本補自己的提示，否則兩個一起出現。
 */
internal val systemShowsCopyConfirmation: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/**
 * 讀一次剪貼簿的純文字內容；讀不到或是空字串一律回 null。
 *
 * 帳號步的授權網址（二-1）與配對步的配對碼（二-9）都要用，所以放在共用層。
 * 呼叫端要自己節制次數：Android 12 之後每讀一次系統就彈一次「已貼上」提示，
 * 每次回到 app 都讀會變成噪音。
 */
internal fun readClipboard(context: Context): String? {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
}
