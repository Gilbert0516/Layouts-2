package com.dylan.remotepad.core.live.platform

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.net.URI

/**
 * 平台目錄的解析與消毒（docs/28 §6.3），純 Kotlin，JVM 單測直接跑。
 *
 * 內建目錄（assets）與 Remote Config 下發的目錄走同一條解析；遠端那份多一道白名單：
 * Remote Config 是我們自己的後台，但後台帳號被盜或手滑填錯時，目錄不能變成「讓使用者點進任意網站」
 * 或「顯示任意字串資源」的入口。
 */
internal object PlatformCatalogCodec {

    const val CUSTOM_ID = "custom"

    // 遠端版本多了本機不認得的欄位照收；多了不認得的列舉值（例如之後加新 tier）時，
    // 只有那一筆解析失敗（見 decode 的逐筆解析），整份不受影響。
    // 有預設值的欄位（keyAccess、preferredOrientation 這類）遇到不認得的值或 null 時退回預設值，不丟掉整筆
    // （docs/33 §4.2：之後加新的 KeyAccess，舊版 app 只是不顯示那一項）；tier 沒有預設值，照舊整筆丟掉
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /** id 也是埋點的值與字串 key 的後綴，限制成小寫英數加底線，免得遠端塞進奇怪的東西。 */
    private val ID_PATTERN = Regex("^[a-z0-9_]{1,32}$")

    /** 字串資源名只能指向本目錄的 key，不讓遠端拿 `getIdentifier` 去撈別的字串。 */
    private val RES_KEY_PATTERN = Regex("^live_platform_[a-z0-9_]{1,64}$")

    private const val MAX_GUIDE_STEPS = 8
    private const val MAX_NAME_LENGTH = 40
    private const val MAX_FALLBACK_LENGTH = 300
    private const val MAX_KEY_VALID_MINUTES = 1440

