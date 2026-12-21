package com.dylan.remotepad.feature.hosts.wizard

import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.session.AccountId
import com.dylan.remotepad.core.session.ConsoleTarget
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.feature.hosts.account.AccountPath
import com.dylan.remotepad.feature.hosts.account.AccountPathAvailability
import com.dylan.remotepad.feature.hosts.psn.HostCandidate
import com.dylan.remotepad.core.net.psn.PsnAccount
import com.dylan.remotepad.core.net.psn.PsnConstants
import java.util.Base64
import java.util.Locale

/**
 * 精靈的五個畫面：歡迎頁加四個步驟（01 §4.1、16 §5.1）。
 * 步驟指示只有四格，歡迎頁的序號為 0。
 *
 * 16 §5.1 之後的順序是「帳號 → 選主機 → 註冊」：世代不再單獨問一步，由候選主機自己帶
 * （探索的 `isPs5`、PSN 清單的 `type`），只有手動輸入 IP 那條分支才需要問。
 */
enum class WizardStep {
    WELCOME,
    ACCOUNT,
    CONSOLES,
    REGISTER,
    CHECK,
    ;

    /** 步驟指示序號（05 §9 步驟條，從 1 起算；歡迎頁為 0）。 */
    val indicator: Int get() = ordinal

    companion object {
        const val TOTAL_STEPS: Int = 4

        fun ofIndicator(value: Int): WizardStep =
            entries.firstOrNull { it.indicator == value } ?: WELCOME
    }
}

/** 註冊步走哪一條（16 §5.4）。 */
enum class RegisterMode {
    /** 免 PIN：用 PSN 帳號直接對主機註冊。 */
    PSN,

    /** 主機畫面上的 8 位配對碼。 */
    PIN,
}

/**
 * 註冊步上兩種方式各自走不走得通，以及兩條都能走時建議哪一條。
 *
 * 以前能免 PIN 就直接開始，但免 PIN 實測要等半分鐘以上；主機已經開著、人又在主機旁的話，
 * 抄配對碼反而快得多（實機回饋）。所以只要免 PIN 能走，就把兩條攤開給使用者選：
 * 選主機步的每張主機卡上直接放兩顆按鈕，免 PIN 失敗後註冊步上也還是這兩條。
 *
 * @param psn 免 PIN 走得通（條件見 [WizardRules.registerModeFor]）。
 * @param pin PIN 走得通：要有區網位址。
 * @param recommended 兩條都能走時建議哪一條；只剩一條時為 null，不必建議。
 */
data class RegisterChoices(
    val psn: Boolean,
    val pin: Boolean,
    val recommended: RegisterMode? = null,
) {
    /** 免 PIN 能走就先讓使用者選：它一跑就是半分鐘以上，必須是使用者自己按下去的。 */
    val needsPicker: Boolean get() = psn
}

/**
 * 註冊步沒有嘗試免 PIN、直接落到 PIN 表單的原因（16 §5.4）。
 *
 * 以前這種情況畫面上什麼都不講，使用者登入完只看到一個要抄碼的表單，以為免 PIN 是假的
 * （實機回饋）。分兩類：前三種是這台主機／這個帳號本來就只能用配對碼，講清楚就好；
 * 後四種是可以修好的狀況，文案要帶出「修好之後就能免 PIN」。
 */
enum class PinReason {
    /** 手動輸入 IP：沒有候選主機，對不到帳號清單上的任何一台。 */
    MANUAL_ADDRESS,

    /** 帳號是用 Account ID／Online ID 加的，沒有登入 token。 */
    NOT_SIGNED_IN,

    /** 第四代主機：PSN 主機清單只支援第五代（chiaki-ng `holepunch.c` 的限制）。 */
    GEN4,

    /** 登入過期，帳號清單拉不到。 */
    SIGN_IN_EXPIRED,

    /** 連不上 PSN，帳號清單拉不到。 */
    PSN_UNREACHABLE,

    /** 帳號下有不只一台同名主機，這台區網主機對不上是哪一台。 */
    AMBIGUOUS_NAME,

