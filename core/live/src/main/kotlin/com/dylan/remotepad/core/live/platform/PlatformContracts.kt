package com.dylan.remotepad.core.live.platform

import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.output.StreamEndpoint
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * 平台接入的契約（docs/28 §6）：平台目錄、使用者存下來的目的地、金鑰保管。
 * 一鍵登入與聊天室的介面在同套件的 `AuthContracts.kt`、`ChatContracts.kt`（L6、L7）。
 */

/** 平台在目錄裡的層級（docs/28 §6.1）。 */
@Serializable
enum class PlatformTier {
    /** 一鍵登入：授權後自動取位址與金鑰。 */
    ONE_CLICK,

    /** 模板：預填位址，使用者照教程貼金鑰。 */
    TEMPLATE,

    /** 轉推服務（Restream 這類）：一把金鑰換很多平台。 */
    RELAY,

    /** 自訂位址。 */
    CUSTOM,
}

/**
 * 金鑰在哪裡拿得到（docs/33 §4.2）。畫面依它決定要不要提示「用電腦拿、掃碼傳過來」。
 *
 * 遠端目錄帶了本機不認得的值時退回預設的 [UNKNOWN]（`PlatformCatalogCodec` 開了 coerceInputValues），
 * 不會像 [PlatformTier] 那樣讓整筆解析失敗：之後新增列舉值，舊版 app 只是不顯示這一項。
 */
@Serializable
enum class KeyAccess {
    /** 沒核實過，畫面不顯示這一項。 */
    UNKNOWN,

    /** 平台自己的 app 裡就有（Telegram）。 */
    APP,

    /** 平台 app 裡沒有，要用瀏覽器開網頁；手機上版面不對就切電腦版網站。 */
    BROWSER,

    /** 金鑰頁是給電腦用的，建議在電腦上拿、用掃碼傳到手機。 */
    COMPUTER,
}

/**
 * 目錄裡的一個平台（docs/28 §6.3）。內建一份在 assets，Remote Config 可以下發新版覆蓋。
 *
 * 名稱不走字串資源（平台名是專有名詞，各語言都一樣）；說明與教程步驟走字串資源，
 * 目錄裡放的是 key 名稱。遠端新增的平台若帶了本機沒有的 key，畫面退回 [fallbackNote]。
 */
@Serializable
data class PlatformEntry(
    /** 穩定代號，例如 `twitch`、`youtube`、`tiktok`、`custom`。也是埋點的值。 */
    val id: String,
    val name: String,
    val tier: PlatformTier,
    /** 預填的 ingest 位址；null 表示使用者要自己貼（每個帳號不同，或是自訂）。 */
    val ingestUrl: String? = null,
    /** 這個平台的位址因人而異，就算有 [ingestUrl] 也讓使用者改。 */
    val ingestEditable: Boolean = true,
    /** 「去哪裡拿金鑰」的官方頁面，只能是白名單網域（docs/28 §6.3）。 */
    val keyPageUrl: String? = null,
    /** 資格門檻說明的字串資源名，例如 `live_platform_req_tiktok`；沒有門檻為 null。 */
    val requirementKey: String? = null,
    /** 教程步驟的字串資源名，依序顯示。 */
    val guideStepKeys: List<String> = emptyList(),
    /** 沒有對應字串資源時顯示的英文說明（遠端新增的平台用）。 */
    val fallbackNote: String? = null,
    val maxBitrateKbps: Int = 6000,
    val maxShortSide: Int = 1080,
    val maxFps: Int = 60,
    /** 原生直式的平台（TikTok、抖音），選它時預設用直式畫布。 */
    val preferredOrientation: LiveOrientation = LiveOrientation.LANDSCAPE,
    /** 只收 RTMPS。 */
    val tlsOnly: Boolean = false,
    /**
     * 金鑰每一場都會換（TikTok、Instagram、B站、斗鱼）：存下來的目的地不能直接拿上次的金鑰開播，
     * 一鍵確認框與面板的開播前都要先請使用者貼這一場的新金鑰。
     */
    val keyChangesEachStream: Boolean = false,
    /**
     * 每場換金鑰的平台，金鑰拿到後多久內要開始推（分鐘）：斗鱼約 5 分鐘、視頻號 2 小時（docs/33 §4.2）。
     * 畫面拿來提醒「拿到就馬上開」；null 表示沒有已知的時限。[PlatformCatalogCodec.normalize] 夾在 1 到 1440，超出清成 null。
     */
    val keyValidMinutes: Int? = null,
    /**
     * 平台預設每場換金鑰，但有「固定金鑰」開關（Facebook 的 persistent stream key、Rumble 的 static stream key）。
     * 畫面可以提示使用者去開，開了之後就不用每場重貼（docs/33 §4.2）。
     */
    val persistentKeyOptIn: Boolean = false,
    /** 金鑰在哪裡拿得到（docs/33 §4.2）；舊的遠端目錄沒有這個欄位時是 [KeyAccess.UNKNOWN]。 */
    val keyAccess: KeyAccess = KeyAccess.UNKNOWN,
    /** 最後一次人工核實的日期（ISO），畫面不顯示，維護用。 */
    val verifiedOn: String? = null,
    /** 排序，小的在前。 */
    val order: Int = 100,
)

