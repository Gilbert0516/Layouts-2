package com.dylan.remotepad.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** 虛擬手柄佈局的方向；直橫向各自獨立一份（01 §4.2）。 */
enum class LayoutOrientation(val storageKey: String) {
    PORTRAIT("PORTRAIT"),
    LANDSCAPE("LANDSCAPE"),
    ;

    companion object {
        val DEFAULT: LayoutOrientation = LANDSCAPE

        /** 讀到未知值時回 [DEFAULT]。 */
        fun fromKey(key: String?): LayoutOrientation =
            entries.firstOrNull { it.storageKey == key } ?: DEFAULT
    }
}

/**
 * 一套虛擬手柄佈局（01 §4.2）。
 *
 * 佈局內容是 JSON，格式由 feature-controller 的編輯器定義；本模組只負責存取。
 */
@Entity(tableName = "pad_layouts")
data class PadLayoutEntity(
    /** UUID 字串。 */
    @PrimaryKey
    @ColumnInfo(name = "layout_id")
    val layoutId: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "orientation")
    val orientation: LayoutOrientation,

    /** 內建預設佈局不可刪除，只能另存為副本。 */
    @ColumnInfo(name = "is_built_in")
    val isBuiltIn: Boolean,

    @ColumnInfo(name = "layout_json")
    val layoutJson: String,

    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,

    /**
     * 內建佈局的內容版本（[com.dylan.remotepad.core.input.layout.BuiltInLayouts.BUILT_IN_VERSION]）。
     *
     * 使用者自己另存的佈局固定 0。啟動時比對這個欄位，比資料庫舊就把內建的那幾列重寫
     * 一次——沒有這個欄位的話，改 `BuiltInLayouts` 的座標對既有安裝完全無效，
     * 因為種子只在整張表是空的時候才寫（實機回饋 一-3）。
     */
    @ColumnInfo(name = "built_in_version", defaultValue = "0")
    val builtInVersion: Int = 0,
)
