package com.dylan.remotepad.core.data.prefs

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * 這支手機上 app 第一次安裝與最後一次更新的時刻（毫秒）。
 *
 * 取自 `PackageManager` 的 `firstInstallTime`／`lastUpdateTime`：全新安裝時兩者相等，
 * 之後每次更新只動 `lastUpdateTime`，解除安裝重裝才兩個一起重置。
 */
data class InstallTimes(
    val firstInstallMillis: Long,
    val lastUpdateMillis: Long,
)

/** 安裝時間的來源；抽成介面，[UiPreferencesImpl] 的預設主題判定才能在 JVM 單測。 */
fun interface InstallTimesSource {
    /** 問不到（`PackageManager` 丟例外）回 null。 */
    fun read(): InstallTimes?
}

/** 真實來源：問 `PackageManager`。只在偏好裡還沒有主題時被呼叫，一個行程最多一次。 */
class PackageInstallTimesSource @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : InstallTimesSource {

    override fun read(): InstallTimes? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        InstallTimes(firstInstallMillis = info.firstInstallTime, lastUpdateMillis = info.lastUpdateTime)
    }.getOrNull()
}