    /** 帳號清單拉到了，但裡面沒有這台（多半是主機登入的是別的帳號，或暱稱對不上）。 */
    NOT_ON_ACCOUNT,

    /** 帳號清單上有這台，但主機端的遠端遊玩是關的。 */
    REMOTE_PLAY_OFF,
}

/** 主機世代。 */
enum class ConsoleGeneration { GEN4, GEN5 }

/** Account ID 輸入框目前的內容像什麼（[WizardRules.classifyAccountIdInput]，docs/38 B1）。 */
enum class AccountIdInputKind {
    /** 合法的 Account ID，可以送出。 */
    VALID,

    /** 有 `@`：把 email 打進來了，要改走登入。 */
    LOOKS_EMAIL,

    /** 像 Online ID（PlayStation 上的名稱）：那不是 Account ID，要改走登入。 */
    LOOKS_ONLINE_ID,

    /** 還沒打任何字（只有空白也算）。 */
    EMPTY,

    /** 其他格式不對的字串，多半是 Account ID 抄錯。 */
    INVALID,
}

/**
 * 精靈完成後要去哪裡。
 *
 * 配對成功不該只會「回到首頁」：使用者剛配好一台主機，下一步就是用它
 * （實機回饋 二-10）。
 */
enum class WizardFinish { HOME, CONTROLLER, STREAM }

/** 第四代主機的韌體區間（02 §3.2）。 */
enum class ConsoleFirmware(val target: ConsoleTarget) {
    /** 8.0 以上，必須用 Account ID。 */
    MODERN(ConsoleTarget.PS4_10),

    /** 7.x，可用 Online ID。 */
    LEGACY(ConsoleTarget.PS4_9),

    /** 更舊，可用 Online ID。 */
    ANCIENT(ConsoleTarget.PS4_8),
}

/** 精靈的純邏輯規則，不碰 Android，可在 JVM 單測。 */
object WizardRules {
    const val PIN_LENGTH: Int = 8
    const val CONSOLE_PIN_LENGTH: Int = 4

    /** 主機端 PIN 的有效秒數（02 §3.2，主機端行為，非協定常數）。 */
    const val PAIR_SECONDS: Int = 300

    /** 由世代與韌體區間推出配對 target；資訊不足時回 null。 */
    fun targetOf(generation: ConsoleGeneration?, firmware: ConsoleFirmware?): ConsoleTarget? =
        when (generation) {
            ConsoleGeneration.GEN5 -> ConsoleTarget.PS5_UNKNOWN
            ConsoleGeneration.GEN4 -> firmware?.target
            null -> null
        }

    /**
     * 02 §3.2 的舊結論：只有第四代 7.x 以下才可以用 Online ID 配對。
     *
     * 這條結論待實機推翻（19 暫緩）：Online ID 查詢拿回來的就是 Account ID，存進帳號後配對走的
     * 是同一條路，理論上第五代也行，等 PS5 實測。目前只有 TV 配對頁真的拿它來擋，手機精靈不擋。
     */
    fun allowsOnlineId(target: ConsoleTarget?): Boolean =
        target != null && !target.isPs5 && target != ConsoleTarget.PS4_10

    /**
     * 帳號步要不要把 Online ID 那張卡畫成可點（docs/16 §1.2 的 B2 條件）。
     *
     * 與 [allowsOnlineId] 的差別只在「還不知道是哪一台主機」：16 §5.1 之後帳號步排在選主機
     * 前面，這時 target 一定是 null，所以手機精靈上 Online ID 實際上一律可點。之後選主機、配對時
     * **不會**再用 [allowsOnlineId] 擋一次：Online ID 查到的就是 Account ID，配對和手打 Account ID
     * 走同一條路。PS5 上是否可行待實機驗證（19 暫緩），驗證前行為不動。
     */
    fun offersOnlineId(target: ConsoleTarget?): Boolean = target == null || allowsOnlineId(target)

    fun isPinValid(text: String): Boolean =
        text.length == PIN_LENGTH && text.all { it.isDigit() }

