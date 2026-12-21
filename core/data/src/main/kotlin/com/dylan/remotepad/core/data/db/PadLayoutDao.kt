package com.dylan.remotepad.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PadLayoutDao {

    @Query("SELECT * FROM pad_layouts ORDER BY sort_order ASC, updated_at DESC")
    fun observeAll(): Flow<List<PadLayoutEntity>>

    @Query("SELECT * FROM pad_layouts WHERE orientation = :orientation ORDER BY sort_order ASC, updated_at DESC")
    fun observeByOrientation(orientation: LayoutOrientation): Flow<List<PadLayoutEntity>>

    @Query("SELECT * FROM pad_layouts WHERE layout_id = :layoutId")
    fun observeById(layoutId: String): Flow<PadLayoutEntity?>

    @Query("SELECT * FROM pad_layouts WHERE layout_id = :layoutId")
    suspend fun findById(layoutId: String): PadLayoutEntity?

    @Query("SELECT COUNT(*) FROM pad_layouts")
    suspend fun count(): Int

    /** 內建佈局目前的最小版本；沒有任何內建佈局時回 null。 */
    @Query("SELECT MIN(built_in_version) FROM pad_layouts WHERE is_built_in = 1")
    suspend fun builtInVersion(): Int?

    @Upsert
    suspend fun upsert(layout: PadLayoutEntity)

    @Upsert
    suspend fun upsertAll(layouts: List<PadLayoutEntity>)

    @Delete
    suspend fun delete(layout: PadLayoutEntity)

    /** 內建佈局不給刪。 */
    @Query("DELETE FROM pad_layouts WHERE layout_id = :layoutId AND is_built_in = 0")
    suspend fun deleteById(layoutId: String)

    @Query("UPDATE pad_layouts SET sort_order = :sortOrder, updated_at = :updatedAt WHERE layout_id = :layoutId")
    suspend fun updateSortOrder(layoutId: String, sortOrder: Int, updatedAt: Long)
}
