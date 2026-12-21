package com.dylan.remotepad.feature.hosts.wizard

import com.dylan.remotepad.core.net.psn.PsnConstants
import kotlin.test.Test
import kotlin.test.assertEquals

/** 內嵌登入取消時的階段分類（docs/38 B4）。 */
class LoginStageRulesTest {

    @Test
    fun `no page yet and our own authorize url count as loading`() {
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, WizardRules.loginStageOf(null))
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, WizardRules.loginStageOf(""))
        // 我們自己開的授權網址：查詢字串裡有 redirect_uri、scope，不能因此被判成別的階段
        assertEquals(
            WizardRules.LOGIN_STAGE_LOADING,
            WizardRules.loginStageOf(PsnConstants.loginUrl(duid = "0000000700410080", locale = "en_US")),
        )
    }

    @Test
    fun `sony sign in pages are signin`() {
        assertEquals(
            WizardRules.LOGIN_STAGE_SIGNIN,
            WizardRules.loginStageOf("https://my.account.sony.com/central/signin/?response_type=code&client_id=x"),
        )
        // SPA 的 hash 路由（帳號、密碼兩頁）
        assertEquals(
            WizardRules.LOGIN_STAGE_SIGNIN,
            WizardRules.loginStageOf("https://my.account.sony.com/central/signin/?cid=1#/signin/input/password?entry=%2Fsignin"),
        )
        assertEquals(WizardRules.LOGIN_STAGE_SIGNIN, WizardRules.loginStageOf("https://example.com/Login"))
    }

    @Test
    fun `two step verification wins over the signin path it lives under`() {
        listOf(
            "https://my.account.sony.com/central/signin/#/signin/input/2sv",
            "https://my.account.sony.com/central/signin/#/signin/input/tsv?x=1",
            "https://my.account.sony.com/central/signin/#/signin/mfa",
            "https://my.account.sony.com/central/signin/#/signin/otp",
            "https://id.sonyentertainmentnetwork.com/signin/verify",
            "https://id.sonyentertainmentnetwork.com/two_step/",
        ).forEach { url -> assertEquals(WizardRules.LOGIN_STAGE_MFA, WizardRules.loginStageOf(url), url) }
    }

    @Test
    fun `consent page is consent`() {
        assertEquals(
            WizardRules.LOGIN_STAGE_CONSENT,
            WizardRules.loginStageOf("https://my.account.sony.com/central/signin/#/consent"),
        )
    }

    @Test
    fun `sony authorize hop is loading before sign in and consent after`() {
        // 2026-12-08 實測的轉址鏈第二跳：登入前就會經過，被 reset 的人不能記成卡在同意頁
        val hop = "https://ca.account.sony.com/api/v1/oauth/authorize?client_id=x&redirect_uri=y"
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, WizardRules.loginStageOf(hop))
        assertEquals(WizardRules.LOGIN_STAGE_CONSENT, WizardRules.loginStageOf(hop, signInPageSeen = true))
        assertEquals(
            WizardRules.LOGIN_STAGE_LOADING,
            WizardRules.loginStageOf("https://ca.account.sony.com/api/authz/v3/oauth/authorize/?client_id=x"),
        )
    }

    @Test
    fun `tracker follows the real redirect chain`() {
        val tracker = LoginStageTracker()
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, tracker.stage())
        tracker.record(PsnConstants.loginUrl(duid = "0000000700410080"))
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, tracker.stage())
        tracker.record("https://ca.account.sony.com/api/v1/oauth/authorize?client_id=x")
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, tracker.stage())
        tracker.record("https://my.account.sony.com/sonyacct/signin/?cid=1#/signin/input/id")
        assertEquals(WizardRules.LOGIN_STAGE_SIGNIN, tracker.stage())
        // 帳密送出後回到轉址站：這時才是等授權
        tracker.record("https://ca.account.sony.com/api/v1/oauth/authorize?client_id=x")
        assertEquals(WizardRules.LOGIN_STAGE_CONSENT, tracker.stage())
        tracker.reset()
        tracker.record("https://ca.account.sony.com/api/v1/oauth/authorize?client_id=x")
        assertEquals(WizardRules.LOGIN_STAGE_LOADING, tracker.stage())
    }

    @Test
    fun `redirect url and unknown pages`() {
        assertEquals(
            WizardRules.LOGIN_STAGE_REDIRECT,
            WizardRules.loginStageOf("${PsnConstants.REDIRECT_URL}?code=abc"),
        )
        assertEquals(WizardRules.LOGIN_STAGE_OTHER, WizardRules.loginStageOf("https://www.playstation.com/support/"))
        assertEquals(WizardRules.LOGIN_STAGE_OTHER, WizardRules.loginStageOf("about:blank"))
        // 查詢字串裡的字不算：signin 只出現在參數裡時是 other
        assertEquals(
            WizardRules.LOGIN_STAGE_OTHER,
            WizardRules.loginStageOf("https://www.playstation.com/help?from=signin"),
        )
    }
}
