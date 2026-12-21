package com.dylan.remotepad.feature.live.broadcast

import com.dylan.remotepad.core.live.platform.BroadcastCategory
import com.dylan.remotepad.core.live.platform.BroadcastInfo
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.feature.live.model.PlanRules
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一鍵平台的標題與分類（docs/28 §5.4、§6.2）。精靈、首頁確認框、直播面板都經這裡送，
 * 失敗的提示也集中在 [failure]：從首頁開播時送出那一刻精靈已經關了，提示要在串流頁的疊層上出現。
 *
 * 自己持有一個 app 層級的 scope：首頁確認框按下「開播」後馬上導去探索與串流頁，
 * 那一頁的 ViewModel 會被清掉，送到一半的請求不能跟著被取消。
 *
 * 標題是使用者打的字，不進 log。
 */
@Singleton
class BroadcastSync @Inject constructor(
    private val connectors: PlatformConnectors,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _failure = MutableStateFlow<Long?>(null)

    /** 最近一次送標題或分類失敗的序號；null 表示沒有要提示的。畫面顯示一句話後呼叫 [clearFailure]。 */
    val failure: StateFlow<Long?> = _failure.asStateFlow()

    private var failureSeq = 0L

    fun clearFailure() {
        _failure.value = null
    }

    private fun connectorFor(destination: LiveDestination): PlatformConnector? {
        val account = destination.accountId ?: return null
        return runCatching { connectors.forAccount(account) ?: connectors.forPlatform(destination.platformId) }.getOrNull()
    }

    /** 平台上現在的標題與分類（預填用）；拿不到回 null。 */
    suspend fun info(destination: LiveDestination): BroadcastInfo? {
        val account = destination.accountId ?: return null
        val connector = connectorFor(destination) ?: return null
        return safely { connector.broadcastInfo(account) }
    }

    suspend fun search(destination: LiveDestination, query: String): List<BroadcastCategory> {
        val account = destination.accountId ?: return emptyList()
        if (!PlanRules.supportsCategory(destination.platformId)) return emptyList()
        val connector = connectorFor(destination) ?: return emptyList()
        return safely { connector.searchCategories(account, query) }.orEmpty()
    }

    /**
     * 送到每個一鍵目的地，等全部回來（最多 [timeoutMs]）。分類只送給有分類的平台。
     * 失敗或逾時都記進 [failure]，但不往外丟：標題送不出去不擋開播（docs/28 L6）。
     *
     * @return 全部成功
     */
    suspend fun pushAndWait(
        targets: List<LiveDestination>,
        title: String?,
        category: BroadcastCategory?,
        timeoutMs: Long = PUSH_TIMEOUT_MS,
    ): Boolean {
        val oneClick = targets.filter { it.accountId != null }.distinctBy { it.accountId }
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        if (oneClick.isEmpty() || (cleanTitle == null && category == null)) return true
        val ok = withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                oneClick.map { d ->
                    async {
                        val connector = connectorFor(d) ?: return@async false
                        val categoryId = category?.id?.takeIf { PlanRules.supportsCategory(d.platformId) }
                        if (cleanTitle == null && categoryId == null) return@async true
                        safely { connector.updateBroadcast(d.accountId!!, cleanTitle, categoryId) } == true
                    }
                }.awaitAll().all { it }
            }
        } ?: false
        if (!ok) _failure.value = ++failureSeq
        return ok
    }

    /**
     * 在 app 層級的 scope 裡送，呼叫端要等就 await、不等就丟著（首頁確認框：後面還有探索與喚醒，
     * 請求在那段時間裡跑完）。呼叫端的頁面關掉也不會把請求取消。
     */
    fun push(targets: List<LiveDestination>, title: String?, category: BroadcastCategory?): Deferred<Boolean> =
        scope.async { pushAndWait(targets, title, category, BACKGROUND_TIMEOUT_MS) }

    private suspend fun <T> safely(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** 精靈按「開播」時最多等這麼久：網路慢時寧可先開播，標題之後在面板再改。 */
        const val PUSH_TIMEOUT_MS = 3_000L
        private const val BACKGROUND_TIMEOUT_MS = 15_000L
    }
}
