package com.dylan.remotepad.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ControllerMappingDao {

    @Query("SELECT * FROM controller_mappings ORDER BY display_name ASC")
    fun observeAll(): Flow<List<ControllerMappingEntity>>

    @Query("SELECT * FROM controller_mappings WHERE device_key = :deviceKey")
    fun observeByKey(deviceKey: String): Flow<ControllerMappingEntity?>

    @Query("SELECT * FROM controller_mappings WHERE device_key = :deviceKey")
    suspend fun findByKey(deviceKey: String): ControllerMappingEntity?

    @Upsert
    suspend fun upsert(mapping: ControllerMappingEntity)

    @Delete
    suspend fun delete(mapping: ControllerMappingEntity)

    @Query("DELETE FROM controller_mappings WHERE device_key = :deviceKey")
    suspend fun deleteByKey(deviceKey: String)
}
