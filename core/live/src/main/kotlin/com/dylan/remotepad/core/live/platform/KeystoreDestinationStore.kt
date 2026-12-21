package com.dylan.remotepad.core.live.platform

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dylan.remotepad.core.data.secure.Sealed
import com.dylan.remotepad.core.data.secure.SecretStore
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.platform.di.LiveDestinationPrefs
import kotlinx.coroutines.CancellationException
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * 推流目的地與金鑰的保管（docs/28 §5.5、§7.9）。
 *
 * - 目的地清單（不含金鑰）是一條 JSON 存在獨立的 DataStore 檔 `live_destinations`。
 * - 金鑰走跟 PSN token、副駕駛 API key 同一把 Keystore AES-GCM 金鑰（core-data 的 [SecretStore]），
 *   每筆各自的 IV；AAD 綁目的地 id，把 A 目的地的密文搬到 B 目的地底下解不開。
 * - DataStore 檔在 `files/datastore/` 底下，app 的 data_extraction_rules 已經整個排除 file domain，
 *   雲端備份與裝置轉移都不帶。就算哪天規則被放寬，Keystore 金鑰不隨備份走，還原後的密文也解不開。
 *
 * 解不開（還原備份、Keystore 被系統清掉、資料毀損）一律當成沒有金鑰：[hasKey] 回 false、
 * [endpoint] 回 null，並順手把壞掉的密文清掉，畫面就會請使用者重貼。這條路不可以拋例外。
 */