interface PlatformCatalog {

    /** 目前生效的目錄（內建，或被遠端覆蓋後的），已排序。 */
    val entries: StateFlow<List<PlatformEntry>>

    fun byId(id: String): PlatformEntry?

    /**
     * 重讀遠端目錄（Remote Config 沒有變更通知，值是 app 啟動後才 fetch 到的）。
     * 開播精靈打開時呼叫；值沒變時 [entries] 不會發新值。
     */
    fun refresh()
}

/**
 * 使用者存下來的一個推流目的地。金鑰不在這裡，在 [DestinationStore] 背後的保管庫。
 */
@Serializable
data class LiveDestination(
    val id: String,
    val platformId: String,
    /** 顯示用的名稱：一鍵平台是頻道名，其餘預設是平台名，使用者可改。 */
    val label: String,
    /** ingest 位址（不含金鑰）。一鍵平台每次開播前會重新取，這裡是上次的值。 */
    val url: String,
    val orientation: LiveOrientation = LiveOrientation.LANDSCAPE,
    /** 一鍵平台綁定的帳號代號（對應 `PlatformAccountStore`）；模板與自訂為 null。 */
    val accountId: String? = null,
    val createdAtMs: Long = 0,
)

/**
 * 目的地與金鑰的保管（docs/28 §5.5、§7.9）。
 *
 * 金鑰用 Android Keystore 的金鑰加密後存本機，不進備份、不進 log、不進診斷包。
 */
interface DestinationStore {

    val destinations: StateFlow<List<LiveDestination>>

    /**
     * 新增或更新。[streamKey] 為 null 表示不動既有的金鑰。
     * @return 存下來的那一筆（新增時補上 id）
     */
    suspend fun save(destination: LiveDestination, streamKey: String?): LiveDestination

    suspend fun delete(id: String)

    /** 有沒有存金鑰（畫面顯示「已設定」用，不回傳金鑰本身）。 */
    suspend fun hasKey(id: String): Boolean

    /** 組出推流用的位址與金鑰；目的地不存在或沒有金鑰回 null。只給引擎用。 */
    suspend fun endpoint(id: String): StreamEndpoint?

    /**
     * 讀一筆目的地（不含金鑰）。跟 [destinations] 不同的是會等存檔讀出來：app 剛啟動時 [destinations] 可能還是空清單。
     * 預設實作只看 [destinations]，[KeystoreDestinationStore] 直接讀檔。
     */
    suspend fun find(id: String): LiveDestination? = destinations.value.firstOrNull { it.id == id }
}

/** 開播前連線探測的結果（docs/33 §4.5）。 */
enum class ProbeOutcome {
    /** 連得上伺服器、RTMP connect 被接受。金鑰對不對不知道（沒有送 publish）。 */
    REACHABLE,

    /** 連帶金鑰也驗過了（目前只有 Twitch 的 bandwidthtest 做得到）。 */
    KEY_ACCEPTED,

    /** 失敗，原因在 [DestinationProbe.error]。 */
    FAILED,

    /** 沒有測：一鍵登入的目的地（向平台要位址本身就是驗證，YouTube 那條還會建立直播）。 */
    SKIPPED,
}

/** @param error [ProbeOutcome.FAILED] 時一定有值，其餘為 null；文案與動作照 [PublishErrorAdvice.of] */
data class DestinationProbe(val outcome: ProbeOutcome, val error: PublishError? = null)

/**
 * 開播前先試連一次（docs/33 §4.5），讓「位址打錯、伺服器連不上、Twitch 金鑰錯」在開播前就講清楚，
 * 不用等直播開了才在錯誤頁看到。
 *
 * 除了 Twitch，其餘平台只做到 RTMP `connect` 為止、**不送 publish**：多數平台收到 publish 就真的開播了。
 * 最多 6 秒（逾時是 FAILED＋CONNECT_TIMEOUT）。可以在主執行緒呼叫，協程取消時連線一定會關掉。金鑰不進 log。
 */
interface DestinationProber {

    /**
     * @param destinationId 存下來的目的地
     * @param streamKey 還沒存檔的金鑰（每場換金鑰的平台在確認框裡貼的）；null 用已存的
     */
    suspend fun probe(destinationId: String, streamKey: String? = null): DestinationProbe
}

/** 把使用者貼上的字串拆成位址與金鑰（docs/28 §4.2：貼整條網址會自動拆）。 */
data class ParsedStreamInput(val url: String?, val streamKey: String?)

interface StreamInputParser {

    /**
     * 接受三種輸入：完整位址（`rtmp://host/app/key`）、只有 ingest 位址、只有金鑰。
     * 另外認得兩種掃碼連結（docs/33 §4.4）：`relaypad://live-key?s=<伺服器>&k=<金鑰>`（`s` 可省略）與
     * Larix Grove 的 `larix://set/v1?conn[][url]=<完整推流位址>`；掃碼結果直接丟進來就好。
     * 判斷不出來（含壞掉的掃碼連結）時兩個欄位都是 null。
     */
    fun parse(raw: String): ParsedStreamInput

    /** 剪貼簿裡的字串像不像推流位址或金鑰（主動詢問要不要用，docs/28 §4.2）。 */
    fun looksLikeStreamInput(raw: String): Boolean
}
