package com.dylan.remotepad.core.data.db

import androidx.room.TypeConverter

/** Room 型別轉換；enum 一律以字串存，讀到未知值回預設值。 */
class Converters {

    @TypeConverter
    fun fromOrientation(value: LayoutOrientation): String = value.storageKey

    @TypeConverter
    fun toOrientation(value: String?): LayoutOrientation = LayoutOrientation.fromKey(value)
}
