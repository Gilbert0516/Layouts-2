package com.dylan.remotepad.core.data.repo

import com.dylan.remotepad.core.data.db.HostDao
import com.dylan.remotepad.core.data.db.HostEntity
import com.dylan.remotepad.core.data.di.IoDispatcher
import com.dylan.remotepad.core.data.secure.Sealed
import com.dylan.remotepad.core.data.secure.SecretField
import com.dylan.remotepad.core.data.secure.SecretStore
import com.dylan.remotepad.core.data.secure.SecretUnavailableException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 主機列表用的摘要，不含任何金鑰，讀取時不需要解密。 */
data class StoredHostSummary(
    val hostId: String,
    val nickname: String,
    val target: Int,
    val isPs5: Boolean,
    val lastAddress: String?,
    val systemVersion: String,
    val accountId: String?,
    /**
     * PSN 上的主機識別碼（32 bytes）；null 代表還沒對應過（07 §3.5）。
     * 遠端連線的前置條件，主機頁與遠端入口都要看它。
     */
    val psnDeviceUid: ByteArray?,
    /** 主機端有沒有開遠端遊玩；null 代表還不知道。 */
    val remotePlayEnabled: Boolean?,
    val pairedAt: Long,
    val lastConnectedAt: Long?,
    val lastRunningAppName: String?,
) {
    /** 這台主機能不能走 PSN 自動連線。 */
    val remoteReady: Boolean get() = psnDeviceUid != null && remotePlayEnabled != false
}

/** 連線用的完整主機資料，金鑰已解密；不要寫進 log，也不要序列化。 */
class StoredHost(
    val hostId: String,
    val nickname: String,
    val target: Int,
    val isPs5: Boolean,
    /** 6 bytes。 */
    val serverMac: ByteArray,
    val lastAddress: String?,
    val systemVersion: String,
    /** 16 bytes。 */
    val registKey: ByteArray,
    /** 16 bytes。 */
    val rpKey: ByteArray,
    val rpKeyType: Int,
    val consolePin: Int,
    val accountId: String?,
    /** 見 [StoredHostSummary.psnDeviceUid]。 */
    val psnDeviceUid: ByteArray? = null,
    /** 見 [StoredHostSummary.remotePlayEnabled]。 */
    val remotePlayEnabled: Boolean? = null,
    val pairedAt: Long,
    val lastConnectedAt: Long?,
    val lastRunningAppName: String?,
) {
    override fun toString(): String = "StoredHost(hostId=$hostId, nickname=$nickname)"
}

/** [HostRepository.load] 的結果。 */
sealed interface HostLoadResult {
    data class Loaded(val host: StoredHost) : HostLoadResult

    data object NotFound : HostLoadResult

    /**
     * 金鑰解不開（多半是還原備份後金鑰庫裡沒有原本的金鑰）。
     * UI 要提示使用者重新配對這台主機（04 §5.4）。
     */
    data class NeedsRepair(val summary: StoredHostSummary) : HostLoadResult
}

