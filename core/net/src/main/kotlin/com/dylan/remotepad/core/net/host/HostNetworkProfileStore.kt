package com.dylan.remotepad.core.net.host

import android.content.Context
import android.content.SharedPreferences
import com.dylan.remotepad.core.session.ConsoleCandidate
import com.dylan.remotepad.core.session.ConsoleNetworkObservation
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 每台主機一筆的網路檔案（SharedPreferences `host_network_profile`，key 是 hostId，值是 JSON）。
 *
 * 為什麼不進 Room：這是診斷用的快取，量不到可以重量，壞了可以整筆丟掉；
 * 為它開一張表再寫 migration 不划算。也不進 settings DataStore：那裡放的是使用者的選擇。
 *
 * 只存結構化欄位（候選位址、NAT 類型、量測時間），不存原生日誌原文。
 * 讀到格式不對的資料一律當作沒有，不丟例外。
 */
@Singleton
class HostNetworkProfileStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /** 第一次用到才開檔：建構子可能在主執行緒被 Hilt 呼叫，開 SharedPreferences 會讀磁碟。 */
    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val lock = Any()

    fun get(hostId: String): HostNetworkProfile? {
        val raw = runCatching { prefs.getString(hostId, null) }.getOrNull() ?: return null
        return decodeProfile(raw)
    }

    /**
     * 記下一次打洞時觀察到的主機端網路。
     *
     * 沒有任何候選位址的觀察不寫：那代表這次根本沒走到交換候選那一步，
     * 拿它蓋掉上一次的好資料只會讓醫生變成「不知道」。
     */
    fun recordConsole(hostId: String, observation: ConsoleNetworkObservation) {
        if (observation.candidates.isEmpty()) return
        mutate(hostId) { it.copy(console = observation) }
    }

    fun recordHome(hostId: String, snapshot: HomeNetworkSnapshot) {
        mutate(hostId) { it.copy(home = snapshot) }
    }

    /** 忘記主機時一併清掉（主機管理頁刪除主機時呼叫）。 */
    fun remove(hostId: String) {
        synchronized(lock) { runCatching { prefs.edit().remove(hostId).apply() } }
    }

    private fun mutate(hostId: String, change: (HostNetworkProfile) -> HostNetworkProfile) {
        synchronized(lock) {
            val current = get(hostId) ?: HostNetworkProfile(home = null, console = null)
            val next = change(current)
            runCatching { prefs.edit().putString(hostId, encodeProfile(next)).apply() }
        }
    }

    private companion object {
        const val PREFS_NAME = "host_network_profile"
        const val SCHEMA_VERSION = 1

        const val K_VERSION = "v"
        const val K_HOME = "home"
        const val K_CONSOLE = "console"
        const val K_MEASURED_AT = "measuredAt"
        const val K_PUBLIC_IPV4 = "publicIpv4"
        const val K_SYMMETRIC = "symmetric"
        const val K_RANDOM_ALLOCATION = "randomAllocation"
        const val K_CGNAT_BY_STUN = "cgnatByStun"
        const val K_UPNP_AVAILABLE = "upnpAvailable"
        const val K_UPNP_EXTERNAL_IP = "upnpExternalIp"
        const val K_UPNP_BEHIND_NAT = "upnpBehindAnotherNat"
        const val K_OBSERVED_AT = "observedAt"
        const val K_NAT_TYPE = "natType"
        const val K_CANDIDATES = "candidates"
        const val K_TYPE = "type"
        const val K_ADDRESS = "address"
        const val K_PORT = "port"
        const val K_MAPPED_ADDRESS = "mappedAddress"
        const val K_MAPPED_PORT = "mappedPort"

        fun encodeProfile(profile: HostNetworkProfile): String = JSONObject().apply {
            put(K_VERSION, SCHEMA_VERSION)
            profile.home?.let { put(K_HOME, encodeHome(it)) }
            profile.console?.let { put(K_CONSOLE, encodeConsole(it)) }
        }.toString()

        fun decodeProfile(raw: String): HostNetworkProfile? = try {
            val json = JSONObject(raw)
            HostNetworkProfile(
                home = json.optJSONObject(K_HOME)?.let { decodeHome(it) },
                console = json.optJSONObject(K_CONSOLE)?.let { decodeConsole(it) },
            )
        } catch (e: JSONException) {
            null
        }

        fun encodeHome(home: HomeNetworkSnapshot): JSONObject = JSONObject().apply {
            put(K_MEASURED_AT, home.measuredAtMillis)
            put(K_PUBLIC_IPV4, home.publicIpv4 ?: JSONObject.NULL)
            put(K_SYMMETRIC, home.symmetric ?: JSONObject.NULL)
            put(K_RANDOM_ALLOCATION, home.randomAllocation ?: JSONObject.NULL)
            put(K_CGNAT_BY_STUN, home.cgnatByStun)
            put(K_UPNP_AVAILABLE, home.upnpAvailable ?: JSONObject.NULL)
            put(K_UPNP_EXTERNAL_IP, home.upnpExternalIp ?: JSONObject.NULL)
            put(K_UPNP_BEHIND_NAT, home.upnpBehindAnotherNat ?: JSONObject.NULL)
        }

        fun decodeHome(json: JSONObject): HomeNetworkSnapshot? {
            val measuredAt = json.optLong(K_MEASURED_AT, -1L).takeIf { it > 0 } ?: return null
            return HomeNetworkSnapshot(
                measuredAtMillis = measuredAt,
                publicIpv4 = json.nullableString(K_PUBLIC_IPV4),
                symmetric = json.nullableBoolean(K_SYMMETRIC),
                randomAllocation = json.nullableBoolean(K_RANDOM_ALLOCATION),
                cgnatByStun = json.optBoolean(K_CGNAT_BY_STUN, false),
                upnpAvailable = json.nullableBoolean(K_UPNP_AVAILABLE),
                upnpExternalIp = json.nullableString(K_UPNP_EXTERNAL_IP),
                upnpBehindAnotherNat = json.nullableBoolean(K_UPNP_BEHIND_NAT),
            )
        }

        fun encodeConsole(observation: ConsoleNetworkObservation): JSONObject = JSONObject().apply {
            put(K_OBSERVED_AT, observation.observedAtMillis)
            put(K_NAT_TYPE, observation.natType ?: JSONObject.NULL)
            put(
                K_CANDIDATES,
                JSONArray().apply {
                    observation.candidates.forEach { candidate ->
                        put(
                            JSONObject().apply {
                                put(K_TYPE, candidate.type.name)
                                put(K_ADDRESS, candidate.address)
                                put(K_PORT, candidate.port)
                                put(K_MAPPED_ADDRESS, candidate.mappedAddress ?: JSONObject.NULL)
                                put(K_MAPPED_PORT, candidate.mappedPort)
                            },
                        )
                    }
                },
            )
        }

        fun decodeConsole(json: JSONObject): ConsoleNetworkObservation? {
            val observedAt = json.optLong(K_OBSERVED_AT, -1L).takeIf { it > 0 } ?: return null
            val array = json.optJSONArray(K_CANDIDATES) ?: JSONArray()
            val candidates = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                // 未知的候選類型（日後原生端多了一種）略過該筆，不讓整份檔案作廢
                val type = ConsoleCandidate.Type.entries.firstOrNull { it.name == item.optString(K_TYPE) }
                    ?: return@mapNotNull null
                val address = item.nullableString(K_ADDRESS) ?: return@mapNotNull null
                ConsoleCandidate(
                    type = type,
                    address = address,
                    port = item.optInt(K_PORT, 0),
                    mappedAddress = item.nullableString(K_MAPPED_ADDRESS),
                    mappedPort = item.optInt(K_MAPPED_PORT, 0),
                )
            }
            return ConsoleNetworkObservation(
                observedAtMillis = observedAt,
                candidates = candidates,
                natType = if (json.has(K_NAT_TYPE) && !json.isNull(K_NAT_TYPE)) json.optInt(K_NAT_TYPE) else null,
            )
        }

        fun JSONObject.nullableString(key: String): String? =
            if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

        fun JSONObject.nullableBoolean(key: String): Boolean? =
            if (has(key) && !isNull(key)) optBoolean(key) else null
    }
}
