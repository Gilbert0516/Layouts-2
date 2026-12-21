package com.dylan.remotepad.feature.hosts.account

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys

/**
 * 選擇器上每條路徑的順序與可用性（docs/16 §1.2）。
 *
 * 純邏輯、不碰 Android，畫面只負責照著畫，規則的變動有單測守著。
 */
object AccountPathAvailability {

    /** 「登入 PSN」那一群：會拿到 token 的路徑。 */
    val SIGN_IN_PATHS: List<AccountPath> = listOf(AccountPath.EMBEDDED, AccountPath.BROWSER)

    /** 「僅本地設定」那一群：只把 Account ID 填進來，拿不到 token。 */
    val LOCAL_PATHS: List<AccountPath> = listOf(AccountPath.ACCOUNT_ID, AccountPath.ONLINE_ID)

    /**
     * 依規則排好的路徑；順序就是畫面上由上而下的順序。
     *
     * 排序規則兩條：
     * 1. **最少操作步數優先**（docs/16 §0）。登入 PSN 那一群，內嵌是三步（帳密、二階段、
     *    自動取碼），瀏覽器是四步（多一次切回 app），所以內嵌在前；本地那一群，手打
     *    Account ID 對誰都有效，Online ID 目前只確定對 PS4 7.x 以下有效（PS5 待實機驗證，
     *    19 暫緩），所以前者在前。
     * 2. 現在不能用的沉到各自群組的後面，使用者才不會先讀到一個點不動的選項。
     *
     * 「這台主機的世代不能用」的路徑**留在清單上**：[AccountPath.ONLINE_ID] 不可用時要留在畫面上
     * 並說明原因，直接不畫的話使用者只會覺得「我明明看過這個選項」，可不可用問 [isEnabled]。
     * 「服務整個關掉」則**從清單拿掉**（[onlineIdLookupEnabled] 為 false，27 A2）：那是對誰都不能用，
     * 換一台主機也一樣，留著只是多一個點了會失敗的選項。是否出現問 [isOffered]。
     */
    fun of(onlineIdAllowed: Boolean, onlineIdLookupEnabled: Boolean): List<AccountPath> =
        (SIGN_IN_PATHS + LOCAL_PATHS)
            .filter { isOffered(it, onlineIdLookupEnabled) }
            // sortedByDescending 是穩定排序，同樣可用的維持上面寫死的步數順序
            .sortedByDescending { isEnabled(it, onlineIdAllowed) }

    /** 某一群裡照 [of] 的順序排好的路徑。 */
    fun of(group: PickerGroup, onlineIdAllowed: Boolean, onlineIdLookupEnabled: Boolean): List<AccountPath> {
        val inGroup = when (group) {
            PickerGroup.SIGN_IN -> SIGN_IN_PATHS
            PickerGroup.LOCAL -> LOCAL_PATHS
        }
        return of(onlineIdAllowed, onlineIdLookupEnabled).filter { it in inGroup }
    }

    /**
     * 這條路徑要不要畫出來（27 A2）。
     *
     * 只有 Online ID 有條件：它靠的是第三方的公開查詢服務，服務掛掉時由 Remote Config
     * `online_id_lookup_enabled` 整條收掉。和 [isEnabled] 是兩件事，一個管「出不出現」，
     * 一個管「出現了能不能點」。
     */
    fun isOffered(path: AccountPath, onlineIdLookupEnabled: Boolean): Boolean =
        path != AccountPath.ONLINE_ID || onlineIdLookupEnabled

    /**
     * 這條路徑現在能不能點。
     *
     * 只有 Online ID 有條件，沿用 02 §3.2「第五代與 8.0 以上的第四代必須用 Account ID」的舊結論。
     * 這個前提待實機推翻：Online ID 查到的就是 Account ID，配對走同一條路（19 暫緩）。
     * 帳號管理頁固定是 true；精靈帳號步多半還不知道主機，也是 true，只有重新配對帶著已知主機進來時
     * 才可能是 false。
     */
    fun isEnabled(path: AccountPath, onlineIdAllowed: Boolean): Boolean =
        path != AccountPath.ONLINE_ID || onlineIdAllowed

    /**
     * 標「推薦」的那一條：[of] 裡第一個屬於「登入 PSN」且現在可用的路徑。
     *
     * 只推薦會登入 PSN 的路徑——本地路徑拿不到 token，遠端連線一定走不通，推薦它等於把人
     * 導進死路。路徑 D（用 PlayStation App 核准）之後插到 [SIGN_IN_PATHS] 最前面時，
     * 這裡自動就會改推薦它。Online ID 開關不影響結果（它不在登入那一群），單測守著。
     */
    fun recommended(onlineIdAllowed: Boolean, onlineIdLookupEnabled: Boolean): AccountPath? =
        of(onlineIdAllowed, onlineIdLookupEnabled)
            .firstOrNull { it in SIGN_IN_PATHS && isEnabled(it, onlineIdAllowed) }
}

/**
 * Online ID 查詢那條路開不開（27 A2，Remote Config `online_id_lookup_enabled`，預設關）。
 *
 * 讀取失敗一律當成預設值：這個開關擋的是一個已知會失敗的第三方服務，讀不到就別冒險打開。
 */
fun AppRemoteConfig.onlineIdLookupEnabled(): Boolean = runCatching {
    boolean(RemoteConfigKeys.ONLINE_ID_LOOKUP_ENABLED, RemoteConfigKeys.ONLINE_ID_LOOKUP_ENABLED_DEFAULT)
}.getOrDefault(RemoteConfigKeys.ONLINE_ID_LOOKUP_ENABLED_DEFAULT)

/** 選擇器上的兩張大卡（docs/16 §1.2）。 */
enum class PickerGroup {
    /** 登入 PSN：內嵌與瀏覽器。 */
    SIGN_IN,

    /** 僅本地設定：手打 Account ID 與 Online ID 查詢。 */
    LOCAL,
}
