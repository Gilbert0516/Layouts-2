package com.dylan.remotepad.promo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.dylan.remotepad.core.data.config.RemoteConfigKeys

/**
 * 交叉導流（21 §2）：把首次進來、但其實沒有主機的人帶去同開發者的另一個 app。
 *
 * 入口兩個：
 * - 首次進入首頁的全屏問卷 [MEDIUM_WELCOME]：「你手上有什麼？」
 *   有主機留在 Relaypad；只有手把去 Gamepad Pro；兩者都沒有去 JoyLink（手機本身當手把）。
 * - 首頁空狀態的「我沒有主機」底部面板 [MEDIUM_HOME_EMPTY]（27 B1）：問卷答過或略過之後，
 *   沒配對主機的人仍有一個常駐出口。這個入口不吃問卷的曝光額度、也不終止問卷，
 *   只受遠端總開關與已安裝判斷管（[homeEmptyTargets]）。
 *
 * ## 打擾額度是一次性的，不是頻控
 * 三條路都通向永久終止：作答（含「略過」與返回鍵）、點任一取得按鈕、曝光次數用盡
 * （沒作答就關掉 app 的人下次還會再看到一次，預設兩次）。任一條走到，這頁這輩子不再出現。
 * 兩個目標都已經裝了的人整段繞過，且不消耗曝光次數。
 *
 * ## 政策邊界（不要動）
 * 只連 Google Play 商店頁（`market://` 優先，沒有商店 app 退 `https`），絕不直下 APK；
 * referrer 只帶 utm 歸因，不帶任何使用者標識；入口一律由使用者主動點，不自動跳轉。
 *
 * 狀態、遠端開關與埋點都抽成 [Hooks]，在 Application 接一次；這個檔不綁任何 SDK。
 */
object CrossPromo {

    interface Hooks {
        fun getBoolean(key: String, default: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
        fun getInt(key: String, default: Int): Int
        fun putInt(key: String, value: Int)

        /** Remote Config 取值；未配置該 key 時必須回 default，不要回 SDK 的零值 */
        fun remoteBoolean(key: String, default: Boolean): Boolean
        fun remoteString(key: String, default: String): String
        fun remoteInt(key: String, default: Int): Int

        /** 埋點上報，value 是入口位置或作答 */
        fun report(event: String, value: String)
    }

    /** 在 Application.onCreate 賦值 */
    lateinit var hooks: Hooks

    /** 推廣目標包名；遠端可改（[Target.remoteKey]），換目標不用發版。 */
    const val DEFAULT_PACKAGE_GAMEPAD = "com.dylan.gamepad.pro"
    const val DEFAULT_PACKAGE_JOYLINK = "com.dylan.dalle3.plus"

    /**
     * 導流目標。[minSdk] 是**目標 app 的** minSdk：低於它的機型在 Play 上只會看到
     * 「你的裝置不相容」，推過去是死路，直接不給按鈕。目前兩個目標都不高於本 app 的 26，
     * 這條門檻等於不擋人，但對方哪天抬高 minSdk 時只改這裡。
     */
    enum class Target(
        val remoteKey: String,
        val defaultPackage: String,
        val minSdk: Int,
        /** 埋點與 referrer 用的短代號，上線後不改 */
        val analyticsValue: String,
    ) {
        GAMEPAD_PRO(RemoteConfigKeys.CROSS_PROMO_PACKAGE_GAMEPAD, DEFAULT_PACKAGE_GAMEPAD, Build.VERSION_CODES.O, ANSWER_GAMEPAD),
        JOYLINK(RemoteConfigKeys.CROSS_PROMO_PACKAGE_JOYLINK, DEFAULT_PACKAGE_JOYLINK, Build.VERSION_CODES.N, ANSWER_JOYLINK),
    }

    // ---- 本地狀態（SharedPreferences key，上線後不改名）----
    private const val PREF_DISMISSED = "cross_promo_dismissed"
    private const val PREF_SHOWN = "cross_promo_shown"

    // ---- 埋點事件（上線後不改名，改一次等於把之前的資料切成兩段）----
    /** 導流入口出現（問卷、首頁空狀態面板）；value 是入口位置 */
    const val EVENT_SHOW = "cross_promo_show"
    /** 點了取得／打開；value 是 `<入口>:<目標>` */
    const val EVENT_CLICK = "cross_promo_click"
    /** 沒有選任何目標就關掉（略過、返回鍵）；value 是入口位置 */
    const val EVENT_DISMISS = "cross_promo_dismiss"
    /** 問卷作答；value 是 [ANSWER_CONSOLE]／[ANSWER_GAMEPAD]／[ANSWER_JOYLINK]／[ANSWER_SKIP] */
    const val EVENT_ANSWER = "cross_promo_answer"

    /** 入口位置：首次進入首頁的全屏問卷；同時是埋點 value 與 referrer 的 utm_medium */
    const val MEDIUM_WELCOME = "welcome_survey"

    /** 入口位置：首頁空狀態的「我沒有主機」底部面板（27 B1）；同時是埋點 value 與 referrer 的 utm_medium */
    const val MEDIUM_HOME_EMPTY = "home_empty"

    /**
     * 入口位置：主機精靈帳號步的「我沒有 PlayStation 帳號或主機」，回首頁後打開同一個面板（docs/38 B2）。
     * 面板與 [MEDIUM_HOME_EMPTY] 是同一個，只有埋點 value 與 utm_medium 分開，好看出是哪個入口帶來的。
     */
    const val MEDIUM_WIZARD_ACCOUNT = "wizard_account"

