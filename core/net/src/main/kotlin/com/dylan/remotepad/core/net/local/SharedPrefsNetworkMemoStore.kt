package com.dylan.remotepad.core.net.local

import android.content.Context
import com.dylan.remotepad.core.session.NetworkMemoStore

/**
 * core-session `NetworkMemoStore` 的 SharedPreferences 實作（UPnP 負面快取要跨重開機）。
 *
 * 不放進 core-data 的 DataStore 偏好：這是幾個「網路雜湊 → 時間戳」的快取，不是使用者設定，
 * 讀取發生在連線路徑上的同步判斷裡，SharedPreferences 的同步讀最合用；清掉也只是多探索一次。
 */
class SharedPrefsNetworkMemoStore(context: Context) : NetworkMemoStore {

    private val prefs = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    override fun read(name: String): Long? =
        if (prefs.contains(name)) prefs.getLong(name, 0L) else null

    override fun write(name: String, value: Long) {
        prefs.edit().putLong(name, value).apply()
    }

    override fun remove(name: String) {
        prefs.edit().remove(name).apply()
    }

    private companion object {
        const val FILE_NAME = "remote_network_memo"
    }
}