    /** 主機密碼為選填；有填就必須是 4 位數。 */
    fun isConsolePinValid(text: String): Boolean =
        text.isEmpty() || (text.length == CONSOLE_PIN_LENGTH && text.all { it.isDigit() })

    /** 輸入框過濾：只留數字並截斷到上限。 */
    fun digits(text: String, max: Int): String = text.filter { it.isDigit() }.take(max)

    /** 手動輸入 Account ID 的字元上限；8 bytes 的 Base64 是 12 字元，多留一點給空白。 */
    private const val ACCOUNT_ID_MAX_CHARS: Int = 24

    /**
     * 使用者手打的 Account ID 轉成標準 Base64；格式不對回 null。
     *
     * TV 沒有登入頁，只能照著手機帳號頁把這串抄過來（docs/11 D3）。遙控器輸入常漏打結尾的
     * `=` 或夾到空白，這兩種補好再驗。解碼後必須剛好 8 bytes，和配對時 [AccountId.decode]
     * 的要求一致；最後一個字元的低位元不合標準的也擋掉，否則打錯一個字會被悄悄改成另一個 id。
     */
    fun normalizeAccountId(text: String): String? {
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.isEmpty() || compact.length > ACCOUNT_ID_MAX_CHARS) return null
        val core = compact.trimEnd('=')
        val padded = core + "=".repeat((4 - core.length % 4) % 4)
        val bytes = runCatching { Base64.getDecoder().decode(padded) }.getOrNull() ?: return null
        if (bytes.size != AccountId.BYTE_LENGTH) return null
        val canonical = Base64.getEncoder().encodeToString(bytes)
        return canonical.takeIf { it == padded }
    }

    fun isAccountIdValid(text: String): Boolean = normalizeAccountId(text) != null

    /** Online ID 的長度範圍（PSN 的規則：3～16 字）。 */
    private val ONLINE_ID_LENGTH: IntRange = 3..16

    /**
     * Account ID 輸入框裡打的東西像什麼（docs/38 B1）。
     *
     * 21 天 178 人在這一欄連撞 830 次格式錯誤，平均每人試 4.7 次，多半是把 Online ID 或 email
     * 打進來：他們不知道 Account ID 是另一串 12 字元的碼。認得出來就當場講清楚、給一條改走登入的路，
     * 不讓人對著同一句「格式不對」一直試。
     *
     * 判斷順序：先看是不是合法的 Account ID（合法的 12 字元 Base64 也可能剛好全是字母數字，
     * 長得像 Online ID，要先排除），再看 `@`，最後才看 Online ID 的字元規則。
     */
    fun classifyAccountIdInput(text: String): AccountIdInputKind {
        val compact = text.filterNot { it.isWhitespace() }
        return when {
            compact.isEmpty() -> AccountIdInputKind.EMPTY
            normalizeAccountId(compact) != null -> AccountIdInputKind.VALID
            '@' in compact -> AccountIdInputKind.LOOKS_EMAIL
            looksLikeOnlineId(compact) -> AccountIdInputKind.LOOKS_ONLINE_ID
            else -> AccountIdInputKind.INVALID
        }
    }

    /** 只有英文字母、數字、`-`、`_`，長度 3～16；有 `=` 的一定是 Base64 打錯，不算。 */
    private fun looksLikeOnlineId(compact: String): Boolean =
        compact.length in ONLINE_ID_LENGTH &&
            compact.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    /** [loginStageOf] 的回傳值；直接進 `login_result` 的維度（`embedded:cancelled:<stage>`）。 */
    const val LOGIN_STAGE_LOADING: String = "loading"
    const val LOGIN_STAGE_SIGNIN: String = "signin"
    const val LOGIN_STAGE_MFA: String = "mfa"
    const val LOGIN_STAGE_CONSENT: String = "consent"
    const val LOGIN_STAGE_REDIRECT: String = "redirect"
    const val LOGIN_STAGE_OTHER: String = "other"

    /** 二階段驗證頁網址裡會出現的字（Sony 叫它 2SV；SPA 的 hash 路由也可能寫成 tsv）。 */
    private val MFA_MARKERS: List<String> = listOf("mfa", "2sv", "tsv", "otp", "verify", "two_step")

    /** 授權同意頁；第一個 authorize 進入頁（我們自己開的那一個）另外排除。 */
    private val CONSENT_MARKERS: List<String> = listOf("consent", "authorize")

    private val SIGNIN_MARKERS: List<String> = listOf("signin", "login")

    /**
     * 內嵌登入頁最近一次走到的網址屬於哪個階段（docs/38 B4）。
     *
     * 21 天 402 人在內嵌登入按了取消，事件上只有一個 `cancelled`，分不出是登入頁根本沒載出來、
     * 看到帳密欄就走了、還是卡在二階段驗證。這裡只看網址，不碰頁面內容。
     *
     * 只拿網域＋路徑＋hash 比對、**不看查詢字串**：我們開的授權網址和 Sony 登入頁的查詢字串都帶著
     * `redirect_uri`、`scope` 這類參數，裡面的字會讓每一頁都被誤判成同一階段。
     * 判斷順序要先 mfa、consent 再 signin：Sony 的二階段驗證與同意頁都掛在 signin 的路徑底下。
     *
     * Sony 的 OAuth 轉址站（`…/oauth/authorize`）登入前後都會經過：實測（2026-12-08）我們開的
     * `auth.api.sonyentertainmentnetwork.com/2.0/oauth/authorize` 先 302 到
     * `ca.account.sony.com/api/v1/oauth/authorize`，再 302 到 `my.account.sony.com/sonyacct/signin/`；
     * 帳密送出後又回到 `ca.account.sony.com/…/oauth/authorize` 才轉去 redirect_uri。光看網址分不出是登入前
     * 還在載、還是登入後等授權，所以由 [signInPageSeen]（這一輪看過登入或二階段驗證頁）決定：
     * 沒看過是 loading，看過是 consent。網路擋 Sony 的地區常在第二跳就被 reset，不能記成卡在同意頁。
     *
     * @param url WebView 最近一次 `onPageStarted`／`doUpdateVisitedHistory` 的網址；還沒有任何頁面時為 null。
     * @param signInPageSeen 這一輪內嵌登入已經走到過 signin／mfa 階段（[LoginStageTracker] 記著）。
     */
    fun loginStageOf(url: String?, signInPageSeen: Boolean = false): String {
        if (url.isNullOrBlank()) return LOGIN_STAGE_LOADING
        if (PsnAccount.isRedirectUrl(url)) return LOGIN_STAGE_REDIRECT
        val lower = url.lowercase(Locale.ROOT)
        val beforeHash = lower.substringBefore('#')
        val fragment = lower.substringAfter('#', missingDelimiterValue = "")
        val path = beforeHash.substringBefore('?')
        // 我們自己開的授權網址（PsnConstants.loginUrl）：它馬上會轉到 Sony 的登入頁，停在這裡就是還在載
        if (path.startsWith(AUTHORIZE_ENTRY)) return LOGIN_STAGE_LOADING
        // Sony 自己的 OAuth 轉址站：登入前是還在載，登入後是在等授權
        if (path.trimEnd('/').endsWith(OAUTH_AUTHORIZE_SUFFIX)) {
            return if (signInPageSeen) LOGIN_STAGE_CONSENT else LOGIN_STAGE_LOADING
        }
        val target = "$path#$fragment"
        return when {
            MFA_MARKERS.any { it in target } -> LOGIN_STAGE_MFA
            CONSENT_MARKERS.any { it in target } -> LOGIN_STAGE_CONSENT
            SIGNIN_MARKERS.any { it in target } -> LOGIN_STAGE_SIGNIN
            else -> LOGIN_STAGE_OTHER
        }
    }

    /** Sony 各個 OAuth 轉址站共同的路徑結尾（`/2.0/oauth/authorize`、`/api/v1/oauth/authorize`…）。 */
    private const val OAUTH_AUTHORIZE_SUFFIX: String = "/oauth/authorize"

    /** [com.dylan.remotepad.core.net.psn.PsnConstants.loginUrl] 的網域＋路徑（不含查詢字串）。 */
    private val AUTHORIZE_ENTRY: String =
        PsnConstants.loginUrl(duid = "").substringBefore('?').lowercase(Locale.ROOT)

    /** 手動輸入的 IPv4 位址。 */
    fun isAddressValid(text: String): Boolean {
        val parts = text.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    /** [AccountLinker] 對「授權碼過期」回報的 reason（見 AccountLinker.toFailure）。 */
    const val EXPIRED_REASON: String = "expired"

    /** 瀏覽器登入貼上的內容裡找不到授權碼（19 A3）；精靈與帳號管理頁共用。 */
    const val NO_CODE_REASON: String = "no_code"

    /** AccountLinker 由 `PsnException.Kind` 換出來的另外四種 reason（見 AccountLinker.toFailure）。 */
    const val NETWORK_REASON: String = "network"
    const val HTTP_REASON: String = "http"
    const val PARSE_REASON: String = "parse"
    const val NOT_FOUND_REASON: String = "not_found"

    /** 手打的 Account ID 格式不對（AccountLinker.linkWithAccountId）。 */
    const val ACCOUNT_ID_FORMAT_REASON: String = "account_id_format"

    /**
     * Account ID 欄裡打的像 Online ID／email，提示第一次出現（docs/38 B1）。
     * 進 `wizard_result` 的失敗原因：`1:fail:account_id_looks_online_id`。
     */
    const val ACCOUNT_ID_LOOKS_ONLINE_ID_REASON: String = "account_id_looks_online_id"
    const val ACCOUNT_ID_LOOKS_EMAIL_REASON: String = "account_id_looks_email"

    /**
     * Account ID 欄停手多久才判斷「像 Online ID／email／格式不對」並顯示提示、報埋點（docs/38 B1 真機回歸）。
     *
     * 逐字判斷的話，手打一個真的 Account ID 打到第 3 個字就會被當成 Online ID（前 11 個字都只有字母數字），
     * 打 email 在打出 `@` 之前也會先被當成 Online ID：提示一路亂跳，`account_id_looks_online_id` 也會多報。
     * 合法與清空不等，按鈕馬上可按。
     */
    const val ACCOUNT_ID_SETTLE_MS: Long = 900L

    /**
     * 「服務沒回應」那一類失敗（27 A2）：不是使用者打錯，換一個輸入也不會好。
     *
     * 網路也算在內：Online ID 查詢連不上時，使用者能做的和服務掛掉一樣，就是改走登入 PSN。
     */
    private val SERVICE_REASONS: Set<String> = setOf(NETWORK_REASON, HTTP_REASON, PARSE_REASON)

    fun isServiceFailure(reason: String): Boolean = reason in SERVICE_REASONS

    /**
     * Online ID 查詢因為服務那一側失敗（27 A2）：要把「登入 PSN」那張大卡直接展開。
     *
     * 以前查詢失敗只回到選擇器、留一行錯誤字，使用者看不出下一步，329 人試過、0 人成功、
     * 只走這條的人七成多卸載。輸入類（not_found）不展開，要改的是輸入。
     */
    fun opensSignInAfterFailure(reason: String, path: AccountPath): Boolean =
        path == AccountPath.ONLINE_ID && isServiceFailure(reason)

    /**
     * 選主機步上點一台主機之後，走免 PIN 還是走 PIN（16 §5.4）。
     *
     * 兩個條件缺一不可：這台主機在 PSN 帳號的清單裡而且沒關掉遠端遊玩，以及手上這個帳號
     * 真的有能打洞的 token（`remoteReady`，見 07 §3.3 的 duid 那一條）。任一個不成立就只剩
     * PIN，而 PIN 需要位址——沒有位址的候選在清單上就會被擋掉，走不到這裡。
     */
    fun registerModeFor(candidate: HostCandidate?, account: StoredAccountSummary?): RegisterMode =
        if (candidate?.canRegisterViaPsn == true && account?.remoteReady == true) {
            RegisterMode.PSN
        } else {
            RegisterMode.PIN
        }

    /**
     * 註冊步的兩種方式（[RegisterChoices]）。
     *
     * 建議的判斷只看一件事：主機在區網上而且已經開機。那時配對碼幾秒就好；主機在待機、
     * 沒回應或不在這個網路上時，抄碼得先去把主機叫醒，免 PIN 反而省事。
     * [address] 另外傳：手動輸入 IP 那條分支沒有 [candidate]，位址只在 flow 上。
     */
    fun registerChoicesFor(
        candidate: HostCandidate?,
        account: StoredAccountSummary?,
        address: String?,
    ): RegisterChoices {
        val psn = registerModeFor(candidate, account) == RegisterMode.PSN
        val pin = !address.isNullOrBlank()
        val recommended = when {
            !psn || !pin -> null
            candidate?.discovered?.state == HostState.READY -> RegisterMode.PIN
            else -> RegisterMode.PSN
        }
        return RegisterChoices(psn = psn, pin = pin, recommended = recommended)
    }

    /**
     * 落到 PIN 時要跟使用者講的原因；能走免 PIN 時回 null。
     *
     * 判斷順序照「使用者最先該處理哪一件」排：沒選清單上的主機、帳號沒登入、第四代這三種
     * 怎麼修都不會變成免 PIN，先講；清單本身沒拉到（過期／連不上）要先修清單，
     * 才輪得到「清單上沒有這台」與「這台沒開遠端遊玩」。
     */
    fun pinReasonFor(
        candidate: HostCandidate?,
        account: StoredAccountSummary?,
        psnError: PsnListError?,
    ): PinReason? = when {
        registerModeFor(candidate, account) == RegisterMode.PSN -> null
        candidate == null -> PinReason.MANUAL_ADDRESS
        account?.remoteReady != true -> PinReason.NOT_SIGNED_IN
        !candidate.isPs5 -> PinReason.GEN4
        candidate.psn == null && psnError == PsnListError.RELOGIN -> PinReason.SIGN_IN_EXPIRED
        candidate.psn == null && psnError == PsnListError.UNREACHABLE -> PinReason.PSN_UNREACHABLE
        candidate.psn == null && candidate.ambiguousName -> PinReason.AMBIGUOUS_NAME
        candidate.psn == null -> PinReason.NOT_ON_ACCOUNT
        else -> PinReason.REMOTE_PLAY_OFF
    }

    /**
     * 這一列現在能不能點。
     *
     * PSN_ONLY 又沒有 token 的那一列是唯一不能點的：免 PIN 走不了（沒 token），PIN 也走不了
     * （沒有區網位址），點進去只會停在一個兩條路都沒有的頁面。卡片上改成說明為什麼。
     */
    fun isCandidateSelectable(candidate: HostCandidate, account: StoredAccountSummary?): Boolean =
        candidate.address != null || registerModeFor(candidate, account) == RegisterMode.PSN

    /**
     * 登入失敗後要不要留在原來的路徑裡。
     *
     * 網頁／內嵌登入失敗時保留：授權碼過期是常態，把人彈回三選一等於廢掉這條路徑
     * （實機回饋 二-4）。Online ID 是查詢，回到清單才看得到失敗原因。
     */
    fun keepAccountPath(path: AccountPath): Boolean = path != AccountPath.ONLINE_ID

    /**
     * 失敗後要不要建議改走其他路徑。
     *
     * 三種情況不建議：授權碼過期（只要重開登入頁拿新碼）、貼上的網址不含授權碼（貼錯了，
     * 換一條路也一樣要複製對的網址，19 A3），以及本地路徑的輸入錯誤（手打 Account ID 打錯字、
     * Online ID 查不到，換一條路也一樣打錯，要改的是輸入）。
     *
     * 本地路徑裡的例外是 Online ID 查詢的服務類失敗（27 A2，[opensSignInAfterFailure]）：
     * 那不是輸入的問題，換成登入 PSN 才走得通。
     */
    fun suggestFallback(reason: String, path: AccountPath): Boolean =
        reason != EXPIRED_REASON &&
            reason != NO_CODE_REASON &&
            (path !in AccountPathAvailability.LOCAL_PATHS || opensSignInAfterFailure(reason, path))

    /**
     * 帳號步的預設人選：先挑真的能用的（有 token 且帶 duid），沒有才退而求其次。
     *
     * 退而求其次也要選：這種帳號至少能完成本機配對，而且讓 Next 不再是灰的，
     * 使用者才不會以為「已存的帳號不能用」；能不能遠端連線由清單上的狀態字說明。
     */
    fun defaultAccountId(
        selectedAccountId: String?,
        accounts: List<StoredAccountSummary>,
    ): String? =
        selectedAccountId
            ?: accounts.firstOrNull { it.remoteReady }?.accountId
            ?: accounts.firstOrNull()?.accountId

    /**
     * 這個帳號要重新登入。
     *
     * 規則本體在 core-data 的 [StoredAccountSummary.signInExpired]（19 A2）：以前只看 access token
     * 的到期時間，登入一小時後就喊過期；現在看 refresh token 還在不在。帳號管理頁、精靈與
     * 帳號列副標都走這裡，講法才不會不一致。
     */
    fun isAccountExpired(account: StoredAccountSummary): Boolean = account.signInExpired

    /**
     * 精簡體檢的「VPN 與過濾」列（19 C3，比照連線醫生 `DoctorRules.vpnStatus`）。
     *
     * 只看「有沒有 VPN」會誤報：把主機拉進同一個網路的自建 VPN／Tailscale 正是推薦的出門玩法，
     * VPN 開著而主機照樣應答就不該給紅燈。主機有沒有應答用體檢步已經有的探索結果
     * （`consoleState != null`，待機也算應答），不另外打探測。
     *
     * @param isVpn null 是網路狀態還沒量到；主機應答了就不必管它，沒應答時照舊算紅燈。
     */
    fun vpnCheckOf(isVpn: Boolean?, consoleAnswered: Boolean): VpnCheck = when {
        isVpn == false -> VpnCheck.CLEAR
        consoleAnswered -> if (isVpn == true) VpnCheck.TUNNEL else VpnCheck.CLEAR
        else -> VpnCheck.BLOCKED
    }
}

