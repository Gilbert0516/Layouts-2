package com.dylan.remotepad.core.input.layout

import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.db.PadLayoutDao
import com.dylan.remotepad.core.data.db.PadLayoutEntity
import com.dylan.remotepad.core.data.repo.PadLayoutRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 內建佈局的種子與改版更新（實機回饋 一-3）。
 *
 * 這三條是第一輪唯一沒有測試兜底的規則，而它正好在 `401d63b` 漏了一種情況、要靠 `5a16a83`
 * 才補回來（表裡只剩使用者自存的佈局時再也補不回內建）。
 *
 * 用假的 DAO 而不是假的 repository：`PadLayoutRepository` 是 final class，但它唯一的依賴
 * `PadLayoutDao` 是介面，所以把假物件放在那一層就能用真的 repository，連 `withContext(io)`
 * 那一段也一起測到。`core:data` 不必為了測試改成 interface。
 */
class PadLayoutSeederTest {

    /** 記憶體版 DAO：只實作 seeder 用得到的四個方法，其餘不該被呼叫。 */
    private class FakeDao(initial: List<PadLayoutEntity> = emptyList()) : PadLayoutDao {
        val rows = LinkedHashMap<String, PadLayoutEntity>()
        var upsertAllCalls = 0

        init {
            initial.forEach { rows[it.layoutId] = it }
        }

        override suspend fun count(): Int = rows.size

        override suspend fun builtInVersion(): Int? =
            rows.values.filter { it.isBuiltIn }.minOfOrNull { it.builtInVersion }

        override suspend fun upsertAll(layouts: List<PadLayoutEntity>) {
            upsertAllCalls++
            layouts.forEach { rows[it.layoutId] = it }
        }

        override suspend fun upsert(layout: PadLayoutEntity) {
            rows[layout.layoutId] = layout
        }

        override fun observeAll(): Flow<List<PadLayoutEntity>> = flowOf(rows.values.toList())
        override fun observeByOrientation(orientation: LayoutOrientation): Flow<List<PadLayoutEntity>> =
            flowOf(rows.values.filter { it.orientation == orientation })

        override fun observeById(layoutId: String): Flow<PadLayoutEntity?> = flowOf(rows[layoutId])
        override suspend fun findById(layoutId: String): PadLayoutEntity? = rows[layoutId]
        override suspend fun delete(layout: PadLayoutEntity) {
            rows.remove(layout.layoutId)
        }

        override suspend fun deleteById(layoutId: String) {
            if (rows[layoutId]?.isBuiltIn == false) rows.remove(layoutId)
        }

        override suspend fun updateSortOrder(layoutId: String, sortOrder: Int, updatedAt: Long) {
            rows[layoutId] = rows.getValue(layoutId).copy(sortOrder = sortOrder, updatedAt = updatedAt)
        }
    }

    private fun seeder(dao: FakeDao) =
        PadLayoutSeeder(PadLayoutRepository(dao, Dispatchers.Unconfined))

    /** 內建列的版本落後就整組重寫；使用者自存的那一列不動。 */
    @Test
    fun `outdated built-ins are rewritten`() = runBlocking {
        val dao = FakeDao(
            BuiltInLayouts.all.mapIndexed { index, layout ->
                layout.toStored(index, updatedAt = 1L, builtInVersion = BuiltInLayouts.BUILT_IN_VERSION - 1).toEntity()
            } + userFork(),
        )

        val seeded = seeder(dao).seedOrRefresh(now = 99L)

        assertEquals(false, seeded, "表不是空的，不該走種子路徑")
        assertEquals(1, dao.upsertAllCalls)
        assertEquals(
            BuiltInLayouts.BUILT_IN_VERSION,
            dao.rows.getValue(BuiltInLayouts.STANDARD_LANDSCAPE).builtInVersion,
        )
        // 版本已經是最新之後再跑一次不該再寫（updated_at 不該每次啟動都跳）
        seeder(dao).seedOrRefresh(now = 100L)
        assertEquals(1, dao.upsertAllCalls)
    }

    /**
     * 表裡一列內建都沒有（`builtInVersion()` 回 null）時要補種。
     *
     * 這正是 `401d63b` 的漏：表不是空的所以不走種子、查不到版本所以不走更新，
     * 於是內建佈局再也補不回來，兩個沉浸頁畫出不一樣的鍵位（`5a16a83` 修）。
     */
    @Test
    fun `missing built-ins are re-seeded`() = runBlocking {
        val dao = FakeDao(listOf(userFork()))

        val seeded = seeder(dao).seedOrRefresh(now = 42L)

        assertEquals(false, seeded)
        assertEquals(1, dao.upsertAllCalls)
        assertNotNull(dao.rows[BuiltInLayouts.STANDARD_LANDSCAPE])
        assertEquals(BuiltInLayouts.BUILT_IN_VERSION, dao.rows.getValue(BuiltInLayouts.STANDARD_LANDSCAPE).builtInVersion)
    }

    /** 使用者另存的佈局（`isBuiltIn = false`、自己的 id）永遠不被覆寫。 */
    @Test
    fun `user forks survive a refresh`() = runBlocking {
        val dao = FakeDao(
            BuiltInLayouts.all.mapIndexed { index, layout ->
                layout.toStored(index, updatedAt = 1L, builtInVersion = BuiltInLayouts.BUILT_IN_VERSION - 1).toEntity()
            } + userFork(),
        )

        seeder(dao).seedOrRefresh(now = 99L)

        val fork = dao.rows.getValue(USER_FORK_ID)
        assertEquals("My layout", fork.name)
        assertEquals(1L, fork.updatedAt, "使用者的佈局不該被改寫時間戳")
        assertEquals(0, fork.builtInVersion)
        assertTrue(dao.rows.size > BuiltInLayouts.all.size, "內建與 fork 應該並存")
    }

    /** 空表走種子路徑，回 true。 */
    @Test
    fun `empty table is seeded`() = runBlocking {
        val dao = FakeDao()

        assertEquals(true, seeder(dao).seedOrRefresh(now = 7L))
        assertEquals(BuiltInLayouts.all.size, dao.rows.size)
    }

    private fun userFork(): PadLayoutEntity = PadLayoutEntity(
        layoutId = USER_FORK_ID,
        name = "My layout",
        orientation = LayoutOrientation.LANDSCAPE,
        isBuiltIn = false,
        layoutJson = PadLayoutJson.encode(BuiltInLayouts.standardLandscape()),
        sortOrder = 99,
        updatedAt = 1L,
        builtInVersion = 0,
    )

    private fun com.dylan.remotepad.core.data.repo.PadLayout.toEntity(): PadLayoutEntity = PadLayoutEntity(
        layoutId = layoutId,
        name = name,
        orientation = orientation,
        isBuiltIn = isBuiltIn,
        layoutJson = layoutJson,
        sortOrder = sortOrder,
        updatedAt = updatedAt,
        builtInVersion = builtInVersion,
    )

    private companion object {
        const val USER_FORK_ID = "user.fork.1"
    }
}
