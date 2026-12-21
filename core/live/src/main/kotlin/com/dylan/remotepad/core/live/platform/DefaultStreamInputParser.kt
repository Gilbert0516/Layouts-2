package com.dylan.remotepad.core.live.platform

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import javax.inject.Inject

/**
 * 把使用者貼上、掃 QR、手打的字串拆成 ingest 位址與金鑰（docs/28 §4.2）。純 Kotlin，可測。
 *
 * 會遇到的樣子：
 * - 只有位址：`rtmp://live.twitch.tv/app`、`rtmps://live-api-s.facebook.com:443/rtmp/`
 * - 位址＋金鑰連成一條：`rtmp://a.rtmp.youtube.com/live2/abcd-efgh-ijkl-mnop-qrst`、
 *   B站 `rtmp://live-push.bilivideo.com/live-bvc/?streamname=live_1_2&key=…`（金鑰以 `?` 開頭）、
 *   虎牙 `rtmp://xx.direct.huya.com/huyalive/1234-abcd?seq=…`（金鑰帶 query）
 * - 位址和金鑰中間換行或空白，甚至前面帶「Server:」「Stream key:」這種從網頁整段複製來的標籤
 * - 只有金鑰：Twitch `live_…`、YouTube `xxxx-xxxx-xxxx-xxxx-xxxx`、Facebook `FB-…`、一般長亂數
 * - 掃碼連結（docs/33 §4.4）：電腦端小頁面的 `relaypad://live-key?s=…&k=…`、Larix Grove 的 `larix://set/v1?conn[][url]=…`，
 *   見 [deepLink]
 *
 * 拆「位址＋金鑰」的難處在多層 app（`rtmp://host/live/input` 的 `input` 是 app 不是金鑰），
 * 所以先比對平台目錄裡已知的 ingest 位址，比不到才用「最後一段像不像金鑰」來猜。
 *
 * 不做任何記錄：輸入裡就是金鑰（docs/28 §5.5）。
 */
