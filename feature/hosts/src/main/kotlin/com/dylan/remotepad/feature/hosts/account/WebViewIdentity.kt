package com.dylan.remotepad.feature.hosts.account

/**
 * 內嵌登入頁的身分字串（docs/16 §2.3 第 2 條）。
 *
 * 純函式擺這裡是為了單測：UA 的組法錯一個字就整頁白屏，而白屏在實機上看不出原因。
 */

/** `Not_A Brand` 在 Client Hints 裡的版本；Chromium 自己也是寫死一個假值。 */
internal const val NOT_A_BRAND_VERSION: Int = 24

/** 拿不到 WebView 版本時用的 Chrome 主版號（docs/16 §2.3）。 */
internal const val FALLBACK_CHROME_MAJOR: Int = 124

/**
 * 組一條「看起來就是 Chrome Mobile」的 User-Agent。
 *
 * 原本的做法是拿 WebView 預設 UA 去掉 `; wv`，但 WebView 身分有**兩個**標記：`; wv` 和
 * `Version/4.0`（Google 自家的 OAuth 就是靠後者擋 WebView 的）。只去一個等於沒去，
 * 所以這裡不做字串替換，整條重組——少一個標記、多一個標記都可能讓登入頁改回不支援的分支。
 *
 * `AppleWebKit/537.36 (KHTML, like Gecko)` 與 `Mobile Safari/537.36` 是 Chromium 寫死的，
 * 不隨版本變；次版號一律 `0.0.0`，Chrome 自己從 M107 起就只露主版號。
 *
 * @param androidRelease `Build.VERSION.RELEASE`，例如 `15`。
 * @param model `Build.MODEL`，例如 `Pixel 8`。
 * @param chromeMajor WebView 套件的主版號；取不到傳 [FALLBACK_CHROME_MAJOR]。
 */
internal fun buildChromeMobileUa(
    androidRelease: String,
    model: String,
    chromeMajor: Int,
): String {
    // 空字串會讓括號裡變成 "Linux; Android ; " 這種明顯不對的形狀，反而更容易被擋
    val release = androidRelease.trim().ifBlank { "10" }
    val device = model.trim().ifBlank { "K" }
    val major = if (chromeMajor > 0) chromeMajor else FALLBACK_CHROME_MAJOR
    return "Mozilla/5.0 (Linux; Android $release; $device) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/$major.0.0.0 Mobile Safari/537.36"
}

/**
 * 從 WebView 套件的 versionName 取主版號（例如 `130.0.6723.107` → `130`）。
 *
 * 取不到（沒裝 WebView 套件、或版本字串不是數字開頭）回 [FALLBACK_CHROME_MAJOR]：
 * UA 少一條總比擋在白屏好。
 */
internal fun chromeMajorOf(versionName: String?): Int =
    versionName?.substringBefore('.')?.toIntOrNull()?.takeIf { it > 0 } ?: FALLBACK_CHROME_MAJOR
