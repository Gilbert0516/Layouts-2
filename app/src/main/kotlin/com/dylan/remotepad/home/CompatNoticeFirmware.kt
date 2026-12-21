package com.dylan.remotepad.home

/**
 * 相容性公告的韌體範圍比對（04 §4.6 `compat_notice` 的 `firmware` 欄位）。
 *
 * `compat_notice` 的 JSON 格式：
 * ```
 * {
 *   "level": "warning",                 // 保留欄位，目前橫幅只有一種樣式
 *   "title": "PS5 9.00 韌體",
 *   "body": "更新後串流可能無法連線，修正版準備中。",
 *   "firmware": "ps5:9.00-9.05, ps4:11"  // 可省略；也接受字串陣列
 * }
 * ```
 *
 * `firmware` 是逗號分隔的若干條件，任一條命中就算這台主機受影響：
 *  - 可選前綴 `ps4:`／`ps5:` 限定主機世代（兩代的版本號會重疊，不分開會誤中）；
 *  - 單一版本是**前綴**：`9` 代表 9.xx 全部、`9.05` 代表 9.05 的所有子版本；
 *  - `A-B` 是含頭含尾的區間，下界補 0、上界補 9；
 *  - 版本寫成「主.次」兩段（次版本是兩位數的數值，`9.5` 等同 `9.05`），
 *    也可以直接貼探索回應裡的純數字 system-version（例如 `09050001`，不足 8 位視為前綴）。
 *
 * 比對對象是已配對主機記錄的 system-version：8 位數字，前兩位主版本、接兩位次版本
 * （例如 `07020001` 是 7.02）。
 *
 * 顯示規則：`firmware` 沒寫或一條都解析不出來 → 照常顯示；沒有任何已配對主機 → 照常顯示
 * （還沒配對的人正是要先看到「這版韌體有問題」的人）；有主機時只要一台可能受影響就顯示。
 * 版本未知（空字串、非數字）的主機當作可能受影響：公告是警示，寧可多講一次也不要漏講。
 */
internal data class ConsoleFirmware(val isPs5: Boolean, val systemVersion: String)

internal fun compatNoticeApplies(firmware: String?, consoles: List<ConsoleFirmware>): Boolean {
    val ranges = parseFirmwareRanges(firmware.orEmpty())
    if (ranges.isEmpty() || consoles.isEmpty()) return true
    return consoles.any { console ->
        val version = normalizeSystemVersion(console.systemVersion) ?: return@any true
        ranges.any { it.matches(console.isPs5, version) }
    }
}

/** 一條韌體條件：[ps5] 為 null 代表不分世代；上下界都是 8 位數字換成的數值。 */
internal data class FirmwareRange(val ps5: Boolean?, val low: Long, val high: Long) {
    fun matches(isPs5: Boolean, version: Long): Boolean =
        (ps5 == null || ps5 == isPs5) && version in low..high
}

internal fun parseFirmwareRanges(spec: String): List<FirmwareRange> =
    spec.split(',').mapNotNull { parseFirmwareToken(it.trim()) }

private fun parseFirmwareToken(token: String): FirmwareRange? {
    if (token.isEmpty()) return null
    val lower = token.lowercase()
    val (ps5, body) = when {
        lower.startsWith("ps5:") -> true to token.substring(4).trim()
        lower.startsWith("ps4:") -> false to token.substring(4).trim()
        else -> null to token
    }
    val parts = body.split('-').map { it.trim() }
    return when (parts.size) {
        1 -> {
            val digits = versionDigits(parts[0]) ?: return null
            FirmwareRange(ps5, pad(digits, '0'), pad(digits, '9'))
        }
        2 -> {
            val low = versionDigits(parts[0]) ?: return null
            val high = versionDigits(parts[1]) ?: return null
            val lo = pad(low, '0')
            val hi = pad(high, '9')
            if (lo > hi) null else FirmwareRange(ps5, lo, hi)
        }
        else -> null
    }
}

/** 「主.次」或純數字轉成 8 位 system-version 的前綴；格式不對回 null。 */
private fun versionDigits(text: String): String? {
    if (text.isEmpty()) return null
    if (text.contains('.')) {
        val pieces = text.split('.')
        if (pieces.size != 2) return null
        val major = pieces[0].toIntOrNull() ?: return null
        val minor = pieces[1].toIntOrNull() ?: return null
        if (major !in 0..99 || minor !in 0..99) return null
        // 不用 String.format：阿拉伯語等地區設定會格式化成非 ASCII 數字，轉 Long 就炸
        return major.toString().padStart(2, '0') + minor.toString().padStart(2, '0')
    }
    if (text.length > 8 || !text.all(Char::isDigit)) return null
    // 純數字：一到兩位視為主版本（`9` → 09），其餘照原樣當前綴
    return if (text.length <= 2) text.padStart(2, '0') else text
}

private fun pad(prefix: String, fill: Char): Long = prefix.padEnd(8, fill).toLong()

/** 主機記錄的 system-version 轉數值；不足 8 位左補 0（探索回應偶有省略前導 0），非數字回 null。 */
internal fun normalizeSystemVersion(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty() || text.length > 8 || !text.all(Char::isDigit)) return null
    return text.padStart(8, '0').toLong()
}
