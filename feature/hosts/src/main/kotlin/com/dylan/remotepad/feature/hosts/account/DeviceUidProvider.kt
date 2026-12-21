package com.dylan.remotepad.feature.hosts.account

import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.net.psn.PsnDeviceUid
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * 本機 duid 的取用點（07 §3.3）。
 *
 * 一次產生、長期持久化：duid 代表「這台裝置」，授權 URL 帶著它，PSN 把它綁進 token。
 * 每次登入重生會讓 PSN 那邊看到一堆幽靈裝置，也可能觸發風控，所以：
 *
 * - 讀到合法值就直接用，**不重新產生**；
 * - 讀到不合法或空值（第一次使用、人為改檔、舊版寫壞）才產生一個新的並寫回；
 * - 產生規則在 [PsnDeviceUid]，與原生端的 `chiaki_holepunch_generate_client_device_uid` 一致，
 *   由 JVM 單測釘死。
 *
 * 放在 feature-hosts 而不是 core-net，是因為會用到它的只有登入流程（A／B 兩條路徑的授權 URL）；
 * 打洞本身不需要 duid——那是掛在 token 上的。
 */
@Singleton
class DeviceUidProvider @Inject constructor(
    private val network: NetworkPreferences,
) {

    /** 取得可用的 duid；沒有就產生一個並持久化。 */
    suspend fun obtain(): String {
        val stored = network.deviceDuid.first()
        if (stored != null && PsnDeviceUid.isValid(stored)) return stored
        val created = PsnDeviceUid.generate()
        network.setDeviceDuid(created)
        return created
    }
}
