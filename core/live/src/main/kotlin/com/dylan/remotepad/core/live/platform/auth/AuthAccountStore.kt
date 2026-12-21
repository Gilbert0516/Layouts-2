package com.dylan.remotepad.core.live.platform.auth

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dylan.remotepad.core.data.secure.Sealed
import com.dylan.remotepad.core.data.secure.SecretStore
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.auth.di.LiveAuthPrefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一鍵平台帳號的本機紀錄（不含 token）。存在 DataStore 的明文 JSON 裡。
 *
 * [remoteUserId] 是平台上的使用者或頻道 id，帳號代號由它雜湊而來（[AuthAccountStore.accountIdFor]），
 * 所以登出再登入同一個頻道會拿回同一個代號，綁著它的直播目的地不用重建。
 */
@Serializable
internal data class StoredAccount(
    val account: PlatformAccount,
    val remoteUserId: String,
    /** Twitch 的 login（聊天室 IRC 要用）；YouTube 為 null。 */
    val login: String? = null,
    /** YouTube：重用的 liveStream 與目前的 liveBroadcast（docs/28 §6.2，省配額）。 */
    val streamId: String? = null,
    val broadcastId: String? = null,
    /** 使用者最後一次設定的標題；YouTube 建新的 broadcast 時沿用。 */
    val title: String? = null,
)

/** 跟 token 同等級的東西，整包 AES-GCM 加密後存。 */
@Serializable
internal data class AccountSecrets(
    /** 拿這把 token 時用的 client id；Remote Config 換了 client id，舊 token 仍要用舊的 id 呼叫。 */
    val clientId: String,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    /** access token 到期時刻（epoch ms）；0 表示不知道。 */
    val expiresAtMs: Long = 0,
    val scopes: List<String> = emptyList(),
    /** YouTube：授權時選的 Google 帳號（email），之後靜默取 token 要指定它。 */
    val googleAccount: String? = null,
) {
    override fun toString(): String = "AccountSecrets(***)"
}

/**
 * 一鍵平台帳號與 token 的保管（docs/28 §6.2、§7.9）。
 *
 * 做法跟 [com.dylan.remotepad.core.live.platform.KeystoreDestinationStore] 一樣：
 * - 帳號清單是一條 JSON，存在獨立的 DataStore 檔 [DATA_STORE_NAME]（`files/datastore/` 底下，
 *   data_extraction_rules 已整個排除，不進雲端備份也不隨裝置轉移）。
 * - token 走 core-data 的 [SecretStore]（Keystore AES-GCM），每個帳號一筆密文、各自的 IV，AAD 綁帳號代號。
 * - 解不開（還原備份、Keystore 被清、資料毀損）就當作已登出：連帳號一起刪掉，畫面會回到「登入」。
 *   帳號代號是雜湊出來的，重新登入同一個頻道後目的地自動接回去。這條路不可以拋例外。
 */
@Singleton
class AuthAccountStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val secretStore: SecretStore,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {

    @Inject
    constructor(
        @LiveAuthPrefs dataStore: DataStore<Preferences>,
        secretStore: SecretStore,
    ) : this(dataStore, secretStore, CoroutineScope(SupervisorJob() + Dispatchers.IO), Dispatchers.IO)

