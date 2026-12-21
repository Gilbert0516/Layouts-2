package com.dylan.remotepad.feature.hosts.psn

import com.dylan.remotepad.core.data.repo.AccountRepository
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.RemoteAccountChoice
import com.dylan.remotepad.core.data.repo.RemoteAccountPicker
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.psn.PsnAccountTokens
import com.dylan.remotepad.core.net.psn.TokenRefresh
import com.dylan.remotepad.core.session.PsnConsoleDevice
import com.dylan.remotepad.core.session.PsnDeviceList
import com.dylan.remotepad.core.session.PsnDeviceListResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * 取回 PSN 主機清單並維護與本地主機的對應（07 §3.5）。
 *
 * 放在 feature-hosts 而不是 core-session：只有這裡同時拿得到 PSN 帳號（core-data）與
 * 本地主機（core-data），而 core-session 是唯一碰 JNI 的模組、不該知道 Room 的存在。
 */
@Singleton
class PsnDeviceRepository @Inject constructor(
    private val accounts: AccountRepository,
    private val tokens: PsnAccountTokens,
    private val hosts: HostRepository,
) {

    /** 取清單的結果。四種情形要分開，因為下一步不一樣。 */
    sealed interface Result {
        /**
         * @param autoMatched 這次自動配對並已經落地的對應（只包含這次新配上的）
         */
        data class Loaded(
            val devices: List<PsnConsoleDevice>,
            val localHosts: List<StoredHostSummary>,
            val autoMatched: List<PsnMatch>,
        ) : Result

        /** 帳號的 token 過期且 refresh 失敗，或這組 token 根本沒有 duid（07 §3.3）。 */
        data object NeedsRelogin : Result

        /** 帳號不存在，或它是路徑 C 加進來的（沒有 token）。 */
        data object NoAccount : Result

        /**
         * 網路或 PSN 服務沒回應。
         *
         * 與「token 不合格」分開，因為使用者的下一步完全不同——等網路好了再試一次，
         * 而不是重新登入。R1 之前所有錯誤（含斷網）都被講成「請重新登入」（10 §1.4）。
         */
        data object Unreachable : Result
    }

    /**
     * 先挑帳號再列主機（10 §1.4）。呼叫端不必自己決定用哪個帳號。
     *
     * @param requestedAccountId 路由或主機紀錄指定的帳號；null 代表交給挑選規則決定。
     */
    suspend fun loadForRequest(requestedAccountId: String?): Result {
        val summaries = accounts.observeAccounts().first()
        return when (val choice = RemoteAccountPicker.pick(requestedAccountId, summaries)) {
            is RemoteAccountChoice.Picked -> load(choice.accountId)
            RemoteAccountChoice.NeedsRelogin -> Result.NeedsRelogin
            RemoteAccountChoice.NoAccount -> Result.NoAccount
        }
    }

    /**
     * 列出 [accountId] 底下的 PSN 主機，順手把能用暱稱對上的本地主機綁起來。
     *
     * 先刷新 token 再打 PSN：連線醫生與遠端入口都是「出門才用」，token 幾乎一定過期，
     * 而過期的症狀（session manager 回 401）看起來像網路問題。
     */
    suspend fun load(accountId: String): Result {
        val account = accounts.loadOrNull(accountId) ?: return Result.NoAccount
        // 沒有 token 就是路徑 C 加進來的帳號，這是 Result.NoAccount 一開始宣告的契約
        // （「沒有 token」），R1 之前誤歸成 NeedsRelogin，讓寫好的路徑 C 文案走不到（10 §1.4）
        if (account.token == null) return Result.NoAccount
        // 有 token 但不是帶 duid 授權換來的：事後補不了，只能重新登入一次（07 §3.3）
        if (!account.tokenHasDuid) return Result.NeedsRelogin

        val token = when (val refreshed = tokens.refreshOrExplain(accountId)) {
            is TokenRefresh.Ready -> refreshed.accessToken
            TokenRefresh.NeedsRelogin -> return Result.NeedsRelogin
            TokenRefresh.Unreachable -> return Result.Unreachable
        }

        val devices = when (val listed = PsnDeviceList.list(token)) {
            is PsnDeviceListResult.Devices -> listed.devices
            // token 不被 PSN 接受，重新登入才有救
            PsnDeviceListResult.Unauthorized -> return Result.NeedsRelogin
            // 斷網或 PSN 服務異常，登入幾次都一樣，只能等
            PsnDeviceListResult.Unreachable -> return Result.Unreachable
        }

        // 先對清單裡的每一台回寫遠端遊玩開關，再做自動配對（10 §2 P1-9）。
        // 之前只有「首次自動配對」那一刻才寫入這個值，而它是會變的：使用者在主機的設定裡
        // 關掉遠端遊玩之後，遠端連線頁與首頁入口讀到的還是綁定當下那個 true，
        // 07 §10 的「主機沒開遠端遊玩」這條歸因就永遠不會命中，使用者只會看到打洞逾時。
        // 沒綁到本地主機的 uid 更新 0 列，所以不必先過濾，也不必區分新舊。
        for (writeback in PsnBindPlan.remotePlayWriteback(devices)) {
            hosts.updateRemotePlayEnabled(writeback.uid, writeback.enabled)
        }

        // 回寫之後才讀：這份清單要直接餵給畫面，帶著舊的 remotePlayEnabled 會讓提示錯位
        val localHosts = hosts.listHosts()
        val matches = PsnDeviceMatcher.autoMatch(devices, localHosts)
        for (match in matches) {
            hosts.linkPsnDevice(
                hostId = match.hostId,
                uid = match.device.uid,
                remotePlayEnabled = match.device.remotePlayEnabled,
            )
        }

        return Result.Loaded(
            devices = devices,
            // 自動配對之後重新讀一次，畫面上的「目前綁在哪台」才不會是舊的
            localHosts = if (matches.isEmpty()) localHosts else hosts.listHosts(),
            autoMatched = matches,
        )
    }

    /**
     * 手動綁定：把 [hostId] 這台本地主機指到 [device]。
     *
     * 綁定是唯一的——同一台 PSN 主機原本掛在別台本地主機上時，那一台會被清掉
     * （規則見 [PsnBindPlan.hostsLosingDevice]，交易在 `HostDao.linkPsnDeviceExclusively`）。
     * 不清的話首頁會出現兩個看起來不同、實際連到同一台主機的遠端入口（10 §2 P1-10）。
     */
    suspend fun bind(hostId: String, device: PsnConsoleDevice) {
        hosts.linkPsnDevice(
            hostId = hostId,
            uid = device.uid,
            remotePlayEnabled = device.remotePlayEnabled,
        )
    }

    /** 解除這台本地主機的 PSN 綁定。 */
    suspend fun unbind(hostId: String) {
        hosts.unlinkPsnDevice(hostId)
    }
}
