package com.dylan.remotepad.core.data.repo

import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.db.PadLayoutDao
import com.dylan.remotepad.core.data.db.PadLayoutEntity
import com.dylan.remotepad.core.data.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 一套虛擬手柄佈局；[layoutJson] 的格式由 feature-controller 定義。 */
data class PadLayout(
    val layoutId: String,
    val name: String,
    val orientation: LayoutOrientation,
    val isBuiltIn: Boolean,
    val layoutJson: String,
    val sortOrder: Int,
    val updatedAt: Long,
    /** 內建佈局的內容版本；使用者自存的佈局為 0。 */
    val builtInVersion: Int = 0,
)

@Singleton
class PadLayoutRepository @Inject constructor(
    private val dao: PadLayoutDao,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {

    fun observeLayouts(): Flow<List<PadLayout>> =
        dao.observeAll().map { list -> list.map(PadLayoutEntity::toModel) }.flowOn(io)

    fun observeLayouts(orientation: LayoutOrientation): Flow<List<PadLayout>> =
        dao.observeByOrientation(orientation).map { list -> list.map(PadLayoutEntity::toModel) }.flowOn(io)

    fun observeLayout(layoutId: String): Flow<PadLayout?> =
        dao.observeById(layoutId).map { it?.toModel() }.flowOn(io)

    suspend fun load(layoutId: String): PadLayout? = withContext(io) { dao.findById(layoutId)?.toModel() }

    suspend fun count(): Int = withContext(io) { dao.count() }

    /** 內建佈局目前的最小版本；沒有任何內建佈局時回 null。 */
    suspend fun builtInVersion(): Int? = withContext(io) { dao.builtInVersion() }

    suspend fun save(layout: PadLayout) = withContext(io) { dao.upsert(layout.toEntity()) }

    suspend fun saveAll(layouts: List<PadLayout>) =
        withContext(io) { dao.upsertAll(layouts.map(PadLayout::toEntity)) }

    /** 內建佈局刪不掉，DAO 層已擋。 */
    suspend fun delete(layoutId: String) = withContext(io) { dao.deleteById(layoutId) }

    suspend fun reorder(layoutIds: List<String>, updatedAt: Long = System.currentTimeMillis()) =
        withContext(io) {
            layoutIds.forEachIndexed { index, id -> dao.updateSortOrder(id, index, updatedAt) }
        }
}

private fun PadLayoutEntity.toModel(): PadLayout = PadLayout(
    layoutId = layoutId,
    name = name,
    orientation = orientation,
    isBuiltIn = isBuiltIn,
    layoutJson = layoutJson,
    sortOrder = sortOrder,
    updatedAt = updatedAt,
    builtInVersion = builtInVersion,
)

private fun PadLayout.toEntity(): PadLayoutEntity = PadLayoutEntity(
    layoutId = layoutId,
    name = name,
    orientation = orientation,
    isBuiltIn = isBuiltIn,
    layoutJson = layoutJson,
    sortOrder = sortOrder,
    updatedAt = updatedAt,
    builtInVersion = builtInVersion,
)