/** [WizardRules.vpnCheckOf] 的結果；前兩種都是綠燈，差在說明文字。 */
enum class VpnCheck {
    /** 沒開 VPN。 */
    CLEAR,

    /** VPN 開著，但主機透過它應答了。 */
    TUNNEL,

    /** VPN 開著（或量不到網路）而且主機沒應答。 */
    BLOCKED,
}

/**
 * 精靈的狀態機。只描述「走到哪一步、能不能往下」，網路與儲存都在 ViewModel。
 *
 * @param candidate 選主機步上點中的那一台（16 §5.2）；重新配對時進來就已經有值。
 * @param registerMode 註冊步這一輪走哪一條；免 PIN 失敗後會被改成 [RegisterMode.PIN]。
 * @param generation 只有「手動輸入 IP」那條分支會用到——清單上的主機自己帶世代。
 *   TV 的配對頁仍然有一個獨立的主機類型步，用的也是這個欄位（docs/11 D3）。
 * @param firmware 同上，第四代還要再問韌體區間（02 §3.2 決定能不能用 Online ID）。
 */
data class WizardFlowState(
    val step: WizardStep = WizardStep.WELCOME,
    val candidate: HostCandidate? = null,
    val registerMode: RegisterMode = RegisterMode.PIN,
    val generation: ConsoleGeneration? = null,
    val firmware: ConsoleFirmware? = null,
    val accountId: String? = null,
    val address: String? = null,
    val pin: String = "",
    val consolePin: String = "",
    val countdownStarted: Boolean = false,
    val secondsLeft: Int = 0,
    val paired: Boolean = false,
    /** 從主機管理進來重新配對時帶的主機 id。 */
    val repairHostId: String? = null,
    /**
     * 精靈是直接從選主機步開始的（設定裡的「新增主機」、首頁有帳號時的「設定主機」）。
     * 這時選主機步上按返回是離開精靈：歡迎頁與帳號步使用者根本沒經過，退回去只是繞路（實機回饋）。
     */
    val entryAtConsoles: Boolean = false,
) {
    /**
     * 配對用的協定 target：選中的主機最準，沒有才用手動分支問來的世代與韌體。
     */
    val target: ConsoleTarget? get() = candidate?.target ?: WizardRules.targetOf(generation, firmware)

    /** 這一台是第四代（畫面上主機端設定路徑的兩種寫法）。 */
    val isGen4: Boolean
        get() = candidate?.let { !it.isPs5 } ?: (generation == ConsoleGeneration.GEN4)

    val allowsOnlineId: Boolean get() = WizardRules.allowsOnlineId(target)

    /** 帳號步排在選主機前面，target 未知時 Online ID 仍先出現（WizardRules.offersOnlineId）。 */
    val offersOnlineId: Boolean get() = WizardRules.offersOnlineId(target)

    val pinValid: Boolean get() = WizardRules.isPinValid(pin)

    val consolePinValid: Boolean get() = WizardRules.isConsolePinValid(consolePin)

    /** PIN 與主機密碼都合格才可以送出配對。 */
    val canStartPairing: Boolean get() = pinValid && consolePinValid && !address.isNullOrBlank()

    /** 倒數已經歸零，要請使用者回主機重新取 PIN。 */
    val countdownExpired: Boolean get() = countdownStarted && secondsLeft <= 0

    val canGoNext: Boolean
        get() = when (step) {
            WizardStep.WELCOME -> true
            WizardStep.ACCOUNT -> !accountId.isNullOrBlank()
            // 手動輸入 IP 那條分支不會有 candidate，它只填 address；兩者有一個就算選好了
            WizardStep.CONSOLES -> candidate != null || !address.isNullOrBlank()
            WizardStep.REGISTER -> paired
            WizardStep.CHECK -> true
        }

    /** 歡迎頁沒有上一步；配對完成後不允許退回改設定。 */
    val canGoBack: Boolean
        get() = step != WizardStep.WELCOME && step != WizardStep.CHECK && !paired

    fun next(): WizardFlowState {
        if (!canGoNext) return this
        val target = WizardStep.entries.getOrNull(step.ordinal + 1) ?: return this
        return copy(step = target)
    }

    fun back(): WizardFlowState {
        if (!canGoBack) return this
        val target = WizardStep.entries.getOrNull(step.ordinal - 1) ?: return this
        return copy(step = target)
    }

    fun selectGeneration(value: ConsoleGeneration): WizardFlowState = when (value) {
        ConsoleGeneration.GEN5 -> copy(generation = value, firmware = null)
        ConsoleGeneration.GEN4 -> copy(generation = value)
    }

    fun selectFirmware(value: ConsoleFirmware): WizardFlowState =
        copy(generation = ConsoleGeneration.GEN4, firmware = value)

    fun startCountdown(): WizardFlowState =
        copy(countdownStarted = true, secondsLeft = WizardRules.PAIR_SECONDS)

    /** 每秒呼叫一次；歸零後停住。 */
    fun tick(): WizardFlowState =
        if (!countdownStarted || secondsLeft <= 0) this else copy(secondsLeft = secondsLeft - 1)
}

/**
 * 內嵌登入這一輪走到哪（docs/38 B4）：記最近一次的網址，以及有沒有走到過登入／二階段驗證頁，
 * 取消時交給 [WizardRules.loginStageOf] 分類。網址只留在記憶體裡，不上報、不寫 log。
 * 精靈與帳號管理頁各持有一個；換路徑、重開登入頁、完成時 [reset]。
 */
class LoginStageTracker {
    private var lastUrl: String? = null
    private var signInPageSeen: Boolean = false

    fun record(url: String?) {
        lastUrl = url
        val stage = WizardRules.loginStageOf(url, signInPageSeen)
        if (stage == WizardRules.LOGIN_STAGE_SIGNIN || stage == WizardRules.LOGIN_STAGE_MFA) signInPageSeen = true
    }

    fun reset() {
        lastUrl = null
        signInPageSeen = false
    }

    fun stage(): String = WizardRules.loginStageOf(lastUrl, signInPageSeen)
}
