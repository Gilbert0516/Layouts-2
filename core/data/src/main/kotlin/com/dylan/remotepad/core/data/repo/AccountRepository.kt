package com.dylan.remotepad.core.data.repo

import com.dylan.remotepad.core.data.db.AccountDao
import com.dylan.remotepad.core.data.db.AccountEntity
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

/** 帳號摘要，不含 token。 */
data class StoredAccountSummary(
    val accountId: String,
    val onlineId: String,
    val hasToken: Boolean,
    val tokenExpiresAt: Long?,
    /**
     * 這組 token 是不是以帶 `duid` 的授權 URL 取得的。
     *
     * false 代表它對遠端連線無效（07 §3.3）：打洞要求 token 在最初授權時就帶 duid，
     * 事後補不了。修法是重新登入一次，Account ID 與已配對主機都不受影響。
     */
    val tokenHasDuid: Boolean,
    /**
     * 資料庫裡有沒有 refresh token（只看密文欄位在不在，不解密）。
     *
     * access token 只有約一小時，只看它的到期時間會讓帳號登入一小時後就被判「登入已過期」
     * （19 A2）；真正決定要不要重登的是 refresh token 還在不在。預設跟著 [hasToken]：
     * 正常登入一定會拿到 refresh token，只有 v1.0 時期沒存到、或被 PSN 拒絕後清掉的才是 false。
     */
    val hasRefreshToken: Boolean = hasToken,
    /**
     * 當初走哪一條路徑取得這個帳號（docs/16 §1.2）；v4 以前存的帳號沒有這個資訊，為 null。
     *
     * token 過期時照這一欄把人送回同一條路徑重登，不必再選一次（09 二-4）。
     */
    val loginMethod: AccountLoginMethod? = null,
    val createdAt: Long,
) {
    /** 遠端連線能不能直接用這個帳號。 */
    val remoteReady: Boolean get() = hasToken && tokenHasDuid

    /**
     * 這個帳號的登入已經失效，要重新登入（19 A2）。
     *
     * 規則只看 refresh token：有它，access token 到期時打洞前會自動續（`PsnAccountTokens`），
     * 對使用者來說登入還在；沒有它又有 token，access token 一到期就沒有任何辦法續，等同過期。
     * PSN 明確拒絕 refresh token 時會把它清掉（[AccountRepository.clearRefreshToken]），
     * 這裡就會跟著變成 true。從來沒有 token 的帳號（Account ID／Online ID 加的）不算過期，
     * 只是不能遠端連線。
     *
     * 帳號管理頁與精靈共用這一份，兩處的講法才不會不一致。
     */
    val signInExpired: Boolean get() = hasToken && !hasRefreshToken
}

/** 含解密後 token 的帳號；只在需要自動遠端連線時取用。 */
class StoredAccount(
    val accountId: String,
    val onlineId: String,
    val token: String?,
    val tokenExpiresAt: Long?,
    /** refresh token；access token 過期時用它續期（07 §3.4）。 */
    val refreshToken: String?,
    /** 見 [StoredAccountSummary.tokenHasDuid]。 */
    val tokenHasDuid: Boolean,
    /** 見 [StoredAccountSummary.loginMethod]。 */
    val loginMethod: AccountLoginMethod? = null,
    val createdAt: Long,
) {
    override fun toString(): String =
        "StoredAccount(accountId=$accountId, hasToken=${token != null}, hasRefresh=${refreshToken != null})"
}

/** [AccountRepository.load] 的結果。 */
sealed interface AccountLoadResult {
    data class Loaded(val account: StoredAccount) : AccountLoadResult

    data object NotFound : AccountLoadResult

    /** token 解不開，需要重新登入。 */
    data class NeedsRepair(val summary: StoredAccountSummary) : AccountLoadResult
}