    /**
     * 逐筆解析。頂層不是陣列、或整份字串不是 JSON 時回 null；單筆壞掉只丟那一筆。
     */
    fun decode(text: String): List<PlatformEntry>? {
        val root: JsonElement = try {
            json.parseToJsonElement(text)
        } catch (_: Exception) {
            return null
        }
        val array = root as? JsonArray ?: return null
        return array.mapNotNull { element ->
            try {
                json.decodeFromJsonElement(PlatformEntry.serializer(), element)
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * 內建與遠端共用的整理：丟掉 id 不合格或重複的（留第一筆）、ingest 位址不是 rtmp(s) 的清成 null、
     * 數字夾到合理範圍，最後依 [PlatformEntry.order] 再依名稱排序。
     */
    fun normalize(entries: List<PlatformEntry>): List<PlatformEntry> {
        val seen = HashSet<String>()
        return entries.asSequence()
            .filter { ID_PATTERN.matches(it.id) && seen.add(it.id) }
            .map { e ->
                e.copy(
                    name = e.name.trim().take(MAX_NAME_LENGTH).ifEmpty { e.id },
                    ingestUrl = e.ingestUrl?.trim()?.takeIf(::isRtmpUrl),
                    fallbackNote = e.fallbackNote?.trim()?.take(MAX_FALLBACK_LENGTH)?.ifEmpty { null },
                    maxBitrateKbps = e.maxBitrateKbps.coerceIn(500, 100_000),
                    maxShortSide = e.maxShortSide.coerceIn(360, 2160),
                    maxFps = e.maxFps.coerceIn(15, 60),
                    // 時限不合理（0、負數、超過一天）就當沒有已知時限，不夾成邊界值：夾成 1 分鐘會讓畫面一直催
                    keyValidMinutes = e.keyValidMinutes?.takeIf { it in 1..MAX_KEY_VALID_MINUTES },
                )
            }
            .sortedWith(compareBy<PlatformEntry> { it.order }.thenBy { it.name })
            .toList()
    }

    /** 內建目錄裡 [PlatformEntry.keyPageUrl] 出現過的主機（小寫），就是遠端目錄的白名單。 */
    fun allowedHosts(builtin: List<PlatformEntry>): Set<String> =
        builtin.mapNotNullTo(HashSet()) { e -> e.keyPageUrl?.let(::httpsHost) }

    /** 內建目錄裡 [PlatformEntry.ingestUrl] 出現過的主機（小寫），遠端目錄的 ingest 位址只能指向這些主機。 */
    fun allowedIngestHosts(builtin: List<PlatformEntry>): Set<String> =
        builtin.mapNotNullTo(HashSet()) { e -> e.ingestUrl?.let(::rtmpHost) }

    /**
     * 遠端目錄的消毒（docs/28 §6.3「網址只能是白名單網域的教學連結」）：
     * - `keyPageUrl` 必須是 https、沒有帳密、沒有自訂埠、主機在 [allowedHosts]；不合就清成 null
     * - `ingestUrl` 的主機必須在 [allowedIngestHosts]（內建目錄出現過的 ingest 主機）；不合就清成 null
     *   並讓使用者自己貼。後台被盜時最直接的攻擊就是把預填位址換成自己的伺服器，使用者貼上的金鑰
     *   會原封不動送過去——這比點進怪網站嚴重得多，所以只認內建版本裡看過的主機，連子網域都不放寬
     * - `requirementKey`／`guideStepKeys` 只能是 `live_platform_*`，步驟數上限 [MAX_GUIDE_STEPS]
     */
    fun sanitizeRemote(
        entries: List<PlatformEntry>,
        allowedHosts: Set<String>,
        allowedIngestHosts: Set<String> = emptySet(),
    ): List<PlatformEntry> =
        entries.map { e ->
            val ingest = e.ingestUrl?.takeIf { url -> rtmpHost(url)?.let { it in allowedIngestHosts } == true }
            e.copy(
                keyPageUrl = e.keyPageUrl?.takeIf { url -> httpsHost(url)?.let { it in allowedHosts } == true },
                ingestUrl = ingest,
                // 預填位址被清掉時一定要讓人改，否則「不可編輯＋沒有位址」就開不了播
                ingestEditable = e.ingestEditable || ingest == null,
                requirementKey = e.requirementKey?.takeIf { RES_KEY_PATTERN.matches(it) },
                guideStepKeys = e.guideStepKeys.filter { RES_KEY_PATTERN.matches(it) }.take(MAX_GUIDE_STEPS),
            )
        }

    /**
     * 決定生效的目錄：[remoteText] 空白、解析失敗、或消毒後一筆都不剩就用 [builtin]。
     * 遠端目錄漏了 `custom` 時把內建那筆補回去：精靈最後一格「其他（貼位址）」不能消失。
     */
    fun resolve(builtin: List<PlatformEntry>, remoteText: String?): List<PlatformEntry> {
        if (remoteText.isNullOrBlank()) return builtin
        val decoded = decode(remoteText) ?: return builtin
        val remote = normalize(sanitizeRemote(decoded, allowedHosts(builtin), allowedIngestHosts(builtin)))
        if (remote.isEmpty()) return builtin
        if (remote.any { it.id == CUSTOM_ID }) return remote
        val custom = builtin.firstOrNull { it.id == CUSTOM_ID } ?: return remote
        return normalize(remote + custom)
    }

    /** 內建目錄讀不到時的最小目錄：至少還能自訂位址開播。 */
    fun minimal(): List<PlatformEntry> = listOf(
        PlatformEntry(
            id = CUSTOM_ID,
            name = "Custom RTMP",
            tier = PlatformTier.CUSTOM,
            guideStepKeys = listOf("live_platform_guide_custom_1", "live_platform_guide_custom_2", "live_platform_guide_custom_3"),
            maxBitrateKbps = 20_000,
            order = 999,
        ),
    )

    fun isRtmpUrl(url: String): Boolean {
        val lower = url.lowercase()
        val rest = when {
            lower.startsWith("rtmp://") -> url.substring(7)
            lower.startsWith("rtmps://") -> url.substring(8)
            else -> return false
        }
        val authority = rest.substringBefore('/')
        return authority.isNotEmpty() && rest.none { it.isWhitespace() }
    }

    /**
     * rtmp／rtmps 位址的小寫主機；格式不對或帶帳密（`rtmp://good.com@evil.com/app`）回 null。
     * 埠不限制：平台本來就有 1935、443、8080 各種埠，主機對了埠錯也只是連不上，金鑰不會外流。
     */
    fun rtmpHost(url: String): String? {
        val trimmed = url.trim()
        if (!isRtmpUrl(trimmed)) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        if (uri.rawUserInfo != null) return null
        return uri.host?.lowercase()?.takeIf { it.isNotEmpty() }
    }

    /** https 且沒有帳密與自訂埠時回小寫主機，否則 null。`https://good.com@evil.com` 這種一律不算。 */
    fun httpsHost(url: String): String? {
        val uri = try {
            URI(url.trim())
        } catch (_: Exception) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        return uri.host?.lowercase()?.takeIf { it.isNotEmpty() }
    }
}
