package com.dylan.remotepad.feature.hosts.account

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.repo.AccountLoginMethod
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** 兩層路徑選擇器的順序與可用性（docs/16 §1.2）。 */
class AccountPathAvailabilityTest {

    /** 順序是「最少操作步數優先」，不是 enum 的宣告順序碰巧對上。 */
    @Test
    fun ordersByFewestSteps() {
        assertEquals(
            listOf(
                AccountPath.EMBEDDED,
                AccountPath.BROWSER,
                AccountPath.ACCOUNT_ID,
                AccountPath.ONLINE_ID,
            ),
            AccountPathAvailability.of(onlineIdAllowed = true, onlineIdLookupEnabled = true),
        )
    }

    /** 不可用的路徑不會消失，只會沉到後面——消失了使用者會以為自己記錯。 */
    @Test
    fun keepsUnavailablePathsButSinksThem() {
        val paths = AccountPathAvailability.of(onlineIdAllowed = false, onlineIdLookupEnabled = true)
        assertTrue(AccountPath.ONLINE_ID in paths, "灰掉的路徑也要留在清單裡")
        assertEquals(AccountPath.ONLINE_ID, paths.last())
        assertFalse(AccountPathAvailability.isEnabled(AccountPath.ONLINE_ID, onlineIdAllowed = false))
        assertTrue(AccountPathAvailability.isEnabled(AccountPath.ONLINE_ID, onlineIdAllowed = true))
    }

    /** 其他三條與主機型號無關，任何情況都可用。 */
    @Test
    fun otherPathsAreAlwaysEnabled() {
        listOf(AccountPath.EMBEDDED, AccountPath.BROWSER, AccountPath.ACCOUNT_ID).forEach { path ->
            assertTrue(AccountPathAvailability.isEnabled(path, onlineIdAllowed = false), "$path 不該被灰掉")
            assertTrue(AccountPathAvailability.isEnabled(path, onlineIdAllowed = true), "$path 不該被灰掉")
        }
    }

    @Test
    fun splitsIntoTwoGroups() {
        assertEquals(
            listOf(AccountPath.EMBEDDED, AccountPath.BROWSER),
            AccountPathAvailability.of(PickerGroup.SIGN_IN, onlineIdAllowed = true, onlineIdLookupEnabled = true),
        )
        assertEquals(
            listOf(AccountPath.ACCOUNT_ID, AccountPath.ONLINE_ID),
            AccountPathAvailability.of(PickerGroup.LOCAL, onlineIdAllowed = true, onlineIdLookupEnabled = true),
        )
        // 兩群加起來就是全部，不能有路徑掉在選擇器外面
        assertEquals(
            AccountPathAvailability.of(onlineIdAllowed = true, onlineIdLookupEnabled = true).toSet(),
            (
                AccountPathAvailability.of(PickerGroup.SIGN_IN, onlineIdAllowed = true, onlineIdLookupEnabled = true) +
                    AccountPathAvailability.of(PickerGroup.LOCAL, onlineIdAllowed = true, onlineIdLookupEnabled = true)
                ).toSet(),
        )
    }

    /** 推薦只給會登入 PSN 的路徑：本地路徑拿不到 token，推薦它等於把人導進死路。 */
    @Test
    fun recommendsFewestStepSignInPath() {
        assertEquals(AccountPath.EMBEDDED, AccountPathAvailability.recommended(onlineIdAllowed = true, onlineIdLookupEnabled = true))
        assertEquals(AccountPath.EMBEDDED, AccountPathAvailability.recommended(onlineIdAllowed = false, onlineIdLookupEnabled = true))
    }

