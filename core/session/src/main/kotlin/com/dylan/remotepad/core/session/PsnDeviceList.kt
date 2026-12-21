package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.NATIVE_CONSOLE_UID_SIZE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * PSN 帳號下的一台主機（07 §3.5）。
 *
 * [name] 是主機暱稱、[uid] 才是識別碼。兩者的差別是整個對應流程的痛點：PSN 只給暱稱，
 * 本地主機的主鍵是區網探索回來的 host id，兩邊沒有共同值，所以只能先用暱稱猜、猜完落地。
 */
class PsnConsoleDevice(
    val type: HolepunchConsoleType,
    val name: String,
    /** 32 bytes；`holepunchSessionStart` 要的就是它。 */
    val uid: ByteArray,
    val remotePlayEnabled: Boolean,
) {
    override fun toString(): String =
        "PsnConsoleDevice(type=$type, name=$name, remotePlayEnabled=$remotePlayEnabled)"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PsnConsoleDevice) return false
        return type == other.type &&
            name == other.name &&
            uid.contentEquals(other.uid) &&
            remotePlayEnabled == other.remotePlayEnabled
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + uid.contentHashCode()
        result = 31 * result + remotePlayEnabled.hashCode()
        return result
    }
}

/**
 * [PsnDeviceList.list] 的結果（10 §1.4）。
 *
 * v1.0 回的是 `List<PsnConsoleDevice>?`，null 同時代表「token 被拒」與「連不上 PSN」，
 * 呼叫端只能一律講「請重新登入」——飛航模式下也這樣講。所以拆成三種：
 * 使用者的下一步完全不同，錯一次就是白白要他重跑一次登入流程。
 */
sealed interface PsnDeviceListResult {
    /** 成功。空清單是「帳號底下真的沒有可用的主機」，不是失敗。 */
    data class Devices(val devices: List<PsnConsoleDevice>) : PsnDeviceListResult

    /** token 不被接受（HTTP 非 200）；呼叫端引導重新登入。 */
    data object Unauthorized : PsnDeviceListResult

    /** 網路或服務問題；呼叫端顯示網路錯誤並允許重試，不要叫使用者重新登入。 */
    data object Unreachable : PsnDeviceListResult
}

/**
 * 列出 PSN 帳號下可以遠端遊玩的主機。
 *
 * 需要一組**新鮮的** access token：這支呼叫打的是 PSN 的 session manager，token 過期就是
 * 一個看起來像網路問題的失敗。呼叫端要先刷新（`PsnAccountTokens.refreshOrExplain`）。
 */
object PsnDeviceList {

    /**
     * @param consoleType 只查這一種世代；傳 null 時只查 PS5（主機世代未知時）。
     *
     * 為什麼 null 不查 PS4：chiaki-ng 的 `chiaki_holepunch_list_devices` 對 PS4 不發請求、直接回
     * `CHIAKI_ERR_INVALID_DATA`（`holepunch.c` 的 "Only PS5 is supported"），那一趟必然失敗，
     * 只會在 logcat 留一條看起來像故障的錯誤，排查時反而誤導。明確傳 PS4 仍照原樣打一次。
     *
     * 兩種世代各打一次，**併行**（10 §3 P2-3）：兩趟是完全獨立的 HTTPS 往返，序列跑等於
     * 把兩次的網路延遲加起來，而這支呼叫擋在主機對應頁與遠端連線的前置檢查前面。
     *
     * 合併規則不變，「有一次成功就算成功」：PS4 那次回 404 之類的失敗不該把已經查到的
     * PS5 主機一起丟掉。全都沒成功時才看錯誤碼——任一次是 `HTTP_NONOK` 就歸
     * [PsnDeviceListResult.Unauthorized]（token 的問題），否則歸
     * [PsnDeviceListResult.Unreachable]（網路的問題）。
     */
    suspend fun list(
        accessToken: String,
        consoleType: HolepunchConsoleType? = null,
    ): PsnDeviceListResult = withContext(Dispatchers.IO) {
        val types = listOf(consoleType ?: HolepunchConsoleType.PS5)
        // awaitAll 保留 types 的順序，所以併行之後主機的排列順序與序列版本一致
        val outcomes = coroutineScope {
            types.map { type -> async { query(accessToken, type) } }.awaitAll()
        }
        val devices = outcomes.flatMap { it.devices.orEmpty() }
        when {
            outcomes.any { it.devices != null } -> PsnDeviceListResult.Devices(devices)
            outcomes.any { it.unauthorized } -> PsnDeviceListResult.Unauthorized
            else -> PsnDeviceListResult.Unreachable
        }
    }

    /**
     * 查一種世代。
     *
     * @return [Outcome.devices] 為 null 代表這一趟失敗（不是「查到 0 台」）。
     */
    private fun query(accessToken: String, type: HolepunchConsoleType): Outcome {
        val errorOut = IntArray(1)
        val raw = ChiakiNative.holepunchListDevices(errorOut, accessToken, type.nativeValue)
            ?: return Outcome(
                devices = null,
                unauthorized = errorOut[0] == ChiakiErrors.HTTP_NONOK,
            )
        val devices = raw.mapNotNull { device ->
            val uid = device.uid
            // 原生端已經檢查過長度，這裡再擋一次：uid 長度不對會讓 session_start 逾時，
            // 而那個症狀完全指不回這裡
            if (uid.size != NATIVE_CONSOLE_UID_SIZE) {
                null
            } else {
                PsnConsoleDevice(
                    type = HolepunchConsoleType.entries
                        .firstOrNull { it.nativeValue == device.type } ?: type,
                    name = device.name,
                    uid = uid,
                    remotePlayEnabled = device.remotePlayEnabled,
                )
            }
        }
        return Outcome(devices = devices, unauthorized = false)
    }

    /** 單一世代那一趟的結果；只在 [list] 內部合併用。 */
    private class Outcome(
        val devices: List<PsnConsoleDevice>?,
        val unauthorized: Boolean,
    )
}
