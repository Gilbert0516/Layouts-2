package com.dylan.remotepad.feature.live.login

import android.os.SystemClock
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.LoginResult
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.feature.live.R
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import com.dylan.remotepad.core.live.R as CoreLiveR

/** 一鍵登入在畫面上的樣子（docs/28 §4.2 第 2 步「跳瀏覽器授權，回來就好」）。 */
sealed interface LoginUi {
    /** 還沒開始；[problem] 是上一次沒成功的原因（回到登入前的樣子加一句說明）。 */
    data class Idle(val problem: LoginProblem? = null) : LoginUi

    /** 向平台要裝置碼或授權網址中。 */
    data object Starting : LoginUi

    /** Twitch：顯示碼、等使用者在瀏覽器按授權。 */
    data class DeviceCode(val challenge: LoginChallenge.DeviceCode, val expiresAtElapsedMs: Long) : LoginUi

    /** YouTube：已經開了授權頁，等回跳。 */
    data object Browser : LoginUi

    /** 授權回來了，正在存帳號、建目的地。 */
    data object Finishing : LoginUi

    /** 帳號沒有直播資格；[detailKey] 是連接器給的說明 key（`strings_live_auth.xml`）。 */
    data class NotEligible(val detailKey: String?) : LoginUi
}

enum class LoginProblem {
    /** 使用者在平台那邊按了拒絕，或裝置碼過期。 */
    CANCELLED,

    /** 網路或平台出錯。 */
    FAILED,

    /** 連接器起不來（client id 沒設、Google 授權元件不在）。 */
    UNAVAILABLE,
}

/**
 * 一鍵登入的流程（精靈第 2 步、聊天分頁的「重新登入」共用）。不是 ViewModel：
 * 掛在呼叫端的 viewModelScope 上，ViewModel 清掉時登入跟著取消。
 *
 * 要開的網頁或回跳 Activity 從 [launches] 出去，由畫面用 `LoginChallengeIntents.intentFor` 開
 * （YouTube 的 [LoginChallenge.Browser] 其實是本 app 的回跳網址，不能當一般網頁開）。
 * 開始登入時就自動開一次：使用者按「用 Twitch 登入」之後不用再按「打開授權頁」（docs/28 §4 原則：步驟盡量少）；
 * 碼與「打開」按鈕還是留在畫面上，給瀏覽器沒開起來、或想在另一台裝置授權的人。
 * 授權完使用者從瀏覽器回來時，裝置碼輪詢多半已經拿到結果，畫面直接進下一步，不用再按任何東西。
 */
class OneClickLogin(
    private val scope: CoroutineScope,
    private val connectors: PlatformConnectors,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val _state = MutableStateFlow<LoginUi>(LoginUi.Idle())
    val state: StateFlow<LoginUi> = _state.asStateFlow()

    private val launchChannel = Channel<LoginChallenge>(Channel.CONFLATED)

    /** 要開的授權頁或回跳網址；畫面收集一次就開。 */
    val launches: Flow<LoginChallenge> = launchChannel.receiveAsFlow()

    private var job: Job? = null

    /** 這次登入的平台（畫面顯示名稱用）。 */
    var platformId: String? = null
        private set

    /** 這個平台能不能用一鍵登入（client id 有沒有設，docs/28 §6.2）。 */
    fun available(platformId: String): Boolean =
        runCatching { connectors.forPlatform(platformId)?.available == true }.getOrDefault(false)

    val busy: Boolean
        get() = when (_state.value) {
            LoginUi.Starting, LoginUi.Browser, LoginUi.Finishing, is LoginUi.DeviceCode -> true
            else -> false
        }

    /**
     * 開始登入。[onSuccess] 在這個 scope 裡跑（存目的地、進下一步）；跑完狀態回到 Idle。
     * 已經在登入中時先取消前一次（重按、換平台）。
     */
    fun start(platformId: String, onSuccess: suspend (PlatformAccount) -> Unit) {
        job?.cancel()
        drainLaunches()
        this.platformId = platformId
        _state.value = LoginUi.Starting
        job = scope.launch {
            val connector = connectors.forPlatform(platformId)?.takeIf { it.available }
            if (connector == null) {
                _state.value = LoginUi.Idle(LoginProblem.UNAVAILABLE)
                return@launch
            }
            val challenge = try {
                connector.beginLogin()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (challenge == null) {
                _state.value = LoginUi.Idle(LoginProblem.FAILED)
                return@launch
            }
            _state.value = when (challenge) {
                is LoginChallenge.DeviceCode ->
                    LoginUi.DeviceCode(challenge, clock() + challenge.expiresInSec.coerceAtLeast(0) * 1000L)
                is LoginChallenge.Browser -> LoginUi.Browser
            }
            // 沒有帶碼的網址時不自動開：瀏覽器一蓋上來，使用者就看不到要輸入的碼了
            val autoOpen = challenge !is LoginChallenge.DeviceCode || challenge.verificationUriComplete != null
            if (autoOpen) launchChannel.trySend(challenge)
            val result = try {
                connector.awaitLogin()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                LoginResult.Failed("exception")
            }
            when (result) {
                is LoginResult.Success -> {
                    _state.value = LoginUi.Finishing
                    try {
                        onSuccess(result.account)
                        _state.value = LoginUi.Idle()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _state.value = LoginUi.Idle(LoginProblem.FAILED)
                    }
                }
                is LoginResult.NotEligible -> _state.value = LoginUi.NotEligible(result.detailKey)
                LoginResult.Cancelled -> _state.value = LoginUi.Idle(LoginProblem.CANCELLED)
                is LoginResult.Failed -> _state.value = LoginUi.Idle(LoginProblem.FAILED)
            }
        }
    }

    /** 再開一次授權頁（瀏覽器被關掉、沒開起來）。 */
    fun reopen() {
        when (val s = _state.value) {
            is LoginUi.DeviceCode -> launchChannel.trySend(s.challenge)
            else -> Unit
        }
    }

    /** 使用者自己按取消：協程取消就是告訴連接器不等了（`awaitLogin` 的約定）。回到登入前，不加說明。 */
    fun cancel() {
        job?.cancel()
        job = null
        drainLaunches()
        _state.value = LoginUi.Idle()
    }

    /** 還沒被畫面收走的「要開的網頁」丟掉，不然下一次登入區出現時會開一個已經作廢的授權頁。 */
    private fun drainLaunches() {
        while (launchChannel.tryReceive().isSuccess) Unit
    }

    /** 換平台、離開這一步時清掉上一次的說明。 */
    fun reset() {
        cancel()
        platformId = null
    }
}

/**
 * `LoginResult.NotEligible.detailKey` → 字串（docs/28 §6.2）。寫死的對照表、不用 `getIdentifier`：
 * release 開著資源縮減，只靠名稱查的字串會被刪掉；這張表讓 R8 看得到每一條。
 * 不認得的 key（連接器日後新增的）退回通用的一句，帶平台名。
 */
object NotEligibleText {

    /** @return 對到的字串；null 表示用 [R.string.live_login_not_eligible_generic] 配平台名 */
    fun res(detailKey: String?): Int? = when (detailKey) {
        "live_auth_twitch_not_eligible" -> CoreLiveR.string.live_auth_twitch_not_eligible
        "live_auth_youtube_not_enabled" -> CoreLiveR.string.live_auth_youtube_not_enabled
        "live_auth_youtube_blocked" -> CoreLiveR.string.live_auth_youtube_blocked
        "live_auth_youtube_no_channel" -> CoreLiveR.string.live_auth_youtube_no_channel
        else -> null
    }
}
