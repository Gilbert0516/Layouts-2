package com.dylan.remotepad.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface HostDao {

    /** 最近連線的排前面，沒連過的依配對時間。 */
    @Query("SELECT * FROM hosts ORDER BY COALESCE(last_connected_at, paired_at) DESC")
    fun observeAll(): Flow<List<HostEntity>>

    @Query("SELECT * FROM hosts WHERE host_id = :hostId")
    fun observeById(hostId: String): Flow<HostEntity?>

    @Query("SELECT * FROM hosts WHERE host_id = :hostId")
    suspend fun findById(hostId: String): HostEntity?

    /** 一次讀出全部（不需要持續觀察時用，例如批次的自動對應）。 */
    @Query("SELECT * FROM hosts ORDER BY COALESCE(last_connected_at, paired_at) DESC")
    suspend fun findAll(): List<HostEntity>

    @Query("SELECT * FROM hosts WHERE account_id = :accountId")
    suspend fun findByAccount(accountId: String): List<HostEntity>

    @Query("SELECT COUNT(*) FROM hosts")
    suspend fun count(): Int

    @Upsert
    suspend fun upsert(host: HostEntity)

    @Delete
    suspend fun delete(host: HostEntity)

    @Query("DELETE FROM hosts WHERE host_id = :hostId")
    suspend fun deleteById(hostId: String)

    @Query("UPDATE hosts SET last_connected_at = :at, last_address = COALESCE(:address, last_address) WHERE host_id = :hostId")
    suspend fun markConnected(hostId: String, at: Long, address: String?)

    /** 探索到主機時更新易變欄位，不動金鑰。 */
    @Query(
        "UPDATE hosts SET last_address = :address, system_version = :systemVersion, " +
            "last_running_app_name = :runningAppName WHERE host_id = :hostId",
    )
    suspend fun updateDiscovered(
        hostId: String,
        address: String?,
        systemVersion: String,
        runningAppName: String?,
    )

    @Query("UPDATE hosts SET nickname = :nickname WHERE host_id = :hostId")
    suspend fun updateNickname(hostId: String, nickname: String)

    @Query("UPDATE hosts SET account_id = :accountId WHERE host_id = :hostId")
    suspend fun updateAccount(hostId: String, accountId: String?)

    /** 寫入 PSN 主機識別碼與遠端遊玩狀態（07 §3.5）。 */
    @Query(
        "UPDATE hosts SET psn_device_uid = :uid, remote_play_enabled = :remotePlayEnabled " +
            "WHERE host_id = :hostId",
    )
    suspend fun updatePsnDevice(hostId: String, uid: ByteArray?, remotePlayEnabled: Boolean?)

    /**
     * 依 PSN 識別碼回寫「主機端有沒有開遠端遊玩」（10 §2 P1-9）。
     *
     * 條件用 `psn_device_uid` 而不是 `host_id`：呼叫端手上只有 PSN 回來的清單，
     * 「本地哪一台主機綁著這顆 uid」只有資料庫知道。沒有主機綁它時更新 0 列，無害。
     *
     * @return 實際更新的列數；0 代表這台 PSN 主機還沒對應到任何本地主機。
     */
    @Query("UPDATE hosts SET remote_play_enabled = :enabled WHERE psn_device_uid = :uid")
    suspend fun updateRemotePlayEnabledByDevice(uid: ByteArray, enabled: Boolean): Int

    /**
     * 清掉「其他」本地主機對這台 PSN 主機的綁定（10 §2 P1-10）。
     *
     * 遠端連線是拿 uid 去打洞的，兩台本地主機同時持有同一顆 uid 會讓首頁出現兩個看起來
     * 不同、實際連到同一台主機的遠端入口，而其中一台的區網金鑰是另一台的。
     * `remote_play_enabled` 一起清掉：那個值是跟著 uid 來的，留著就是孤兒資料。
     *
     * @return 被清掉的列數。
     */
    @Query(
        "UPDATE hosts SET psn_device_uid = NULL, remote_play_enabled = NULL " +
            "WHERE psn_device_uid = :uid AND host_id != :keepHostId",
    )
    suspend fun unlinkPsnDeviceExcept(uid: ByteArray, keepHostId: String): Int

    /**
     * 綁定唯一：先把別台的同一顆 uid 清掉，再寫進 [hostId]（10 §2 P1-10）。
     *
     * 兩句必須在同一個交易裡，否則中途失敗會留下「兩台都綁」或「兩台都沒綁」的狀態。
     * Room 的 `@Transaction` 只能標在有實作的方法上，所以包在 DAO 這一層而不是 repository。
     * 順序是先清後寫：反過來的話 `unlinkPsnDeviceExcept` 的 `host_id != :keepHostId`
     * 仍然安全，但先清能保證任何一刻都不會有兩列同時持有這顆 uid。
     */
    @Transaction
    suspend fun linkPsnDeviceExclusively(
        hostId: String,
        uid: ByteArray,
        remotePlayEnabled: Boolean?,
    ) {
        unlinkPsnDeviceExcept(uid = uid, keepHostId = hostId)
        updatePsnDevice(hostId = hostId, uid = uid, remotePlayEnabled = remotePlayEnabled)
    }
}
