package com.dylan.remotepad.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一支實體手柄的按鍵映射（01 §4.2）。
 *
 * 映射內容是 JSON，格式由 core-input 定義；本模組只負責存取。
 */
@Entity(tableName = "controller_mappings")
data class ControllerMappingEntity(
    /** `vendorId:productId`，十進位。 */
    @PrimaryKey
    @ColumnInfo(name = "device_key")
    val deviceKey: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "mapping_json")
    val mappingJson: String,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)
