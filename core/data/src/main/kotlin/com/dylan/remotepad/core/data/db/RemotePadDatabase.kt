package com.dylan.remotepad.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 本機唯一的資料庫：主機、帳號、手柄映射、佈局（02 §8）。
 *
 * schema 匯出到 `core/data/schemas/`，日後加 version 時據以寫 migration。
 * migration 的驗證測試在 `src/androidTest`（`MigrationTest`），需要真機或模擬器。
 */
@Database(
    entities = [
        AccountEntity::class,
        HostEntity::class,
        ControllerMappingEntity::class,
        PadLayoutEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class RemotePadDatabase : RoomDatabase() {

    abstract fun hostDao(): HostDao

    abstract fun accountDao(): AccountDao

    abstract fun controllerMappingDao(): ControllerMappingDao

    abstract fun padLayoutDao(): PadLayoutDao

    companion object {
        const val NAME: String = "remotepad.db"

        /** 目前 schema 版本；migration 測試用，避免測試與 @Database 標註各寫一次。 */
        const val LATEST_VERSION: Int = 5

        /**
         * v1 → v2：帳號表補上 refresh token 與「token 是否帶 duid」。
         *
         * 三欄都可為空／有預設值，既有資料列不會被動到——**絕對不能用
         * `fallbackToDestructiveMigration`**，那會清掉使用者所有已配對主機
         * 與金鑰（07 §8 的風險表把這條列為高後果）。
         *
         * `token_has_duid` 給 0：v1 時期的 token 都是在加入 `duid` 參數之前授權的，
         * 對遠端連線無效，遠端入口要引導使用者重新登入一次。
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN refresh_token_cipher BLOB")
                db.execSQL("ALTER TABLE accounts ADD COLUMN refresh_token_iv BLOB")
                db.execSQL("ALTER TABLE accounts ADD COLUMN token_has_duid INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v2 → v3：主機表補上 PSN 主機識別碼與「主機端有沒有開遠端遊玩」（07 §3.5、§8）。
         *
         * 兩欄都可為空，既有主機一列都不會被動到——它們只是「還沒對應過」。
         * 這一段刻意與 1 → 2 分開：批次 0 提前到 M1 送審前，批次 2 在 M2a，
         * 綁在同一次 migration 只會讓 M1 多帶兩個沒有用途的欄位。
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE hosts ADD COLUMN psn_device_uid BLOB")
                db.execSQL("ALTER TABLE hosts ADD COLUMN remote_play_enabled INTEGER")
            }
        }

        /**
         * v3 → v4：佈局表補上「內建佈局的內容版本」（一-3）。
         *
         * 既有列給 0：它們是舊版內建佈局（或使用者自存的佈局），下次啟動時
         * [com.dylan.remotepad.core.input.layout.PadLayoutSeeder] 會把內建那幾列
         * 依新版本重寫一次，使用者自己另存的佈局不受影響（`is_built_in = 0`）。
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pad_layouts ADD COLUMN built_in_version INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v4 → v5：帳號表補上「當初走哪一條登入路徑」（docs/16 §1.2）。
         *
         * 可為空，既有帳號一列都不會被動到：它們只是「沒有記錄過路徑」。上層把 null 當成
         * 瀏覽器路徑——M1 上架時的建議路徑就是它，過期重登時送回瀏覽器不會出錯。
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN login_method TEXT")
            }
        }
    }
}
