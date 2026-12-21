package com.dylan.remotepad.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一台已配對的主機。
 *
 * 配對金鑰與會話金鑰只以密文落地（02 §8）；明碼型別見 repo 層的 StoredHost。
 */
@Entity(
    tableName = "hosts",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["account_id"],
            childColumns = ["account_id"],
            onDelete = ForeignKey.SET_NULL,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("account_id")],
)
data class HostEntity(
    /** 探索回應裡的 host-id，同一台主機不隨 IP 改變。 */
    @PrimaryKey
    @ColumnInfo(name = "host_id")
    val hostId: String,

    @ColumnInfo(name = "nickname")
    val nickname: String,

    /** 協定 target 的原生數值。 */
    @ColumnInfo(name = "target")
    val target: Int,

    /** 第五代主機。 */
    @ColumnInfo(name = "is_ps5")
    val isPs5: Boolean,

    /** 6 bytes，喚醒封包要用。 */
    @ColumnInfo(name = "server_mac", typeAffinity = ColumnInfo.BLOB)
    val serverMac: ByteArray,

    /** 最後一次探索到的位址，可能過期。 */
    @ColumnInfo(name = "last_address")
    val lastAddress: String?,

    @ColumnInfo(name = "system_version")
    val systemVersion: String,

    @ColumnInfo(name = "regist_key_cipher", typeAffinity = ColumnInfo.BLOB)
    val registKeyCipher: ByteArray,

    @ColumnInfo(name = "regist_key_iv", typeAffinity = ColumnInfo.BLOB)
    val registKeyIv: ByteArray,

    @ColumnInfo(name = "rp_key_cipher", typeAffinity = ColumnInfo.BLOB)
    val rpKeyCipher: ByteArray,

    @ColumnInfo(name = "rp_key_iv", typeAffinity = ColumnInfo.BLOB)
    val rpKeyIv: ByteArray,

    @ColumnInfo(name = "rp_key_type")
    val rpKeyType: Int,

    /**
     * PSN 上的主機識別碼（32 bytes，07 §3.5）。
     *
     * 本地的主鍵 `host_id` 是區網探索回來的，兩邊沒有共同識別碼，所以要在第一次列出 PSN
     * 主機時用暱稱對應一次並把結果存在這裡。null 代表還沒對應過。
     */
    @ColumnInfo(name = "psn_device_uid", typeAffinity = ColumnInfo.BLOB)
    val psnDeviceUid: ByteArray? = null,

    /** 主機端是否開啟了「遠端遊玩」（07 §10 的失敗歸因要用）。null 代表還不知道。 */
    @ColumnInfo(name = "remote_play_enabled")
    val remotePlayEnabled: Boolean? = null,

    /** 主機端顯示的配對碼；0 表示沒有。 */
    @ColumnInfo(name = "console_pin")
    val consolePin: Int,

    /** 綁定的帳號；未綁定為 null。 */
    @ColumnInfo(name = "account_id")
    val accountId: String?,

    @ColumnInfo(name = "paired_at")
    val pairedAt: Long,

    @ColumnInfo(name = "last_connected_at")
    val lastConnectedAt: Long?,

    /** 最後一次探索回報的執行中應用名稱。 */
    @ColumnInfo(name = "last_running_app_name")
    val lastRunningAppName: String?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HostEntity) return false
        return hostId == other.hostId &&
            nickname == other.nickname &&
            target == other.target &&
            isPs5 == other.isPs5 &&
            serverMac.contentEquals(other.serverMac) &&
            lastAddress == other.lastAddress &&
            systemVersion == other.systemVersion &&
            registKeyCipher.contentEquals(other.registKeyCipher) &&
            registKeyIv.contentEquals(other.registKeyIv) &&
            rpKeyCipher.contentEquals(other.rpKeyCipher) &&
            rpKeyIv.contentEquals(other.rpKeyIv) &&
            rpKeyType == other.rpKeyType &&
            consolePin == other.consolePin &&
            accountId == other.accountId &&
            pairedAt == other.pairedAt &&
            lastConnectedAt == other.lastConnectedAt &&
            lastRunningAppName == other.lastRunningAppName &&
            psnDeviceUid.contentEqualsNullable(other.psnDeviceUid) &&
            remotePlayEnabled == other.remotePlayEnabled
    }

    override fun hashCode(): Int {
        var result = hostId.hashCode()
        result = 31 * result + nickname.hashCode()
        result = 31 * result + target
        result = 31 * result + isPs5.hashCode()
        result = 31 * result + serverMac.contentHashCode()
        result = 31 * result + (lastAddress?.hashCode() ?: 0)
        result = 31 * result + systemVersion.hashCode()
        result = 31 * result + registKeyCipher.contentHashCode()
        result = 31 * result + registKeyIv.contentHashCode()
        result = 31 * result + rpKeyCipher.contentHashCode()
        result = 31 * result + rpKeyIv.contentHashCode()
        result = 31 * result + rpKeyType
        result = 31 * result + consolePin
        result = 31 * result + (accountId?.hashCode() ?: 0)
        result = 31 * result + pairedAt.hashCode()
        result = 31 * result + (lastConnectedAt?.hashCode() ?: 0)
        result = 31 * result + (lastRunningAppName?.hashCode() ?: 0)
        result = 31 * result + (psnDeviceUid?.contentHashCode() ?: 0)
        result = 31 * result + (remotePlayEnabled?.hashCode() ?: 0)
        return result
    }
}

/** nullable 的內容比較：兩邊都 null 算相等，只有一邊 null 算不同。 */
private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean = when {
    this == null -> other == null
    other == null -> false
    else -> contentEquals(other)
}
