package com.dylan.remotepad.core.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.dylan.remotepad.core.data.db.AccountDao
import com.dylan.remotepad.core.data.db.ControllerMappingDao
import com.dylan.remotepad.core.data.db.HostDao
import com.dylan.remotepad.core.data.db.PadLayoutDao
import com.dylan.remotepad.core.data.db.RemotePadDatabase
import com.dylan.remotepad.core.data.prefs.SETTINGS_DATA_STORE_NAME
import com.dylan.remotepad.core.data.secure.AndroidKeyStoreKeyProvider
import com.dylan.remotepad.core.data.secure.SecretKeyProvider
import com.dylan.remotepad.core.data.secure.SecretStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

/** core-data 的依賴提供；本模組不依賴專案內其他模組（04 §2.1）。 */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): RemotePadDatabase =
        Room.databaseBuilder(context, RemotePadDatabase::class.java, RemotePadDatabase.NAME)
            // 絕不加 fallbackToDestructiveMigration：那會清掉使用者所有已配對主機與金鑰（07 §8）
            .addMigrations(
                RemotePadDatabase.MIGRATION_1_2,
                RemotePadDatabase.MIGRATION_2_3,
                RemotePadDatabase.MIGRATION_3_4,
                RemotePadDatabase.MIGRATION_4_5,
            )
            .build()

    @Provides
    fun provideHostDao(database: RemotePadDatabase): HostDao = database.hostDao()

    @Provides
    fun provideAccountDao(database: RemotePadDatabase): AccountDao = database.accountDao()

    @Provides
    fun provideControllerMappingDao(database: RemotePadDatabase): ControllerMappingDao =
        database.controllerMappingDao()

    @Provides
    fun providePadLayoutDao(database: RemotePadDatabase): PadLayoutDao = database.padLayoutDao()

    @Provides
    @Singleton
    fun provideSettingsDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        // 檔案損毀時回到空設定，而不是讓 app 起不來
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(io + SupervisorJob()),
        produceFile = { context.preferencesDataStoreFile(SETTINGS_DATA_STORE_NAME) },
    )

    @Provides
    @Singleton
    fun provideSecretKeyProvider(): SecretKeyProvider = AndroidKeyStoreKeyProvider()

    @Provides
    @Singleton
    fun provideSecretStore(keyProvider: SecretKeyProvider): SecretStore = SecretStore(keyProvider)
}