    /**
     * 遠端開關關掉時 Online ID 整張卡不出現（27 A2）。
     *
     * 和「世代不能用」反過來：那條規則留著卡說明原因，服務掛了是對誰都不能用，留著只是多一個點了會失敗的選項。
     */
    @Test
    fun dropsOnlineIdWhenLookupIsSwitchedOff() {
        listOf(true, false).forEach { allowed ->
            val paths = AccountPathAvailability.of(onlineIdAllowed = allowed, onlineIdLookupEnabled = false)
            assertFalse(AccountPath.ONLINE_ID in paths, "onlineIdAllowed=$allowed")
            assertEquals(listOf(AccountPath.EMBEDDED, AccountPath.BROWSER, AccountPath.ACCOUNT_ID), paths)
            assertEquals(
                listOf(AccountPath.ACCOUNT_ID),
                AccountPathAvailability.of(PickerGroup.LOCAL, allowed, onlineIdLookupEnabled = false),
            )
            assertEquals(
                listOf(AccountPath.EMBEDDED, AccountPath.BROWSER),
                AccountPathAvailability.of(PickerGroup.SIGN_IN, allowed, onlineIdLookupEnabled = false),
            )
        }
        assertFalse(AccountPathAvailability.isOffered(AccountPath.ONLINE_ID, onlineIdLookupEnabled = false))
        assertTrue(AccountPathAvailability.isOffered(AccountPath.ONLINE_ID, onlineIdLookupEnabled = true))
        listOf(AccountPath.EMBEDDED, AccountPath.BROWSER, AccountPath.ACCOUNT_ID).forEach { path ->
            assertTrue(AccountPathAvailability.isOffered(path, onlineIdLookupEnabled = false), "$path 不該被收掉")
        }
    }

    /** 開關只決定 Online ID 出不出現，推薦路徑不能跟著變。 */
    @Test
    fun lookupSwitchDoesNotChangeRecommendation() {
        listOf(true, false).forEach { allowed ->
            listOf(true, false).forEach { enabled ->
                assertEquals(
                    AccountPath.EMBEDDED,
                    AccountPathAvailability.recommended(onlineIdAllowed = allowed, onlineIdLookupEnabled = enabled),
                    "onlineIdAllowed=$allowed onlineIdLookupEnabled=$enabled",
                )
            }
        }
    }

    /** 開關讀的是 Remote Config，預設關；讀取出錯也當成關。 */
    @Test
    fun readsLookupSwitchFromRemoteConfig() {
        assertFalse(AppRemoteConfig.Defaults.onlineIdLookupEnabled())
        assertTrue(fakeConfig(mapOf(RemoteConfigKeys.ONLINE_ID_LOOKUP_ENABLED to true)).onlineIdLookupEnabled())
        assertFalse(fakeConfig(mapOf(RemoteConfigKeys.ONLINE_ID_LOOKUP_ENABLED to false)).onlineIdLookupEnabled())
        val broken = object : AppRemoteConfig by AppRemoteConfig.Defaults {
            override fun boolean(key: String, default: Boolean): Boolean = error("not initialised")
        }
        assertFalse(broken.onlineIdLookupEnabled())
    }

    private fun fakeConfig(values: Map<String, Boolean>): AppRemoteConfig =
        object : AppRemoteConfig by AppRemoteConfig.Defaults {
            override fun boolean(key: String, default: Boolean): Boolean = values[key] ?: default
        }

    /** 只有登入類的路徑需要連外網；手打 Account ID 純本地轉碼。 */
    @Test
    fun marksNetworkNeeds() {
        assertTrue(AccountPath.EMBEDDED.needsNetwork)
        assertTrue(AccountPath.BROWSER.needsNetwork)
        assertTrue(AccountPath.ONLINE_ID.needsNetwork)
        assertFalse(AccountPath.ACCOUNT_ID.needsNetwork)
    }

    /**
     * 路徑與資料庫的 `login_method` 以 key 互轉。
     *
     * 這一條看起來瑣碎，但它守的是「過期重登走原路徑」：對不上就會把人送回錯的路徑，
     * 而且只有既有使用者才會遇到。
     */
    @Test
    fun mapsToAndFromLoginMethod() {
        AccountPath.entries.forEach { path ->
            assertEquals(path.key, path.loginMethod.key)
            assertEquals(path, AccountPath.of(path.loginMethod))
        }
        assertEquals(AccountLoginMethod.ACCOUNT_ID, AccountPath.ACCOUNT_ID.loginMethod)
        // 舊資料沒有這一欄；呼叫端自己決定預設走哪一條，這裡不能偷偷給一個
        assertNull(AccountPath.of(null))
        assertNull(AccountLoginMethod.fromKey("app_approval"))
    }
}
