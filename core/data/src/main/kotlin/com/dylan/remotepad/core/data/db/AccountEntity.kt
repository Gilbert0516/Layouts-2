package com.dylan.remotepad.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一個線上服務帳號。
 *
 * 只存 Account ID、顯示用 ID 與（若登入過）加密後的 OAuth token（01 §4.6、01 §4.8）。
 *
 * v2 起多存 refresh token 與「這組 token 是不是帶 duid 授權來的」。後者是遠端連線的前置條件：
 * 打洞要求 token 在最初授權時就帶了 `duid`（`holepunch.h:185`），事後補不了，
 * 所以 M1 之前登入過的帳號只能重新登入一次（07 §3.3）。
 */
@Entity(tableName = "accounts")
data class AccountEntity(
    /** Account ID 的 8 bytes 以 Base64 表示。 */
    @PrimaryKey
    @ColumnInfo(name = "account_id")
    val accountId: String,

    @ColumnInfo(name = "online_id")
    val onlineId: String,

    @ColumnInfo(name = "token_cipher", typeAffinity = ColumnInfo.BLOB)
    val tokenCipher: ByteArray?,

    @ColumnInfo(name = "token_iv", typeAffinity = ColumnInfo.BLOB)
    val tokenIv: ByteArray?,

    /** token 到期時刻（epoch millis）；沒有 token 時為 null。 */
    @ColumnInfo(name = "token_expires_at")
    val tokenExpiresAt: Long?,

    /** refresh token 的密文；access token 過期時用它續期（07 §3.4）。 */
    @ColumnInfo(name = "refresh_token_cipher", typeAffinity = ColumnInfo.BLOB)
    val refreshTokenCipher: ByteArray?,

    @ColumnInfo(name = "refresh_token_iv", typeAffinity = ColumnInfo.BLOB)
    val refreshTokenIv: ByteArray?,

    /**
     * 這組 token 是否以帶 duid 的授權 URL 取得。
     *
     * migration 的預設值是 0（既有帳號都是舊 token）；用 `defaultValue` 明寫，
     * Room 的 schema 驗證才會接受 `ALTER TABLE ... NOT NULL DEFAULT 0`。
     * 路徑 C（Online ID 公開查詢）沒有 token，這欄沒有意義，維持 0。
     */
    @ColumnInfo(name = "token_has_duid", defaultValue = "0")
    val tokenHasDuid: Boolean,

    /**
     * 當初是走哪一條登入路徑取得這個帳號的（`AccountLoginMethod.key`，docs/16 §1.2）。
     *
     * v5 才加，舊資料為 null；上層把 null 當成瀏覽器路徑（M1 上架時的建議路徑）。
     * 存字串而不是 enum 序數：路徑之後還會增減，序數會錯位，key 不會。
     */
    @ColumnInfo(name = "login_method")
    val loginMethod: String?,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AccountEntity) return false
        return accountId == other.accountId &&
            onlineId == other.onlineId &&
            tokenCipher.contentEqualsNullable(other.tokenCipher) &&
            tokenIv.contentEqualsNullable(other.tokenIv) &&
            tokenExpiresAt == other.tokenExpiresAt &&
            refreshTokenCipher.contentEqualsNullable(other.refreshTokenCipher) &&
            refreshTokenIv.contentEqualsNullable(other.refreshTokenIv) &&
            tokenHasDuid == other.tokenHasDuid &&
            loginMethod == other.loginMethod &&
            createdAt == other.createdAt
    }

    override fun hashCode(): Int {
        var result = accountId.hashCode()
        result = 31 * result + onlineId.hashCode()
        result = 31 * result + (tokenCipher?.contentHashCode() ?: 0)
        result = 31 * result + (tokenIv?.contentHashCode() ?: 0)
        result = 31 * result + (tokenExpiresAt?.hashCode() ?: 0)
        result = 31 * result + (refreshTokenCipher?.contentHashCode() ?: 0)
        result = 31 * result + (refreshTokenIv?.contentHashCode() ?: 0)
        result = 31 * result + tokenHasDuid.hashCode()
        result = 31 * result + (loginMethod?.hashCode() ?: 0)
        result = 31 * result + createdAt.hashCode()
        return result
    }
}

private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean = when {
    this == null -> other == null
    other == null -> false
    else -> contentEquals(other)
}