    internal val accounts: StateFlow<List<StoredAccount>> = dataStore.data
        .map { decodeList(it[KEY_LIST]) }
        .catch { emit(emptyList()) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 直接讀檔，不靠 [accounts] 的快照：app 剛啟動、StateFlow 還沒載入時開播也要拿得到。 */
    internal suspend fun find(id: String): StoredAccount? = withContext(io) {
        readList().firstOrNull { it.account.id == id }
    }

    internal suspend fun list(): List<StoredAccount> = withContext(io) { readList() }

    /**
     * 新增或更新帳號；[secrets] 不為 null 時一併覆寫 token。加密失敗回 false 且不留下帳號
     * （沒有 token 的帳號什麼事都做不了，留著只會讓畫面以為登入成功）。
     */
    internal suspend fun upsert(account: StoredAccount, secrets: AccountSecrets?): Boolean = withContext(io) {
        val id = account.account.id
        val sealed = secrets?.let { seal(id, it) ?: return@withContext false }
        try {
            dataStore.edit { prefs ->
                val list = decodeList(prefs[KEY_LIST]).toMutableList()
                val index = list.indexOfFirst { it.account.id == id }
                if (index >= 0) list[index] = account else list += account
                prefs[KEY_LIST] = encodeList(list)
                if (sealed != null) writeSealed(prefs, id, sealed)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 改帳號的非機密欄位（YouTube 的 broadcastId、標題）。帳號不在了就什麼都不做。 */
    internal suspend fun update(id: String, transform: (StoredAccount) -> StoredAccount) {
        withContext(io) {
            runCatching {
                dataStore.edit { prefs ->
                    val list = decodeList(prefs[KEY_LIST])
                    val index = list.indexOfFirst { it.account.id == id }
                    if (index < 0) return@edit
                    val updated = transform(list[index])
                    if (updated != list[index]) {
                        prefs[KEY_LIST] = encodeList(list.toMutableList().also { it[index] = updated })
                    }
                }
            }
        }
    }

    internal suspend fun secrets(id: String): AccountSecrets? = withContext(io) {
        val prefs = try {
            dataStore.data.first()
        } catch (_: Exception) {
            return@withContext null
        }
        val cipher = prefs[cipherKey(id)]
        val iv = prefs[ivKey(id)]
        if (cipher == null || iv == null) return@withContext null
        val decoded = try {
            val plain = secretStore.decrypt(
                Sealed(Base64.getDecoder().decode(cipher), Base64.getDecoder().decode(iv)),
                aad(id),
            )
            AuthJson.json.decodeFromString(AccountSecrets.serializer(), plain.decodeToString())
        } catch (_: Exception) {
            null
        }
        if (decoded == null) {
            // 解不開就當作已登出（brief：跟目的地金鑰同等級）；留著帳號只會讓每次開播都多失敗一次
            remove(id)
        }
        decoded
    }

    /** 換掉 token（refresh 後）。加密失敗回 false，舊的 token 也清掉，免得留著一把已經失效的 refresh token。 */
    internal suspend fun writeSecrets(id: String, secrets: AccountSecrets): Boolean = withContext(io) {
        val sealed = seal(id, secrets)
        try {
            dataStore.edit { prefs ->
                if (decodeList(prefs[KEY_LIST]).none { it.account.id == id }) return@edit
                if (sealed != null) writeSealed(prefs, id, sealed) else removeSealed(prefs, id)
            }
            sealed != null
        } catch (_: Exception) {
            false
        }
    }

    internal suspend fun remove(id: String) {
        withContext(io) {
            runCatching {
                dataStore.edit { prefs ->
                    val list = decodeList(prefs[KEY_LIST])
                    val kept = list.filterNot { it.account.id == id }
                    if (kept.size != list.size) prefs[KEY_LIST] = encodeList(kept)
                    removeSealed(prefs, id)
                }
            }
        }
    }

    private suspend fun readList(): List<StoredAccount> = try {
        decodeList(dataStore.data.first()[KEY_LIST])
    } catch (_: Exception) {
        emptyList()
    }

    private fun seal(id: String, secrets: AccountSecrets): Sealed? = try {
        val plain = AuthJson.json.encodeToString(AccountSecrets.serializer(), secrets).encodeToByteArray()
        secretStore.encrypt(plain, aad(id))
    } catch (_: Exception) {
        null
    }

    private fun writeSealed(prefs: MutablePreferences, id: String, sealed: Sealed) {
        prefs[cipherKey(id)] = Base64.getEncoder().encodeToString(sealed.cipher)
        prefs[ivKey(id)] = Base64.getEncoder().encodeToString(sealed.iv)
    }

    private fun removeSealed(prefs: MutablePreferences, id: String) {
        prefs.remove(cipherKey(id))
        prefs.remove(ivKey(id))
    }

    companion object {
        /** DataStore 檔名；跟 `live_destinations` 一樣在 `files/datastore/` 底下，備份規則與隱私政策口徑相同。 */
        const val DATA_STORE_NAME = "live_accounts"

        private val KEY_LIST = stringPreferencesKey("accounts")
        private val listSerializer = ListSerializer(StoredAccount.serializer())

        private fun cipherKey(id: String) = stringPreferencesKey("tok.$id.c")
        private fun ivKey(id: String) = stringPreferencesKey("tok.$id.iv")

        /** 前綴跟 core-data `SecretField`、目的地金鑰的 `live.stream_key.` 都不撞。 */
        internal fun aad(id: String) = "live.oauth.$id"

        /**
         * 帳號代號：平台代號加上平台使用者 id 的 SHA-256 前 16 個 hex。
         * 不直接用平台 id，是因為代號會出現在目的地清單與畫面狀態裡，不想讓頻道 id 跟著到處跑。
         */
        internal fun accountIdFor(platformId: String, remoteUserId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("$platformId:$remoteUserId".encodeToByteArray())
            return platformId + "-" + digest.joinToString("") { "%02x".format(it) }.take(16)
        }

        private fun decodeList(raw: String?): List<StoredAccount> {
            if (raw.isNullOrEmpty()) return emptyList()
            return try {
                AuthJson.json.decodeFromString(listSerializer, raw)
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun encodeList(list: List<StoredAccount>): String = AuthJson.json.encodeToString(listSerializer, list)
    }
}