@Singleton
class AccountRepository @Inject constructor(
    private val dao: AccountDao,
    private val secretStore: SecretStore,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {

    fun observeAccounts(): Flow<List<StoredAccountSummary>> =
        dao.observeAll().map { list -> list.map(AccountEntity::toSummary) }.flowOn(io)

    fun observeAccount(accountId: String): Flow<StoredAccountSummary?> =
        dao.observeById(accountId).map { it?.toSummary() }.flowOn(io)

    suspend fun load(accountId: String): AccountLoadResult = withContext(io) {
        val entity = dao.findById(accountId) ?: return@withContext AccountLoadResult.NotFound
        val cipher = entity.tokenCipher
        val iv = entity.tokenIv
        if (cipher == null || iv == null) {
            return@withContext AccountLoadResult.Loaded(entity.withTokens(token = null, refreshToken = null))
        }
        try {
            val token = secretStore.decrypt(Sealed(cipher, iv), SecretField.ACCOUNT_TOKEN).decodeToString()
            // refresh token 解不開不算失敗：遠端連線退回「這次重新登入」，本地功能不受影響
            val refresh = entity.refreshTokenCipher?.let { refreshCipher ->
                entity.refreshTokenIv?.let { refreshIv ->
                    runCatching {
                        secretStore
                            .decrypt(Sealed(refreshCipher, refreshIv), SecretField.ACCOUNT_REFRESH_TOKEN)
                            .decodeToString()
                    }.getOrNull()
                }
            }
            AccountLoadResult.Loaded(entity.withTokens(token = token, refreshToken = refresh))
        } catch (e: SecretUnavailableException) {
            AccountLoadResult.NeedsRepair(entity.toSummary())
        }
    }

    suspend fun loadOrNull(accountId: String): StoredAccount? =
        (load(accountId) as? AccountLoadResult.Loaded)?.account

    /** 新增或覆寫；token 在這裡加密。 */
    suspend fun save(account: StoredAccount) = withContext(io) {
        val sealed = account.token?.let { secretStore.encrypt(it.encodeToByteArray(), SecretField.ACCOUNT_TOKEN) }
        val sealedRefresh = account.refreshToken
            ?.let { secretStore.encrypt(it.encodeToByteArray(), SecretField.ACCOUNT_REFRESH_TOKEN) }
        dao.upsert(
            AccountEntity(
                accountId = account.accountId,
                onlineId = account.onlineId,
                tokenCipher = sealed?.cipher,
                tokenIv = sealed?.iv,
                tokenExpiresAt = account.tokenExpiresAt,
                refreshTokenCipher = sealedRefresh?.cipher,
                refreshTokenIv = sealedRefresh?.iv,
                tokenHasDuid = account.tokenHasDuid,
                loginMethod = account.loginMethod?.key,
                createdAt = account.createdAt,
            ),
        )
    }

    /**
     * 換掉一組 token，不動其他欄位。
     *
     * [refreshToken] 傳 null 代表「這次回應沒有新的 refresh token」，要沿用資料庫裡舊的那個——
     * PSN 刷新時不一定每次都會回新的，直接覆蓋會把長期憑證弄丟。
     */
    suspend fun updateTokens(
        accountId: String,
        token: String?,
        expiresAt: Long?,
        refreshToken: String?,
    ) = withContext(io) {
        val sealed = token?.let { secretStore.encrypt(it.encodeToByteArray(), SecretField.ACCOUNT_TOKEN) }
        val existing = if (refreshToken == null) dao.findById(accountId) else null
        val refreshCipher: ByteArray?
        val refreshIv: ByteArray?
        if (refreshToken != null) {
            val sealedRefresh = secretStore.encrypt(refreshToken.encodeToByteArray(), SecretField.ACCOUNT_REFRESH_TOKEN)
            refreshCipher = sealedRefresh.cipher
            refreshIv = sealedRefresh.iv
        } else {
            refreshCipher = existing?.refreshTokenCipher
            refreshIv = existing?.refreshTokenIv
        }
        dao.updateTokens(
            accountId = accountId,
            tokenCipher = sealed?.cipher,
            tokenIv = sealed?.iv,
            expiresAt = expiresAt,
            refreshCipher = refreshCipher,
            refreshIv = refreshIv,
        )
    }

    suspend fun clearToken(accountId: String) = withContext(io) {
        dao.updateTokens(
            accountId = accountId,
            tokenCipher = null,
            tokenIv = null,
            expiresAt = null,
            refreshCipher = null,
            refreshIv = null,
        )
    }

    /**
     * 只清掉 refresh token，access token 與其他欄位不動（19 A2）。
     *
     * PSN 以 400／401／403 拒絕刷新時用：那組 refresh token 再也換不到新 token，留著只會讓
     * 帳號清單一直顯示「登入正常」，等到下次遠端連線才炸。不能借 [updateTokens] 傳 null——
     * 那代表「沿用舊值」。
     */
    suspend fun clearRefreshToken(accountId: String) = withContext(io) {
        val existing = dao.findById(accountId) ?: return@withContext
        dao.updateTokens(
            accountId = accountId,
            tokenCipher = existing.tokenCipher,
            tokenIv = existing.tokenIv,
            expiresAt = existing.tokenExpiresAt,
            refreshCipher = null,
            refreshIv = null,
        )
    }

    suspend fun rename(accountId: String, onlineId: String) =
        withContext(io) { dao.updateOnlineId(accountId, onlineId) }

    suspend fun delete(accountId: String) = withContext(io) { dao.deleteById(accountId) }
}

private fun AccountEntity.toSummary(): StoredAccountSummary = StoredAccountSummary(
    accountId = accountId,
    onlineId = onlineId,
    hasToken = tokenCipher != null && tokenIv != null,
    tokenExpiresAt = tokenExpiresAt,
    tokenHasDuid = tokenHasDuid,
    hasRefreshToken = refreshTokenCipher != null && refreshTokenIv != null,
    loginMethod = AccountLoginMethod.fromKey(loginMethod),
    createdAt = createdAt,
)

private fun AccountEntity.withTokens(token: String?, refreshToken: String?): StoredAccount = StoredAccount(
    accountId = accountId,
    onlineId = onlineId,
    token = token,
    tokenExpiresAt = tokenExpiresAt,
    refreshToken = refreshToken,
    tokenHasDuid = tokenHasDuid,
    loginMethod = AccountLoginMethod.fromKey(loginMethod),
    createdAt = createdAt,
)
