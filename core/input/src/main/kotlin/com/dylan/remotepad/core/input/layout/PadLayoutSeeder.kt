package com.dylan.remotepad.core.input.layout

import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.data.repo.PadLayoutRepository
import com.dylan.remotepad.core.data.repo.PadLayout as StoredPadLayout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把內建佈局寫進 core-data（01 §4.2 六套預設），並在內建佈局改版時更新既有安裝。
 *
 * 兩個入口都只碰 `is_built_in = 1` 的列：使用者自己另存的佈局不會被覆蓋
 * （編輯器另存時就固定 builtIn = false）。
 */
@Singleton
class PadLayoutSeeder @Inject constructor(
    private val repository: PadLayoutRepository,
) {
    /** 種子（表是空的）＋既有安裝的內建佈局改版更新；回傳這次有沒有寫入種子。 */
    suspend fun seedOrRefresh(now: Long = System.currentTimeMillis()): Boolean {
        if (repository.count() == 0) {
            saveBuiltIn(now)
            return true
        }
        refreshBuiltInIfOutdated(now)
        return false
    }

    /** 內建佈局有更新時（版本或內容變動）重新寫入，保留使用者自己的佈局。 */
    suspend fun refreshBuiltIn(now: Long = System.currentTimeMillis()) {
        saveBuiltIn(now)
    }

    /**
     * 內建佈局的版本比現在這一版舊就重寫。
     *
     * 只比「內建那幾列的最小版本」：使用者自存的佈局是 0，不能拿它當判斷依據，
     * 否則每次啟動都會重寫一次（白做工，而且 updated_at 一直跳）。
     */
    private suspend fun refreshBuiltInIfOutdated(now: Long) {
        // null＝表裡只剩使用者自存的佈局、一列內建都沒有。以前這裡直接 return，內建佈局就再也補不回來：
        // 表不是空的所以不走種子，查不到版本所以不走更新。實機上串流頁因此只找得到編輯器另存的舊副本，
        // 鍵位停在 v1 座標，控制器頁卻退回程式碼裡的新座標，兩頁長得不一樣（實機回饋）。
        val stored = repository.builtInVersion()
        if (stored != null && stored >= BuiltInLayouts.BUILT_IN_VERSION) return
        saveBuiltIn(now)
    }

    private suspend fun saveBuiltIn(now: Long) {
        repository.saveAll(
            BuiltInLayouts.all.mapIndexed { index, layout ->
                layout.toStored(index, now, builtInVersion = BuiltInLayouts.BUILT_IN_VERSION)
            },
        )
    }
}

/** core-input 的佈局 → core-data 的儲存列。 */
fun PadLayout.toStored(
    sortOrder: Int,
    updatedAt: Long,
    builtIn: Boolean = true,
    builtInVersion: Int = 0,
): StoredPadLayout =
    StoredPadLayout(
        layoutId = id,
        name = name,
        orientation = if (orientation == PadOrientation.PORTRAIT) LayoutOrientation.PORTRAIT else LayoutOrientation.LANDSCAPE,
        isBuiltIn = builtIn,
        layoutJson = PadLayoutJson.encode(this),
        sortOrder = sortOrder,
        updatedAt = updatedAt,
        builtInVersion = builtInVersion,
    )

/** core-data 的儲存列 → core-input 的佈局；JSON 壞掉回 null。 */
fun StoredPadLayout.toPadLayout(): PadLayout? = PadLayoutJson.decode(layoutJson).getOrNull()
