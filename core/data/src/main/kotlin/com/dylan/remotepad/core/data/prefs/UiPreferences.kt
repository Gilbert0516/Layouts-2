package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.dylan.remotepad.core.data.di.IoDispatcher
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 主題偏好（05 §11.2）。
 *
 * 這裡只存字串 key，不認識主題 enum，core-data 才不必依賴 core-ui。
 *
 * 沒選過主題的人用哪一套看安裝來源（2026-11-16）：這版之後全新安裝的是 Sunset，
 * 從舊版更新上來的維持 HUD，規則在 [defaultThemeFor]。判定結果第一次用到時寫進偏好，
 * 之後就跟使用者自己選的一樣，不再重判。
 */
interface UiPreferences {
    /**
     * 目前主題的 key。偏好沒存時，流出來的第一個值就是判定後的那一套，
     * 不會先吐 HUD 再改成 Sunset（MainActivity 的 splash 靠這點擋首幀跳色，docs/14 §5.2）。
     */
    val theme: Flow<String>

    suspend fun setTheme(key: String)

    companion object {
        /** 從舊版更新上來、沒選過主題的人：維持更新前的預設 HUD。 */
        const val LEGACY_DEFAULT_THEME: String = "hud"

        /** 這版之後全新安裝、沒選過主題的人。 */
        const val NEW_INSTALL_DEFAULT_THEME: String = "sunset"
    }
}

@Singleton
class UiPreferencesImpl @Inject constructor(
    private val store: DataStore<Preferences>,
    private val installTimes: InstallTimesSource,
    @param:IoDispatcher io: CoroutineDispatcher,
) : UiPreferences {

    /** 落盤判定結果用；不跟著收流的頁面或 ViewModel 一起被取消。 */
    private val scope = CoroutineScope(SupervisorJob() + io)

    /**
     * 偏好沒存時的那一套。整個行程只判一次：MainActivity、設定頁、小工具設定頁同時在收，
     * 拿到的一定是同一個值，落盤前後也不會變。
     * 第一次取值在收流端的執行緒上問 PackageManager，只發生在偏好裡還沒有主題的那次冷啟動。
     */
    private val fallbackTheme: String by lazy { defaultThemeFor(installTimes.read()) }

    private val fallbackPersisting = AtomicBoolean(false)

    override val theme: Flow<String> = store.data.map { prefs ->
        prefs[PreferenceKeys.UI_THEME] ?: fallbackTheme.also(::persistFallback)
    }.distinctUntilChanged()

    override suspend fun setTheme(key: String) {
        store.edit { it[PreferenceKeys.UI_THEME] = key }
    }

    /**
     * 把判定結果固定進偏好。不存的話，全新安裝的人第一次更新後 lastUpdateTime 就晚於
     * firstInstallTime，主題會從 Sunset 翻回 HUD。
     * 非同步寫：流的值已經是 [fallbackTheme]，寫完 DataStore 再吐一次同值，被 distinctUntilChanged 吃掉。
     */
    private fun persistFallback(key: String) {
        if (!fallbackPersisting.compareAndSet(false, true)) return
        scope.launch {
            runCatching {
                // 只補空位：落盤前使用者剛好自己選了一套，就以他選的為準
                store.edit { if (it[PreferenceKeys.UI_THEME] == null) it[PreferenceKeys.UI_THEME] = key }
            }.onFailure { fallbackPersisting.set(false) }
        }
    }
}

/**
 * 沒選過主題時用哪一套（2026-11-16）。
 *
 * - 安裝與最後更新時刻相等＝全新安裝、還沒更新過：Sunset。
 * - 最後更新晚於安裝＝從舊版更新上來的既有使用者：維持 HUD。
 * - 問不到安裝時間：當成全新安裝。
 *
 * 既有使用者清除資料後偏好沒了，會照同一條規則重判，多半落在 HUD，這是接受的結果。
 */
internal fun defaultThemeFor(times: InstallTimes?): String = when {
    times == null -> UiPreferences.NEW_INSTALL_DEFAULT_THEME
    times.lastUpdateMillis > times.firstInstallMillis -> UiPreferences.LEGACY_DEFAULT_THEME
    else -> UiPreferences.NEW_INSTALL_DEFAULT_THEME
}
