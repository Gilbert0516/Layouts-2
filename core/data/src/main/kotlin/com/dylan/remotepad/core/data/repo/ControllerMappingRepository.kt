package com.dylan.remotepad.core.data.repo

import com.dylan.remotepad.core.data.db.ControllerMappingDao
import com.dylan.remotepad.core.data.db.ControllerMappingEntity
import com.dylan.remotepad.core.data.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 一支手柄的映射；[mappingJson] 的格式由 core-input 定義。 */
data class ControllerMapping(
    val deviceKey: String,
    val displayName: String,
    val mappingJson: String,
    val updatedAt: Long,
) {
    companion object {
        /** 以裝置的 vendor 與 product id 組出主鍵。 */
        fun deviceKey(vendorId: Int, productId: Int): String = "$vendorId:$productId"
    }
}

@Singleton
class ControllerMappingRepository @Inject constructor(
    private val dao: ControllerMappingDao,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {

    fun observeMappings(): Flow<List<ControllerMapping>> =
        dao.observeAll().map { list -> list.map(ControllerMappingEntity::toModel) }.flowOn(io)

    fun observeMapping(deviceKey: String): Flow<ControllerMapping?> =
        dao.observeByKey(deviceKey).map { it?.toModel() }.flowOn(io)

    suspend fun load(deviceKey: String): ControllerMapping? =
        withContext(io) { dao.findByKey(deviceKey)?.toModel() }

    suspend fun save(mapping: ControllerMapping) = withContext(io) {
        dao.upsert(
            ControllerMappingEntity(
                deviceKey = mapping.deviceKey,
                displayName = mapping.displayName,
                mappingJson = mapping.mappingJson,
                updatedAt = mapping.updatedAt,
            ),
        )
    }

    suspend fun delete(deviceKey: String) = withContext(io) { dao.deleteByKey(deviceKey) }
}

private fun ControllerMappingEntity.toModel(): ControllerMapping = ControllerMapping(
    deviceKey = deviceKey,
    displayName = displayName,
    mappingJson = mappingJson,
    updatedAt = updatedAt,
)