@Singleton
class HostRepository @Inject constructor(
    private val dao: HostDao,
    private val secretStore: SecretStore,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {

    fun observeHosts(): Flow<List<StoredHostSummary>> =
        dao.observeAll().map { list -> list.map(HostEntity::toSummary) }.flowOn(io)

    fun observeHost(hostId: String): Flow<StoredHostSummary?> =
        dao.observeById(hostId).map { it?.toSummary() }.flowOn(io)

    suspend fun count(): Int = withContext(io) { dao.count() }

    /** 讀一次主機清單（不持續觀察）。 */
    suspend fun listHosts(): List<StoredHostSummary> =
        withContext(io) { dao.findAll().map { it.toSummary() } }

    /** 讀出並解密；金鑰不可用時回 [HostLoadResult.NeedsRepair]。 */
    suspend fun load(hostId: String): HostLoadResult = withContext(io) {
        val entity = dao.findById(hostId) ?: return@withContext HostLoadResult.NotFound
        try {
            HostLoadResult.Loaded(entity.decrypt())
        } catch (e: SecretUnavailableException) {
            HostLoadResult.NeedsRepair(entity.toSummary())
        }
    }

    /** [load] 的簡化版：找不到或解不開都回 null。 */
    suspend fun loadOrNull(hostId: String): StoredHost? =
        (load(hostId) as? HostLoadResult.Loaded)?.host

    /**
     * 新增或覆寫；金鑰在這裡加密。
     *
     * PSN 綁定（`psn_device_uid`）不從 [StoredHost] 傳進來時要**沿用資料庫裡既有的值**：
     * 重新配對會建一個新的 [StoredHost]，那個物件不知道舊的綁定，直接 upsert 會把它清掉，
     * 使用者會發現「重新配對之後遠端連線就消失了」。要主動解除綁定請用 [unlinkPsnDevice]。
     */
    suspend fun save(host: StoredHost) = withContext(io) {
        val entity = host.encrypt()
        if (host.psnDeviceUid != null || host.remotePlayEnabled != null) {
            dao.upsert(entity)
            return@withContext
        }
        val existing = dao.findById(host.hostId)
        dao.upsert(
            entity.copy(
                psnDeviceUid = existing?.psnDeviceUid,
                remotePlayEnabled = existing?.remotePlayEnabled,
            ),
        )
    }

    suspend fun delete(hostId: String) = withContext(io) { dao.deleteById(hostId) }

    suspend fun markConnected(hostId: String, at: Long = System.currentTimeMillis(), address: String? = null) =
        withContext(io) { dao.markConnected(hostId, at, address) }

    /** 探索到主機時更新易變欄位。 */
    suspend fun updateDiscovered(
        hostId: String,
        address: String?,
        systemVersion: String,
        runningAppName: String?,
    ) = withContext(io) { dao.updateDiscovered(hostId, address, systemVersion, runningAppName) }

    suspend fun rename(hostId: String, nickname: String) =
        withContext(io) { dao.updateNickname(hostId, nickname) }

    suspend fun linkAccount(hostId: String, accountId: String?) =
        withContext(io) { dao.updateAccount(hostId, accountId) }

    /**
     * 把這台本地主機綁到一台 PSN 主機（07 §3.5），並保證這顆 uid 只綁在它身上（10 §2 P1-10）。
     *
     * 綁定結果一定要落地：PSN 那邊只給暱稱當線索，同名或改名都會讓自動對應失效，
     * 而使用者不該為了一個改過的暱稱重新配對一次。
     *
     * 唯一性由 DAO 的交易保證：原本只寫這一列，使用者把同一台 PSN 主機改綁到另一台本地
     * 主機時，舊的那台還留著同一顆 uid，首頁就會出現兩個遠端入口指到同一台主機，
     * 而其中一台拿的是別人的區網金鑰。
     */
    suspend fun linkPsnDevice(hostId: String, uid: ByteArray, remotePlayEnabled: Boolean?) =
        withContext(io) { dao.linkPsnDeviceExclusively(hostId, uid, remotePlayEnabled) }

    /** 解除 PSN 綁定；遠端入口會退回「請先選一台主機」。 */
    suspend fun unlinkPsnDevice(hostId: String) =
        withContext(io) { dao.updatePsnDevice(hostId, uid = null, remotePlayEnabled = null) }

    /**
     * 依 PSN 識別碼回寫「主機端有沒有開遠端遊玩」（10 §2 P1-9）。
     *
     * 這個值只有 PSN 的主機清單知道，而它會變：使用者在主機的設定裡關掉遠端遊玩之後，
     * 本地存的還是綁定當下那個 true。07 §10 的「主機沒開遠端遊玩」這條歸因、以及首頁
     * 入口的 `remoteReady`，讀到舊值就等於失效。
     *
     * 沒有主機綁這顆 uid 時是一句更新 0 列的 SQL，呼叫端不必先查有沒有綁。
     *
     * @return 實際更新的列數。
     */
    suspend fun updateRemotePlayEnabled(psnDeviceUid: ByteArray, enabled: Boolean): Int =
        withContext(io) { dao.updateRemotePlayEnabledByDevice(psnDeviceUid, enabled) }

    /** 這個帳號底下已經對應過的主機。 */
    suspend fun findByAccount(accountId: String): List<StoredHostSummary> =
        withContext(io) { dao.findByAccount(accountId).map { it.toSummary() } }

    private fun StoredHost.encrypt(): HostEntity {
        val registSealed = secretStore.encrypt(registKey, SecretField.HOST_REGIST_KEY)
        val rpSealed = secretStore.encrypt(rpKey, SecretField.HOST_RP_KEY)
        return HostEntity(
            hostId = hostId,
            nickname = nickname,
            target = target,
            isPs5 = isPs5,
            serverMac = serverMac,
            lastAddress = lastAddress,
            systemVersion = systemVersion,
            registKeyCipher = registSealed.cipher,
            registKeyIv = registSealed.iv,
            rpKeyCipher = rpSealed.cipher,
            rpKeyIv = rpSealed.iv,
            rpKeyType = rpKeyType,
            consolePin = consolePin,
            accountId = accountId,
            psnDeviceUid = psnDeviceUid,
            remotePlayEnabled = remotePlayEnabled,
            pairedAt = pairedAt,
            lastConnectedAt = lastConnectedAt,
            lastRunningAppName = lastRunningAppName,
        )
    }

    private fun HostEntity.decrypt(): StoredHost = StoredHost(
        hostId = hostId,
        nickname = nickname,
        target = target,
        isPs5 = isPs5,
        serverMac = serverMac,
        lastAddress = lastAddress,
        systemVersion = systemVersion,
        registKey = secretStore.decrypt(Sealed(registKeyCipher, registKeyIv), SecretField.HOST_REGIST_KEY),
        rpKey = secretStore.decrypt(Sealed(rpKeyCipher, rpKeyIv), SecretField.HOST_RP_KEY),
        rpKeyType = rpKeyType,
        consolePin = consolePin,
        accountId = accountId,
        psnDeviceUid = psnDeviceUid,
        remotePlayEnabled = remotePlayEnabled,
        pairedAt = pairedAt,
        lastConnectedAt = lastConnectedAt,
        lastRunningAppName = lastRunningAppName,
    )
}

private fun HostEntity.toSummary(): StoredHostSummary = StoredHostSummary(
    hostId = hostId,
    nickname = nickname,
    target = target,
    isPs5 = isPs5,
    lastAddress = lastAddress,
    systemVersion = systemVersion,
    accountId = accountId,
    psnDeviceUid = psnDeviceUid,
    remotePlayEnabled = remotePlayEnabled,
    pairedAt = pairedAt,
    lastConnectedAt = lastConnectedAt,
    lastRunningAppName = lastRunningAppName,
)
