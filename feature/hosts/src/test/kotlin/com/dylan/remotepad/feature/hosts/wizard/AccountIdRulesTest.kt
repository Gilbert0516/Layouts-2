package com.dylan.remotepad.feature.hosts.wizard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountIdRulesTest {

    /** bytes 0..7 的標準 Base64。 */
    private val sample = "AAECAwQFBgc="

    @Test
    fun `eight byte base64 is accepted as is`() {
        assertEquals(sample, WizardRules.normalizeAccountId(sample))
        assertTrue(WizardRules.isAccountIdValid(sample))
    }

    @Test
    fun `missing padding and stray spaces are repaired`() {
        assertEquals(sample, WizardRules.normalizeAccountId("AAECAwQFBgc"))
        assertEquals(sample, WizardRules.normalizeAccountId("  AAEC AwQF Bgc= "))
        assertEquals(sample, WizardRules.normalizeAccountId("AAECAwQFBgc=="))
    }

    @Test
    fun `wrong byte length is rejected`() {
        // 7 bytes
        assertNull(WizardRules.normalizeAccountId("AAECAwQFBg=="))
        // 9 bytes
        assertNull(WizardRules.normalizeAccountId("AAECAwQFBgcI"))
    }

    @Test
    fun `invalid characters and empty input are rejected`() {
        assertNull(WizardRules.normalizeAccountId(""))
        assertNull(WizardRules.normalizeAccountId("   "))
        assertNull(WizardRules.normalizeAccountId("AAECAwQFBg*="))
        assertFalse(WizardRules.isAccountIdValid("not an id"))
    }

    @Test
    fun `non canonical trailing bits are rejected`() {
        // 最後一個字元的低 2 位元不為 0：解得出 8 bytes，但不是任何 id 的標準寫法，多半是打錯
        assertNull(WizardRules.normalizeAccountId("AAECAwQFBgd="))
    }

    @Test
    fun `overlong input is rejected before decoding`() {
        assertNull(WizardRules.normalizeAccountId("A".repeat(64)))
    }

    // ---- classifyAccountIdInput（docs/38 B1） ----

    @Test
    fun `valid account ids are classified as valid even when they look like an online id`() {
        assertEquals(AccountIdInputKind.VALID, WizardRules.classifyAccountIdInput(sample))
        // 少了結尾的 = 也合法；剛好全是字母數字，不能被當成 Online ID
        assertEquals(AccountIdInputKind.VALID, WizardRules.classifyAccountIdInput("AAECAwQFBgc"))
        assertEquals(AccountIdInputKind.VALID, WizardRules.classifyAccountIdInput(" AAEC AwQF Bgc= "))
    }

    @Test
    fun `blank input is empty`() {
        assertEquals(AccountIdInputKind.EMPTY, WizardRules.classifyAccountIdInput(""))
        assertEquals(AccountIdInputKind.EMPTY, WizardRules.classifyAccountIdInput("   "))
    }

    @Test
    fun `anything with an at sign looks like an email`() {
        assertEquals(AccountIdInputKind.LOOKS_EMAIL, WizardRules.classifyAccountIdInput("dylan@example.com"))
        assertEquals(AccountIdInputKind.LOOKS_EMAIL, WizardRules.classifyAccountIdInput(" a@b "))
        // 很長的 email 也一樣，不受 Online ID 的長度限制
        assertEquals(
            AccountIdInputKind.LOOKS_EMAIL,
            WizardRules.classifyAccountIdInput("someone.with.a.long.name@example.com"),
        )
    }

    @Test
    fun `short alphanumeric names look like an online id`() {
        assertEquals(AccountIdInputKind.LOOKS_ONLINE_ID, WizardRules.classifyAccountIdInput("dylan_xu"))
        assertEquals(AccountIdInputKind.LOOKS_ONLINE_ID, WizardRules.classifyAccountIdInput("Kratos-1984"))
        assertEquals(AccountIdInputKind.LOOKS_ONLINE_ID, WizardRules.classifyAccountIdInput("abc"))
        assertEquals(AccountIdInputKind.LOOKS_ONLINE_ID, WizardRules.classifyAccountIdInput("a".repeat(16)))
        // 前後空白先去掉再判斷
        assertEquals(AccountIdInputKind.LOOKS_ONLINE_ID, WizardRules.classifyAccountIdInput("  dylan_xu  "))
    }

    @Test
    fun `other malformed input stays invalid`() {
        // 太短、太長
        assertEquals(AccountIdInputKind.INVALID, WizardRules.classifyAccountIdInput("ab"))
        assertEquals(AccountIdInputKind.INVALID, WizardRules.classifyAccountIdInput("a".repeat(17)))
        // 帶 = 的是 Base64 抄錯，不是 Online ID
        assertEquals(AccountIdInputKind.INVALID, WizardRules.classifyAccountIdInput("AAECAwQFBg=="))
        // Online ID 不會有 + / . 這些字元
        assertEquals(AccountIdInputKind.INVALID, WizardRules.classifyAccountIdInput("AAEC+wQF/g"))
        assertEquals(AccountIdInputKind.INVALID, WizardRules.classifyAccountIdInput("dylan.xu"))
    }
}
