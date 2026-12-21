package com.dylan.remotepad.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {

    @Query("SELECT * FROM accounts ORDER BY created_at ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE account_id = :accountId")
    fun observeById(accountId: String): Flow<AccountEntity?>

    @Query("SELECT * FROM accounts WHERE account_id = :accountId")
    suspend fun findById(accountId: String): AccountEntity?

    @Upsert
    suspend fun upsert(account: AccountEntity)

    @Delete
    suspend fun delete(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE account_id = :accountId")
    suspend fun deleteById(accountId: String)

    @Query("UPDATE accounts SET online_id = :onlineId WHERE account_id = :accountId")
    suspend fun updateOnlineId(accountId: String, onlineId: String)

    @Query(
        "UPDATE accounts SET token_cipher = :tokenCipher, token_iv = :tokenIv, " +
            "token_expires_at = :expiresAt, refresh_token_cipher = :refreshCipher, " +
            "refresh_token_iv = :refreshIv WHERE account_id = :accountId",
    )
    suspend fun updateTokens(
        accountId: String,
        tokenCipher: ByteArray?,
        tokenIv: ByteArray?,
        expiresAt: Long?,
        refreshCipher: ByteArray?,
        refreshIv: ByteArray?,
    )
}