class DefaultStreamInputParser internal constructor(
    private val knownIngests: () -> Collection<String>,
) : StreamInputParser {

    @Inject
    constructor(catalog: PlatformCatalog) : this({ catalog.entries.value.mapNotNull { it.ingestUrl } })

    override fun parse(raw: String): ParsedStreamInput {
        deepLink(raw)?.let { return it }
        return parsePlain(raw)
    }

    /** 一般的貼上內容（不含掃碼連結）。 */
    private fun parsePlain(raw: String): ParsedStreamInput {
        val tokens = tokenize(raw) ?: return NONE
        val urlIndex = tokens.indexOfFirst { schemeLength(it) > 0 }
        if (urlIndex < 0) {
            return ParsedStreamInput(url = null, streamKey = pickKey(tokens))
        }
        val urlToken = tokens[urlIndex]
        val split = splitUrl(urlToken) ?: return NONE
        val others = tokens.filterIndexed { i, t -> i != urlIndex && !t.contains("://") }
        val separateKey = pickKey(others)
        // 只有主機沒有 app 的位址連不上（RTMP connect 一定要帶 app），不當成位址交出去
        if (!split.hasApp) return ParsedStreamInput(url = null, streamKey = separateKey)
        // 另外貼了一把金鑰時，位址那一段就是完整的伺服器位址，不再從裡面拆金鑰
        if (separateKey != null) return ParsedStreamInput(url = split.whole, streamKey = separateKey)
        return ParsedStreamInput(url = split.server, streamKey = split.key)
    }

    /**
     * 保守：剪貼簿裡隨便一段話、一個網址都不該跳出「要不要用這個」。只認兩種：
     * 裡面有一條格式正確的 rtmp(s) 位址，或整段就是一個長得很像金鑰的字串。
     */
    override fun looksLikeStreamInput(raw: String): Boolean {
        if (raw.length > MAX_CLIPBOARD_LENGTH) return false
        // 掃碼連結格式明確，認得出來而且拆得出東西就算
        deepLink(raw)?.let { return it.url != null || it.streamKey != null }
        val tokens = tokenize(raw) ?: return false
        if (tokens.any { schemeLength(it) > 0 && splitUrl(it)?.hasApp == true }) return true
        if (tokens.size != 1) return false
        val only = tokens[0]
        return isKnownKey(only) || isStrictGenericKey(only)
    }

    // ---- 掃碼連結（docs/33 §4.4） ----

    /**
     * 認得出是掃碼連結就回解析結果，連結壞了回 [NONE]（不再當一般文字去猜）；不是掃碼連結回 null。
     *
     * - `relaypad://live-key?s=<伺服器位址>&k=<金鑰>`：電腦端小頁面產生的 QR。兩個值都是 percent-encoded，
     *   解開就直接用，不走猜測。`s` 可省略（只有金鑰）；`s` 有給但不是帶 app 的 rtmp(s) 位址，整條當無效。
     *   只有 `s` 沒有 `k` 時，`s` 是「位址＋金鑰」連成一條的完整推流位址，交給一般的拆分邏輯。
     * - `larix://set/v1?conn[][url]=<完整推流位址>`（相容 Larix Grove）：只取第一個 conn 的 url，
     *   交給一般的拆分邏輯（位址＋金鑰連成一條的那種）。參數名可能被編成 `conn%5B%5D%5Burl%5D`，先解碼再比對。
     *
     * `+` 照字面保留不當空白：QR 是我們自己用 percent-encoding 產生的，Larix 也一樣；金鑰裡的 `+` 不能被改掉。
     */
    private fun deepLink(raw: String): ParsedStreamInput? {
        if (raw.length > MAX_INPUT_LENGTH) return null
        val link = raw.replace(INVISIBLE, "").trim()
        val schemeEnd = link.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = link.substring(0, schemeEnd).lowercase()
        if (scheme != RELAYPAD_SCHEME && scheme != LARIX_SCHEME) return null
        // 掃出來的連結本身不會有空白；有的話是跟別的字黏在一起，當壞連結
        if (link.any { it.isWhitespace() }) return NONE
        val afterScheme = link.substring(schemeEnd + 3)
        val target = afterScheme.substringBefore('?').substringBefore('#').trimEnd('/').lowercase()
        val query = afterScheme.substringAfter('?', missingDelimiterValue = "").substringBefore('#')
        val params = queryParams(query)
        return when {
            scheme == RELAYPAD_SCHEME && target == RELAYPAD_KEY_TARGET -> relaypadKey(params)
            scheme == LARIX_SCHEME && target == LARIX_SET_TARGET -> larixSet(params)
            else -> NONE
        }
    }

    private fun relaypadKey(params: List<Pair<String, String>>): ParsedStreamInput {
        val keyRaw = params.firstOrNull { it.first == "k" }?.second
        val serverRaw = params.firstOrNull { it.first == "s" }?.second
        if (keyRaw == null) {
            // 只有 s：使用者在電腦端頁面把「位址＋金鑰」整串貼在伺服器欄，頁面原樣交過來，走一般的拆分
            val whole = serverRaw?.let { percentDecode(it) }?.trim() ?: return NONE
            if (schemeLength(whole) <= 0 || whole.any { it.isWhitespace() }) return NONE
            return parsePlain(whole)
        }
        val key = percentDecode(keyRaw)?.trim()
        if (key == null || !isDeepLinkKey(key)) return NONE
        if (serverRaw == null) return ParsedStreamInput(url = null, streamKey = key)
        val server = percentDecode(serverRaw)?.trim() ?: return NONE
        if (server.isEmpty()) return ParsedStreamInput(url = null, streamKey = key)
        if (server.any { it.isWhitespace() }) return NONE
        // splitUrl 不是 rtmp(s) 就回 null；s 就是伺服器位址，用整條（不從裡面拆金鑰）
        val split = splitUrl(server) ?: return NONE
        if (!split.hasApp) return NONE
        return ParsedStreamInput(url = split.whole, streamKey = key)
    }

    private fun larixSet(params: List<Pair<String, String>>): ParsedStreamInput {
        val raw = params.firstOrNull { it.first == LARIX_CONN_URL }?.second ?: return NONE
        val url = percentDecode(raw)?.trim() ?: return NONE
        // Larix 也能設 SRT 之類的連線，那些我們推不了
        if (schemeLength(url) <= 0 || url.any { it.isWhitespace() }) return NONE
        return parsePlain(url)
    }

    /** 金鑰原樣用，只擋明顯不對的：空的、太長、帶空白或控制字元。 */
    private fun isDeepLinkKey(key: String): Boolean =
        key.length in 1..MAX_KEY_LENGTH && key.none { it.isWhitespace() || it.isISOControl() }

    // ---- 位址 ----

    private class SplitUrl(
        /** 不含金鑰的伺服器位址，尾端斜線已去掉。 */
        val server: String,
        val key: String?,
        /** 整條原樣（scheme 轉小寫、尾端斜線去掉）。 */
        val whole: String,
        /** 有沒有 app 段（RTMP 沒有 app 連不上）。 */
        val hasApp: Boolean,
    )

    private fun splitUrl(token: String): SplitUrl? {
        val schemeLen = schemeLength(token)
        if (schemeLen <= 0) return null
        val scheme = token.substring(0, schemeLen).lowercase()
        val rest = token.substring(schemeLen + 3)
        val authority = rest.substringBefore('/')
        if (!isValidAuthority(authority)) return null
        val prefix = "$scheme://$authority"
        val path = rest.substringAfter('/', missingDelimiterValue = "")
        val whole = (prefix + if (path.isEmpty()) "" else "/$path").trimEnd('/')

        matchKnownIngest(scheme, authority, path)?.let { (server, key) ->
            return SplitUrl(server, key, whole, hasApp = true)
        }

        val segments = path.trimEnd('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return SplitUrl(prefix, null, prefix, hasApp = false)
        // 尾端斜線代表使用者貼的就是伺服器位址（Facebook、Kick、B站給的都帶斜線）
        if (path.endsWith('/')) return SplitUrl(whole, null, whole, hasApp = true)
        val last = segments.last()
        if (segments.size >= 2 && isKeySegment(last)) {
            val server = prefix + "/" + segments.dropLast(1).joinToString("/")
            return SplitUrl(server, last, whole, hasApp = true)
        }
        return SplitUrl(whole, null, whole, hasApp = true)
    }

    /** 比對目錄裡的 ingest 位址（scheme 與主機不分大小寫），比到最長的那一條。 */
    private fun matchKnownIngest(scheme: String, authority: String, path: String): Pair<String, String?>? {
        val candidate = "$scheme://${authority.lowercase()}/$path"
        var best: Pair<String, String?>? = null
        var bestLen = -1
        for (known in knownIngests()) {
            val norm = normalizeKnown(known) ?: continue
            if (!candidate.startsWith("$norm/")) continue
            if (norm.length <= bestLen) continue
            val remainder = candidate.substring(norm.length + 1).trim('/')
            // 保留使用者原本的主機大小寫，對 RTMP 沒差，但不要改使用者貼的東西
            val server = "$scheme://$authority" + norm.substring("$scheme://".length + authority.length)
            best = server to remainder.ifEmpty { null }
            bestLen = norm.length
        }
        return best
    }

    private fun normalizeKnown(url: String): String? {
        val len = schemeLength(url)
        if (len <= 0) return null
        val scheme = url.substring(0, len).lowercase()
        val rest = url.substring(len + 3)
        val authority = rest.substringBefore('/').lowercase()
        val path = rest.substringAfter('/', missingDelimiterValue = "").trimEnd('/')
        if (path.isEmpty()) return null
        return "$scheme://$authority/$path"
    }

    // ---- 金鑰 ----

    /**
     * 從一堆字裡挑金鑰：已知格式優先；否則只有一個像金鑰的字才算，
     * 有好幾個時取緊跟在含「key」字樣的標籤後面的那個，還是分不出來就放棄。
     */
    private fun pickKey(tokens: List<String>): String? {
        val candidates = tokens.filter { !it.contains("://") }
        candidates.firstOrNull(::isKnownKey)?.let { return it }
        val generic = candidates.filter(::isLenientGenericKey)
        if (generic.size == 1) return generic[0]
        if (generic.size > 1) {
            for (i in 1 until candidates.size) {
                if (candidates[i - 1].contains("key", ignoreCase = true) && candidates[i] in generic) return candidates[i]
            }
        }
        return null
    }

    /** 連在位址最後一段的東西像不像金鑰。常見的 app 名（live、live2、app、rtmp、input…）都短而且沒有數字。 */
    private fun isKeySegment(segment: String): Boolean =
        (segment.startsWith('?') && segment.length > 1) ||
            isKnownKey(segment) ||
            (segment.length >= 10 && segment.any(Char::isDigit)) ||
            segment.length >= 16

    private fun isKnownKey(token: String): Boolean = KNOWN_KEY_PATTERNS.any { it.matches(token) }

    /** 解析輸入框用：使用者是主動貼進來的，可以寬一點。 */
    private fun isLenientGenericKey(token: String): Boolean {
        if (token.length !in 8..MAX_KEY_LENGTH) return false
        if (!LENIENT_KEY_CHARS.matches(token)) return false
        if (DOMAIN_LIKE.matches(token)) return false
        val hasDigit = token.any(Char::isDigit)
        val hasLetter = token.any(Char::isLetter)
        val mixedCase = token.any(Char::isUpperCase) && token.any(Char::isLowerCase)
        return (hasDigit && hasLetter) || (token.length >= 20 && mixedCase)
    }

    /** 剪貼簿偵測用：夠長、字元集窄、字母數字都有一定數量，一般單字和電話號碼都過不了。 */
    private fun isStrictGenericKey(token: String): Boolean {
        if (token.length !in 20..128) return false
        if (!STRICT_KEY_CHARS.matches(token)) return false
        return token.count(Char::isDigit) >= 3 && token.count(Char::isLetter) >= 3
    }

    companion object {
        private val NONE = ParsedStreamInput(url = null, streamKey = null)

        private const val MAX_INPUT_LENGTH = 4096
        private const val MAX_CLIPBOARD_LENGTH = 2048
        private const val MAX_KEY_LENGTH = 512

        private const val RELAYPAD_SCHEME = "relaypad"
        private const val RELAYPAD_KEY_TARGET = "live-key"
        private const val LARIX_SCHEME = "larix"
        private const val LARIX_SET_TARGET = "set/v1"
        private const val LARIX_CONN_URL = "conn[][url]"

        /** 一條連結最多看這麼多個參數；長度上限已經擋在 [MAX_INPUT_LENGTH]，這裡只是不做白工。 */
        private const val MAX_QUERY_PARAMS = 64

        /**
         * 拆 query：參數名先 percent-decode（解不開的那個參數跳過），值留原樣，用到時才解（解不開就整條無效）。
         */
        private fun queryParams(query: String): List<Pair<String, String>> {
            if (query.isEmpty()) return emptyList()
            return query.split('&').asSequence()
                .filter { it.isNotEmpty() }
                .take(MAX_QUERY_PARAMS)
                .mapNotNull { part ->
                    val name = percentDecode(part.substringBefore('=')) ?: return@mapNotNull null
                    name to part.substringAfter('=', missingDelimiterValue = "")
                }
                .toList()
        }

        /**
         * RFC 3986 的 percent-decoding，解出來要是合法 UTF-8。`%` 後面不是兩位十六進位、或位元組不是合法 UTF-8 時回 null。
         * `+` 不轉空白（見 deepLink 的說明）。
         */
        private fun percentDecode(s: String): String? {
            if ('%' !in s) return s
            val bytes = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%') {
                    if (i + 2 >= s.length) return null
                    val hi = Character.digit(s[i + 1], 16)
                    val lo = Character.digit(s[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    bytes.write((hi shl 4) or lo)
                    i += 3
                } else {
                    // 沒編碼的非 ASCII 字元照 UTF-8 寫回；代理對要兩個 char 一起轉
                    val end = if (Character.isHighSurrogate(c) && i + 1 < s.length) i + 2 else i + 1
                    val chunk = s.substring(i, end).encodeToByteArray()
                    bytes.write(chunk, 0, chunk.size)
                    i = end
                }
            }
            return try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray()))
                    .toString()
            } catch (_: CharacterCodingException) {
                null
            }
        }

        private val KNOWN_KEY_PATTERNS = listOf(
            // Twitch：live_<數字>_<英數>
            Regex("^live_\\d+_[A-Za-z0-9]+$"),
            // YouTube：五組四碼小寫英數
            Regex("^[a-z0-9]{4}(-[a-z0-9]{4}){4}$"),
            // Facebook：FB-<數字>-<數字>-<英數>
            Regex("^FB-\\d+-\\d+-[A-Za-z0-9_-]+$"),
            // Kick（Amazon IVS）：sk_<區域>_<英數>
            Regex("^sk_[a-z]{2}-[a-z]+-\\d_[A-Za-z0-9]+$"),
            // Restream：re_<數字>_<英數>
            Regex("^re_\\d+_[A-Za-z0-9]+$"),
            // B站：?streamname=…&key=…
            Regex("^\\?streamname=[^&\\s]+&key=\\S+$"),
            // 大陸平台常見的「代碼?參數=…」（虎牙、斗鱼）。代碼要夠長又帶數字，`watch?v=…` 這種才不會中
            Regex("^(?=[^?]*\\d)[A-Za-z0-9_-]{6,}\\?[A-Za-z0-9_]+=\\S+$"),
        )

        private val LENIENT_KEY_CHARS = Regex("^[A-Za-z0-9_\\-.=?&%+:~]+$")
        private val STRICT_KEY_CHARS = Regex("^[A-Za-z0-9_-]+$")

        /** `www.example123.com` 這種是網域不是金鑰。 */
        private val DOMAIN_LIKE = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

        private val AUTHORITY = Regex("^[A-Za-z0-9.-]+(:\\d{1,5})?$|^\\[[0-9A-Fa-f:.]+](:\\d{1,5})?$")

        // 從網頁或聊天軟體複製來的字串常夾著這些看不見的字元
        private val INVISIBLE = Regex("[\\u200B-\\u200D\\u2060\\uFEFF]")
        private val WIDE_SPACES = Regex("[\\u00A0\\u2007\\u202F\\u3000]")
        private val WHITESPACE = Regex("\\s+")

        private const val LEADING_JUNK = "\"'“‘「『(<[{"
        private const val TRAILING_JUNK = "\"'”’」』)>]},;。，"

        /** 切成字並去掉包在外面的引號、括號與句尾標點；太長或全空回 null。 */
        private fun tokenize(raw: String): List<String>? {
            if (raw.length > MAX_INPUT_LENGTH) return null
            val cleaned = raw.replace(INVISIBLE, "").replace(WIDE_SPACES, " ").trim()
            if (cleaned.isEmpty()) return null
            val tokens = cleaned.split(WHITESPACE)
                .map(::unwrap)
                .map(::cutLabelBeforeScheme)
                .filter { it.isNotEmpty() }
            return tokens.ifEmpty { null }
        }

        private fun unwrap(token: String): String {
            var t = token.trimStart { it in LEADING_JUNK }.trimEnd { it in TRAILING_JUNK }
            // 句點只在位址尾端去掉（「…/app.」），金鑰中間的點留著
            if (t.contains("://")) t = t.trimEnd('.')
            return t
        }

        /** `Server:rtmp://…` 這種標籤黏著位址的，從 scheme 開始切。 */
        private fun cutLabelBeforeScheme(token: String): String {
            val lower = token.lowercase()
            val i = listOf(lower.indexOf("rtmps://"), lower.indexOf("rtmp://")).filter { it > 0 }.minOrNull()
            return if (i != null) token.substring(i) else token
        }

        /** `rtmp://` 回 4、`rtmps://` 回 5，其他回 0。 */
        private fun schemeLength(token: String): Int = when {
            token.startsWith("rtmps://", ignoreCase = true) -> 5
            token.startsWith("rtmp://", ignoreCase = true) -> 4
            else -> 0
        }

        private fun isValidAuthority(authority: String): Boolean {
            if (authority.isEmpty() || !AUTHORITY.matches(authority)) return false
            val port = authority.substringAfterLast(':', "").takeIf { !authority.endsWith("]") && authority.contains(':') }
            return port == null || (port.toIntOrNull() ?: 0) in 1..65535
        }
    }
}
