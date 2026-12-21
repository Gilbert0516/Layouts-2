package com.dylan.remotepad.core.live.platform

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dylan.remotepad.core.data.secure.SecretKeyProvider
import com.dylan.remotepad.core.data.secure.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeystoreDestinationStoreTest {

    /** 金鑰在記憶體，可以換掉（模擬還原備份後 Keystore 重新產生）或抽掉（模擬 Keystore 不能用）。 */
    private class SwappableKeyProvider : SecretKeyProvider {
        var key: SecretKey = newKey()
        var available = true
        override fun key(): SecretKey = if (available) key else throw KeyStoreException("gone")

        companion object {
            fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(SecretStore.KEY_SIZE_BITS) }.generateKey()
        }
    }

    private val dir: File = Files.createTempDirectory("live-dest").toFile()
    private val scopes = mutableListOf<CoroutineScope>()
    private val keys = SwappableKeyProvider()

    private fun newDataStore(): DataStore<Preferences> {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }
        return PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "live_destinations.preferences_pb") })
    }

    private val dataStore = newDataStore()

    private fun newStore(ds: DataStore<Preferences> = dataStore): KeystoreDestinationStore {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { scopes += it }
        return KeystoreDestinationStore(ds, SecretStore(keys), scope, Dispatchers.IO) { 1_000L }
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        dir.deleteRecursively()
    }

    private fun dest(id: String = "", url: String = "rtmp://live.restream.io/live") =
        LiveDestination(id = id, platformId = "restream", label = "Restream", url = url)

    @Test
    fun saveAssignsIdAndRoundTripsKey() = runBlocking {
        val store = newStore()
        val saved = store.save(dest(url = "  rtmp://live.restream.io/live \n"), "  re_123_abcdef  ")
        assertTrue(saved.id.isNotEmpty())
        assertEquals("rtmp://live.restream.io/live", saved.url)
        assertEquals(1_000L, saved.createdAtMs)
        assertTrue(store.hasKey(saved.id))
        val endpoint = assertNotNull(store.endpoint(saved.id))
        assertEquals("rtmp://live.restream.io/live", endpoint.url)
        assertEquals("re_123_abcdef", endpoint.streamKey)
        // toString 不能露出金鑰
        assertFalse(endpoint.toString().contains("re_123"))

        val list = withTimeout(5_000) { store.destinations.first { it.isNotEmpty() } }
        assertEquals(listOf(saved.id), list.map { it.id })
    }

    @Test
    fun keyIsNotStoredInPlainText() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "live_999_SuperSecretKey")
        val raw = dataStore.data.first().asMap().values.joinToString("|") { it.toString() }
        assertFalse(raw.contains("SuperSecretKey"))
        assertFalse(File(dir, "live_destinations.preferences_pb").readBytes().decodeToString().contains("SuperSecretKey"))
    }

    @Test
    fun nullKeyKeepsExistingAndEmptyKeyClears() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "first_key_123")
        store.save(dest(id = "a", url = "rtmp://london.restream.io/live").copy(label = "Renamed"), null)
        assertEquals("first_key_123", store.endpoint("a")?.streamKey)
        assertEquals("rtmp://london.restream.io/live", store.endpoint("a")?.url)
        assertEquals(1, store.destinations.first { it.isNotEmpty() }.size)

        store.save(dest(id = "a"), "   ")
        assertFalse(store.hasKey("a"))
        assertNull(store.endpoint("a"))
    }

    @Test
    fun updateKeepsOriginalCreationTime() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a").copy(createdAtMs = 42L), "k_1234567")
        val again = store.save(dest(id = "a").copy(createdAtMs = 99L), null)
        assertEquals(42L, again.createdAtMs)
    }

    @Test
    fun deleteRemovesDestinationAndKey() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "k_aaaa1111")
        store.save(dest(id = "b"), "k_bbbb2222")
        store.delete("a")
        assertNull(store.endpoint("a"))
        assertFalse(store.hasKey("a"))
        assertEquals("k_bbbb2222", store.endpoint("b")?.streamKey)
        val keyNames = dataStore.data.first().asMap().keys.map { it.name }
        assertTrue(keyNames.none { it.startsWith("key.a.") })
        // 刪不存在的也不會出事
        store.delete("nope")
    }

    @Test
    fun keystoreKeyReplacedMeansNoKeyAndNoCrash() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "k_restore_test_1")
        // 還原備份或換鎖屏後 Keystore 裡是另一把金鑰
        keys.key = SwappableKeyProvider.newKey()
        assertFalse(store.hasKey("a"))
        assertNull(store.endpoint("a"))
        // 目的地本身還在，使用者重貼就好
        assertEquals(listOf("a"), store.destinations.first { it.isNotEmpty() }.map { it.id })
        // 壞掉的密文已經清掉
        assertTrue(dataStore.data.first().asMap().keys.none { it.name.startsWith("key.a.") })
        store.save(dest(id = "a"), "k_restore_test_2")
        assertEquals("k_restore_test_2", store.endpoint("a")?.streamKey)
    }

    @Test
    fun keystoreUnavailableDoesNotCrash() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "k_before_123")
        keys.available = false
        assertFalse(store.hasKey("a"))
        val saved = store.save(dest(id = "b"), "k_cannot_seal_1")
        assertEquals("b", saved.id)
        assertFalse(store.hasKey("b"))
        assertNull(store.endpoint("b"))
    }

    @Test
    fun cipherMovedToAnotherDestinationDoesNotDecrypt() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "k_for_a_12345")
        store.save(dest(id = "b"), null)
        // 直接改檔把 a 的密文搬到 b 底下：AAD 綁 id，解不開
        dataStore.edit { prefs ->
            val map = prefs.asMap()
            val c = map.entries.first { it.key.name == "key.a.c" }.value as String
            val iv = map.entries.first { it.key.name == "key.a.iv" }.value as String
            prefs[stringPreferencesKey("key.b.c")] = c
            prefs[stringPreferencesKey("key.b.iv")] = iv
        }
        assertFalse(store.hasKey("b"))
        assertEquals("k_for_a_12345", store.endpoint("a")?.streamKey)
    }

    @Test
    fun eachKeyHasItsOwnIv() = runBlocking {
        val store = newStore()
        store.save(dest(id = "a"), "same_key_1234")
        store.save(dest(id = "b"), "same_key_1234")
        val map = dataStore.data.first().asMap().mapKeys { it.key.name }
        assertNotEquals(map["key.a.iv"], map["key.b.iv"])
        assertNotEquals(map["key.a.c"], map["key.b.c"])
    }

    @Test
    fun corruptListGivesEmptyDestinations() = runBlocking {
        dataStore.edit {
            it[stringPreferencesKey("destinations")] = "{not json"
        }
        val store = newStore()
        assertNull(store.endpoint("a"))
        assertEquals(emptyList(), store.destinations.value)
        // 還能正常存
        store.save(dest(id = "a"), "k_after_corrupt1")
        assertEquals("k_after_corrupt1", store.endpoint("a")?.streamKey)
    }
}
