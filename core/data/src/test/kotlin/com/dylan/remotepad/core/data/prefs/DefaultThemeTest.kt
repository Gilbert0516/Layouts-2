package com.dylan.remotepad.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 沒選過主題時的預設（2026-11-16）：新安裝 Sunset、更新上來的既有使用者維持 HUD。
 *
 * 守三件事：判定規則本身、使用者選過的值永遠優先、判定結果會落盤，
 * 全新安裝的人之後更新也不會從 Sunset 翻回 HUD。
 */
class DefaultThemeTest {

    @Test
    fun `fresh install that was never updated gets sunset`() {
        assertEquals("sunset", defaultThemeFor(InstallTimes(firstInstallMillis = 1_000L, lastUpdateMillis = 1_000L)))
    }

    @Test
    fun `install updated from an older version keeps hud`() {
        assertEquals("hud", defaultThemeFor(InstallTimes(firstInstallMillis = 1_000L, lastUpdateMillis = 2_000L)))
    }

    @Test
    fun `unknown install times count as a fresh install`() {
        assertEquals("sunset", defaultThemeFor(null))
        // 系統時鐘被往回調過之類的怪值：不是「更新上來」，照新安裝
        assertEquals("sunset", defaultThemeFor(InstallTimes(firstInstallMillis = 2_000L, lastUpdateMillis = 1_000L)))
    }

    @Test
    fun `stored theme always wins and install times are never asked`() = runBlocking {
        val store = FakePreferencesStore(preferencesOf(PreferenceKeys.UI_THEME to "mecha"))
        val prefs = UiPreferencesImpl(
            store = store,
            installTimes = { error("選過主題就不該再問安裝時間") },
            io = Dispatchers.Unconfined,
        )

        assertEquals("mecha", prefs.theme.first())
        assertEquals("mecha", store.current[PreferenceKeys.UI_THEME])
    }

    @Test
    fun `first value is already the decided theme and gets persisted`() = runBlocking {
        val store = FakePreferencesStore()
        val prefs = UiPreferencesImpl(
            store = store,
            installTimes = { InstallTimes(firstInstallMillis = 1_000L, lastUpdateMillis = 1_000L) },
            io = Dispatchers.Unconfined,
        )

        // 落盤後 DataStore 會再吐一次，但值相同：整條流只該有一個 sunset，不能先 hud 再 sunset
        val emitted = withTimeoutOrNull(500L) { prefs.theme.take(2).toList() }
        assertNull(emitted, "落盤不該讓流多吐一個值")
        assertEquals("sunset", prefs.theme.first())
        assertEquals("sunset", store.current[PreferenceKeys.UI_THEME])
    }

    @Test
    fun `fresh install keeps sunset after a later app update`() = runBlocking {
        val store = FakePreferencesStore()
        UiPreferencesImpl(
            store = store,
            installTimes = { InstallTimes(firstInstallMillis = 1_000L, lastUpdateMillis = 1_000L) },
            io = Dispatchers.Unconfined,
        ).theme.first()

        // 下一個行程：app 更新過，lastUpdateTime 已晚於 firstInstallTime，但偏好裡已經固定成 sunset
        val afterUpdate = UiPreferencesImpl(
            store = store,
            installTimes = { InstallTimes(firstInstallMillis = 1_000L, lastUpdateMillis = 9_000L) },
            io = Dispatchers.Unconfined,
        )
        assertEquals("sunset", afterUpdate.theme.first())
    }

    @Test
    fun `existing user who never picked a theme is pinned to hud`() = runBlocking {
        val store = FakePreferencesStore(emptyPreferences())
        val prefs = UiPreferencesImpl(
            store = store,
            installTimes = { InstallTimes(firstInstallMillis = 1_000L, lastUpdateMillis = 2_000L) },
            io = Dispatchers.Unconfined,
        )

        assertEquals("hud", prefs.theme.first())
        assertEquals("hud", store.current[PreferenceKeys.UI_THEME])
    }
}

/** 記憶體裡的 DataStore：`edit` 走的就是 [updateData]，夠驗證讀寫順序。 */
private class FakePreferencesStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)

    val current: Preferences get() = state.value

    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val next = transform(state.value)
        state.value = next
        return next
    }
}