    const val ANSWER_CONSOLE = "console"
    const val ANSWER_GAMEPAD = "gamepad"
    const val ANSWER_JOYLINK = "joylink"
    const val ANSWER_SKIP = "skip"

    /** 這個目標的包名；遠端配空值時退回預設。 */
    fun targetPackage(target: Target): String =
        hooks.remoteString(target.remoteKey, target.defaultPackage).trim().ifEmpty { target.defaultPackage }

    private fun enabled(): Boolean =
        hooks.remoteBoolean(RemoteConfigKeys.CROSS_PROMO_ENABLED, RemoteConfigKeys.CROSS_PROMO_ENABLED_DEFAULT)

    /** 曝光上限；遠端設 0 等於關掉問卷。 */
    private fun maxShow(): Int =
        hooks.remoteInt(RemoteConfigKeys.CROSS_PROMO_MAX_SHOW, RemoteConfigKeys.CROSS_PROMO_MAX_SHOW_DEFAULT.toInt())
            .coerceAtLeast(0)

    /** 這個目標的按鈕能不能給：遠端總開關 + 目標 app 的系統版本門檻。不看是否已安裝。 */
    fun available(target: Target): Boolean = enabled() && Build.VERSION.SDK_INT >= target.minSdk

    /** 已安裝與否。Android 11+ 要 manifest `<queries>` 才查得到，查不到只會退化成永遠顯示「取得」。 */
    fun isInstalled(context: Context, target: Target): Boolean = runCatching {
        context.packageManager.getPackageInfo(targetPackage(target), 0)
        true
    }.getOrDefault(false)

    /**
     * 首頁問卷要不要出現。同步讀 SharedPreferences，首幀就能決定，不會先閃一下首頁。
     * 兩個目標都已經裝了就沒東西可推，整段繞過且不吃額度。
     */
    fun canShowWelcome(context: Context): Boolean =
        enabled() &&
            !hooks.getBoolean(PREF_DISMISSED, false) &&
            hooks.getInt(PREF_SHOWN, 0) < maxShow() &&
            Target.entries.any { !isInstalled(context, it) }

    /**
     * 記一次曝光並上報。呼叫方要保證一次瀏覽只呼叫一次：Compose 裡用 `rememberSaveable` 記旗標，
     * 別用 `remember`——轉屏或行程被回收後重建會讓同一次瀏覽吃掉兩次額度。
     */
    fun markShown(medium: String) {
        hooks.putInt(PREF_SHOWN, hooks.getInt(PREF_SHOWN, 0) + 1)
        hooks.report(EVENT_SHOW, medium)
    }

    /**
     * 首頁空狀態的面板該放哪幾張卡：遠端總開關開、過了目標 app 的系統版本門檻、而且還沒裝。
     * 空清單＝「我沒有主機」那顆按鈕不畫（總開關關了，或兩個都裝了）。
     * 與問卷不同，這裡不看作答與曝光次數：問卷答過的人回到空狀態，出口仍要在。
     */
    fun homeEmptyTargets(context: Context): List<Target> =
        Target.entries.filter { available(it) && !isInstalled(context, it) }

    /**
     * 只上報一次曝光，不動問卷的曝光計數；給問卷以外的入口用（[MEDIUM_HOME_EMPTY]）。
     * 呼叫方保證一次打開只呼叫一次。
     */
    fun reportShown(medium: String) {
        hooks.report(EVENT_SHOW, medium)
    }

    /** 永久終止，不上報；作答與點按鈕的路徑各自有事件。 */
    fun dismiss() {
        hooks.putBoolean(PREF_DISMISSED, true)
    }

    /** 沒選任何目標就關掉（略過、返回鍵）：永久終止並單獨上報，這個比例是判斷問卷該不該存在的主要依據。 */
    fun dismissByUser(medium: String) {
        dismiss()
        hooks.report(EVENT_DISMISS, medium)
    }

    /** 問卷作答：記結果並永久終止。 */
    fun answer(value: String) {
        hooks.report(EVENT_ANSWER, value)
        dismiss()
    }

    /**
     * 打開目標：已安裝直接啟動對方 app，未安裝（或拿不到啟動 intent，例如剛被卸載）退到 Play 商店頁。
     * 只負責跳轉與 click 埋點；要不要就此終止問卷由呼叫方決定（問卷頁會接著呼叫 [answer]）。
     */
    fun open(context: Context, target: Target, medium: String) {
        hooks.report(EVENT_CLICK, "$medium:${target.analyticsValue}")
        val pkg = targetPackage(target)
        val launch = runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
        if (launch != null) {
            val opened = runCatching {
                context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (opened) return
        }
        openStore(context, pkg, medium)
    }

    /**
     * 商店頁；沒有 Play 商店 app 時退到瀏覽器。referrer 讓 Play Console 的「自訂安裝來源」報表
     * 能按 utm 分組，兩邊都不必接 InstallReferrerClient。
     */
    private fun openStore(context: Context, pkg: String, medium: String) {
        val referrer = Uri.encode("utm_source=relaypad&utm_medium=$medium&utm_campaign=cross_promo")
        val market = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=$pkg&referrer=$referrer"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$pkg&referrer=$referrer"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (_: ActivityNotFoundException) {
            runCatching { context.startActivity(web) }
        }
    }
}
