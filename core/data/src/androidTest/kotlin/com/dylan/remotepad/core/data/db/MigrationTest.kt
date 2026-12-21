package com.dylan.remotepad.core.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room v1 → v2 的 migration 測試（07 §8）。
 *
 * 這條測試守的是一個高後果的失敗：migration 寫壞會清掉使用者所有已配對主機與金鑰，
 * 而症狀只在**既有使用者**的裝置上出現，開發機永遠看不到。07 §13 的風險表把它列為
 * 「高（後果嚴重）」，對策就是這條測試加上絕不用 destructive fallback。
 *
 * 這不是 JVM 單測：`MigrationTestHelper` 需要 instrumentation，跑法是真機或模擬器
 * `./gradlew :core:data:connectedDebugAndroidTest`。
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        RemotePadDatabase::class.java,
    )

    /**
     * v1 的使用者升級後：已配對主機原封不動、舊 token 還在、
     * 三個新欄位拿到正確的預設值（refresh token 為 NULL、`token_has_duid` 為 0）。
     */
    @Test
    fun migrate1To2_keepsExistingHostsAndAccounts() {
        helper.createDatabase(TEST_DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (host_id, nickname, target, is_ps5, server_mac, last_address, " +
                    "system_version, regist_key_cipher, regist_key_iv, rp_key_cipher, rp_key_iv, " +
                    "rp_key_type, console_pin, account_id, paired_at, last_connected_at, " +
                    "last_running_app_name) VALUES (" +
                    "'host-1', 'Living room', 1, 1, X'010203040506', '192.168.1.20', '08000000', " +
                    "X'0A', X'0B', X'0C', X'0D', 1, 1234, 'acc-1', 1700000000000, 1700000001000, NULL)",
            )
            db.execSQL(
                "INSERT INTO accounts (account_id, online_id, token_cipher, token_iv, " +
                    "token_expires_at, created_at) VALUES (" +
                    "'acc-1', 'player', X'0E', X'0F', 1700000002000, 1700000000000)",
            )
        }

        // validateDroppedTables = true：Room 會拿 schemas/2.json 驗證 migrate 完的 schema
        val db = helper.runMigrationsAndValidate(TEST_DB, 2, true, RemotePadDatabase.MIGRATION_1_2)

        // 已配對主機必須原封不動（07 §15.2 回歸路徑第 2 條）
        db.query("SELECT nickname, regist_key_cipher, paired_at FROM hosts WHERE host_id = 'host-1'")
            .use { cursor ->
                assertTrue("hosts 的資料列不見了", cursor.moveToFirst())
                assertEquals("Living room", cursor.getString(0))
                assertEquals(0x0A, cursor.getInt(1))
                assertEquals(1700000000000L, cursor.getLong(2))
                assertFalse("不該多出資料列", cursor.moveToNext())
            }

        // 舊帳號：token 留著，三欄都是「升級後才有的預設值」
        db.query(
            "SELECT token_cipher, refresh_token_cipher, refresh_token_iv, token_has_duid " +
                "FROM accounts WHERE account_id = 'acc-1'",
        ).use { cursor ->
            assertTrue("accounts 的資料列不見了", cursor.moveToFirst())
            assertEquals("舊 token 被動到了", 0x0E, cursor.getInt(0))
            assertTrue("refresh token 應該還是空的", cursor.isNull(1))
            assertTrue("refresh token IV 應該還是空的", cursor.isNull(2))
            assertEquals(
                "既有帳號的 token 都是在加入 duid 之前授權的，必須標成 0",
                0,
                cursor.getInt(3),
            )
        }
    }

    /**
     * 一次從 v1 升到最新版：新安裝以外唯一會走的長路徑，也是「已配對主機不能不見」的保證。
     *
     * 這條測試會在每次加版本時跟著更新，所以它同時是「有沒有忘記把新 migration 加進
     * DataModule」的守門員——漏加的症狀是使用者一開 app 就崩在 Room 的 schema 檢查上。
     */
    @Test
    fun migrate1ToLatest_keepsHosts() {
        helper.createDatabase(TEST_DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (host_id, nickname, target, is_ps5, server_mac, last_address, " +
                    "system_version, regist_key_cipher, regist_key_iv, rp_key_cipher, rp_key_iv, " +
                    "rp_key_type, console_pin, account_id, paired_at, last_connected_at, " +
                    "last_running_app_name) VALUES (" +
                    "'host-1', 'Living room', 1, 1, X'010203040506', '192.168.1.20', '08000000', " +
                    "X'0A', X'0B', X'0C', X'0D', 1, 0, NULL, 1700000000000, NULL, NULL)",
            )
        }

        val db = helper.runMigrationsAndValidate(
            TEST_DB,
            RemotePadDatabase.LATEST_VERSION,
            true,
            RemotePadDatabase.MIGRATION_1_2,
            RemotePadDatabase.MIGRATION_2_3,
            RemotePadDatabase.MIGRATION_3_4,
            RemotePadDatabase.MIGRATION_4_5,
        )

        db.query("SELECT nickname, psn_device_uid, remote_play_enabled FROM hosts").use { cursor ->
            assertTrue("hosts 的資料列不見了", cursor.moveToFirst())
            assertEquals("Living room", cursor.getString(0))
            assertTrue("還沒對應過 PSN 主機，應該是 NULL", cursor.isNull(1))
            assertTrue("還不知道遠端遊玩狀態，應該是 NULL", cursor.isNull(2))
            assertFalse(cursor.moveToNext())
        }
    }

    /**
     * v3 → v4：佈局表補上內建版本，既有（舊版內建或使用者自存）佈局都拿到 0。
     *
     * 0 代表「比現在的 BuiltInLayouts.BUILT_IN_VERSION 舊」，下次啟動時種子會把
     * `is_built_in = 1` 的列重寫一次；這一條守住的是「既有安裝拿得到新座標」（一-3）。
     */
    @Test
    fun migrate3To4_addsBuiltInVersion() {
        helper.createDatabase(TEST_DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO pad_layouts (layout_id, name, orientation, is_built_in, layout_json, " +
                    "sort_order, updated_at) VALUES (" +
                    "'builtin.standard.landscape', 'Standard', 0, 1, '{}', 0, 1700000000000)",
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 2, true, RemotePadDatabase.MIGRATION_1_2).close()
        helper.runMigrationsAndValidate(TEST_DB, 3, true, RemotePadDatabase.MIGRATION_2_3).close()
        val db = helper.runMigrationsAndValidate(TEST_DB, 4, true, RemotePadDatabase.MIGRATION_3_4)

        db.query("SELECT built_in_version, is_built_in FROM pad_layouts").use { cursor ->
            assertTrue("既有佈局不見了", cursor.moveToFirst())
            assertEquals("舊版佈局的版本應該是 0（會被種子判定為過期）", 0, cursor.getInt(0))
            assertEquals(1, cursor.getInt(1))
            assertFalse(cursor.moveToNext())
        }
    }

    /**
     * v4 → v5：帳號表補上 `login_method`，既有帳號的 token 原封不動、新欄位是 NULL。
     *
     * NULL 是有意義的值，不是遺漏：上層把它當成瀏覽器路徑（M1 上架時的建議路徑），
     * 過期重登時才知道要把人送回哪一條（docs/16 §1.2、09 二-4）。
     */
    @Test
    fun migrate4To5_addsLoginMethod() {
        helper.createDatabase(TEST_DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO accounts (account_id, online_id, token_cipher, token_iv, " +
                    "token_expires_at, created_at) VALUES (" +
                    "'acc-5', 'player5', X'AA', X'BB', 1700000002000, 1700000000000)",
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 2, true, RemotePadDatabase.MIGRATION_1_2).close()
        helper.runMigrationsAndValidate(TEST_DB, 3, true, RemotePadDatabase.MIGRATION_2_3).close()
        helper.runMigrationsAndValidate(TEST_DB, 4, true, RemotePadDatabase.MIGRATION_3_4).close()
        val db = helper.runMigrationsAndValidate(TEST_DB, 5, true, RemotePadDatabase.MIGRATION_4_5)

        db.query(
            "SELECT token_cipher, token_has_duid, login_method FROM accounts WHERE account_id = 'acc-5'",
        ).use { cursor ->
            assertTrue("accounts 的資料列不見了", cursor.moveToFirst())
            assertEquals("舊 token 被動到了", 0xAA, cursor.getInt(0))
            assertEquals(0, cursor.getInt(1))
            assertTrue("沒記錄過路徑的帳號應該是 NULL", cursor.isNull(2))
            assertFalse("不該多出資料列", cursor.moveToNext())
        }
    }

    /** v2 → v3：主機表補兩欄，既有主機原封不動且兩欄為 NULL。 */
    @Test
    fun migrate2To3_addsPsnColumns() {
        helper.createDatabase(TEST_DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (host_id, nickname, target, is_ps5, server_mac, last_address, " +
                    "system_version, regist_key_cipher, regist_key_iv, rp_key_cipher, rp_key_iv, " +
                    "rp_key_type, console_pin, account_id, paired_at, last_connected_at, " +
                    "last_running_app_name) VALUES (" +
                    "'host-2', 'Bedroom', 1, 0, X'0A0B0C0D0E0F', NULL, '08000000', " +
                    "X'01', X'02', X'03', X'04', 1, 0, NULL, 1700000000000, NULL, NULL)",
            )
        }

        // 先升到 v2，再單獨驗 2 → 3
        helper.runMigrationsAndValidate(TEST_DB, 2, true, RemotePadDatabase.MIGRATION_1_2).close()
        val db = helper.runMigrationsAndValidate(TEST_DB, 3, true, RemotePadDatabase.MIGRATION_2_3)

        db.query("SELECT nickname FROM hosts WHERE host_id = 'host-2'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Bedroom", cursor.getString(0))
        }
    }

    /** 空的 v1 資料庫也要升得上來（沒有資料列的 migration 不該有任何分支差異）。 */
    @Test
    fun migrate1To2_worksOnEmptyDatabase() {
        helper.createDatabase(TEST_DB, 1).close()
        helper.runMigrationsAndValidate(TEST_DB, 2, true, RemotePadDatabase.MIGRATION_1_2)
            .query("SELECT COUNT(*) FROM accounts")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
    }

    private companion object {
        const val TEST_DB = "migration-test.db"
    }
}