@Singleton
class KeystoreDestinationStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val secretStore: SecretStore,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** 一鍵平台的連接器（docs/28 §6.2）；用函式拿，第一次開一鍵平台的播才建 OkHttp 與 GMS 客戶端。 */
    private val connectors: () -> PlatformConnectors? = { null },
    private val clock: () -> Long,
) : DestinationStore {

    @Inject
    constructor(
        @LiveDestinationPrefs dataStore: DataStore<Preferences>,
        secretStore: SecretStore,
        connectors: Provider<PlatformConnectors>,
    ) : this(
        dataStore = dataStore,
        secretStore = secretStore,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        io = Dispatchers.IO,
        connectors = { connectors.get() },
        clock = System::currentTimeMillis,
    )

    override val destinations: StateFlow<List<LiveDestination>> = dataStore.data
        .map { decodeList(it[KEY_LIST]) }
        // 讀檔失敗（IO 錯誤）時給空清單，不讓收集端整條 flow 掛掉
        .catch { emit(emptyList()) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override suspend fun save(destination: LiveDestination, streamKey: String?): LiveDestination = withContext(io) {
        val id = destination.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val saved = destination.copy(
            id = id,
            url = destination.url.trim(),
            label = destination.label.trim(),
            createdAtMs = if (destination.createdAtMs > 0) destination.createdAtMs else clock(),
        )
        val trimmedKey = streamKey?.trim()
        // 加密放在 edit 外面：Keystore 操作可能要幾十毫秒，不要佔著 DataStore 的寫入鎖
        val sealed: Sealed? = trimmedKey?.takeIf { it.isNotEmpty() }?.let { seal(id, it) }

        dataStore.edit { prefs ->
            val list = decodeList(prefs[KEY_LIST]).toMutableList()
            val index = list.indexOfFirst { it.id == id }
            if (index >= 0) {
                // 第一次建立的時間不能被覆寫，排序靠它
                list[index] = saved.copy(createdAtMs = list[index].createdAtMs.takeIf { it > 0 } ?: saved.createdAtMs)
            } else {
                list += saved
            }
            prefs[KEY_LIST] = encodeList(list)
            when {
                trimmedKey == null -> Unit
                sealed != null -> writeSealed(prefs, id, sealed)
                // 空字串是「清掉金鑰」；加密失敗也清掉舊的，免得留著一把跟使用者剛貼的不一樣的金鑰
                else -> removeSealed(prefs, id)
            }
        }
        decodeList(dataStore.data.first()[KEY_LIST]).firstOrNull { it.id == id } ?: saved
    }

    override suspend fun delete(id: String) {
        withContext(io) {
            dataStore.edit { prefs ->
                val list = decodeList(prefs[KEY_LIST])
                val kept = list.filterNot { it.id == id }
                if (kept.size != list.size) prefs[KEY_LIST] = encodeList(kept)
                removeSealed(prefs, id)
            }
        }
    }

    /**
     * 真的試解一次，而不是只看有沒有密文：還原備份後密文還在、金鑰沒了，這時要讓畫面顯示「未設定」。
     */
    override suspend fun hasKey(id: String): Boolean = loadKey(id) != null

    /** 直接讀檔（[destinations] 在 app 剛啟動時可能還沒讀到）；讀不到當不存在，不拋例外。 */
    override suspend fun find(id: String): LiveDestination? = withContext(io) {
        val prefs = try {
            dataStore.data.first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext null
        }
        decodeList(prefs[KEY_LIST]).firstOrNull { it.id == id }
    }

    override suspend fun endpoint(id: String): StreamEndpoint? = withContext(io) {
        val destination = decodeList(dataStore.data.first()[KEY_LIST]).firstOrNull { it.id == id }
            ?: return@withContext null
        destination.accountId?.let { accountId -> return@withContext oneClickEndpoint(destination, accountId) }
        if (destination.url.isBlank()) return@withContext null
        val key = loadKey(id) ?: return@withContext null
        StreamEndpoint(destination.url, key)
    }

    /**
     * 一鍵平台：每次開播前向連接器要位址與金鑰（YouTube 每場可能是新的 broadcast，Twitch 使用者可能重設過金鑰），
     * 不用本機存的金鑰。拿不到（登出、授權被撤銷、帳號沒資格）就回 null，不退回舊金鑰，免得推到過期的直播間。
     * 成功時把位址回寫成「上次的值」，畫面顯示用。
     *
     * 先用帳號代號找連接器，找不到再用目的地的平台代號：app 剛啟動時連接器的帳號清單可能還沒從檔案讀進來。
     */
    private suspend fun oneClickEndpoint(destination: LiveDestination, accountId: String): StreamEndpoint? {
        val all = try {
            connectors()
        } catch (_: Exception) {
            null
        } ?: return null
        val connector = all.forAccount(accountId) ?: all.forPlatform(destination.platformId) ?: return null
        val endpoint = try {
            connector.resolveEndpoint(accountId)
        } catch (_: Exception) {
            null
        } ?: return null
        if (endpoint.url != destination.url) {
            runCatching {
                dataStore.edit { prefs ->
                    val list = decodeList(prefs[KEY_LIST]).toMutableList()
                    val index = list.indexOfFirst { it.id == destination.id }
                    if (index >= 0) {
                        list[index] = list[index].copy(url = endpoint.url)
                        prefs[KEY_LIST] = encodeList(list)
                    }
                }
            }
        }
        return endpoint
    }

    private suspend fun loadKey(id: String): String? = withContext(io) {
        val prefs = try {
            dataStore.data.first()
        } catch (_: Exception) {
            return@withContext null
        }
        val cipher = prefs[cipherKey(id)] ?: return@withContext null
        val iv = prefs[ivKey(id)] ?: return@withContext null
        val plain = try {
            val sealed = Sealed(Base64.getDecoder().decode(cipher), Base64.getDecoder().decode(iv))
            secretStore.decrypt(sealed, aad(id)).decodeToString()
        } catch (_: Exception) {
            // SecretUnavailableException（金鑰換過、AAD 不符）或 base64 毀損：當作沒有金鑰
            null
        }
        if (plain.isNullOrEmpty()) {
            // 壞掉的密文留著只會讓每次開播都多解一次，清掉後畫面會請使用者重貼
            runCatching { dataStore.edit { removeSealed(it, id) } }
            return@withContext null
        }
        plain
    }

    private fun seal(id: String, key: String): Sealed? = try {
        secretStore.encrypt(key.encodeToByteArray(), aad(id))
    } catch (_: Exception) {
        // Keystore 暫時不能用：這次存不了金鑰，目的地照存，畫面會看到「未設定金鑰」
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
        /** DataStore 檔名；備份排除規則與隱私政策的口徑都依賴它在 `files/datastore/` 底下。 */
        const val DATA_STORE_NAME = "live_destinations"

        private val KEY_LIST = stringPreferencesKey("destinations")
        private val json = Json { ignoreUnknownKeys = true }
        private val listSerializer = ListSerializer(LiveDestination.serializer())

        private fun cipherKey(id: String) = stringPreferencesKey("key.$id.c")
        private fun ivKey(id: String) = stringPreferencesKey("key.$id.iv")

        /** AAD 綁目的地 id；前綴跟 core-data `SecretField` 的命名一致，不會和其他欄位撞。 */
        internal fun aad(id: String) = "live.stream_key.$id"

        private fun decodeList(raw: String?): List<LiveDestination> {
            if (raw.isNullOrEmpty()) return emptyList()
            return try {
                json.decodeFromString(listSerializer, raw)
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun encodeList(list: List<LiveDestination>): String = json.encodeToString(listSerializer, list)
    }
}
