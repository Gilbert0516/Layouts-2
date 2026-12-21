package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.platform.AdviceAction
import com.dylan.remotepad.core.live.platform.KeyAccess
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.ParsedStreamInput
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** 開播體驗優化（docs/33）的純邏輯：點平台格子、照上次的開播、開播前要知道、貼上拆分、新增目的地、錯誤動作。 */
class StartFlowRulesTest {

    private fun dest(id: String, platform: String = "twitch", account: String? = null, created: Long = 0) =
        LiveDestination(id = id, platformId = platform, label = id, url = "rtmp://x/app", accountId = account, createdAtMs = created)

    private fun platform(
        id: String,
        tier: PlatformTier = PlatformTier.TEMPLATE,
        freshKey: Boolean = false,
        minutes: Int? = null,
        optIn: Boolean = false,
        access: KeyAccess = KeyAccess.UNKNOWN,
        requirement: String? = null,
    ) = PlatformEntry(
        id = id,
        name = id,
        tier = tier,
        keyChangesEachStream = freshKey,
        keyValidMinutes = minutes,
        persistentKeyOptIn = optIn,
        keyAccess = access,
        requirementKey = requirement,
        maxBitrateKbps = 8000,
        maxShortSide = 1080,
        maxFps = 60,
    )

    // ---- 第 1 項：點平台格子（§4.1） ----

    @Test
    fun platformCellReusesNewestPastedDestination() {
        val saved = listOf(
            dest("old", created = 1),
            dest("new", created = 5),
            dest("login", account = "acc", created = 9),
            dest("yt", platform = "youtube", created = 7),
        )
        assertEquals("new", PlanRules.pastedDestinationFor("twitch", saved)?.id)
        // 一鍵目的地不算：一鍵登入用帳號去重
        assertNull(PlanRules.pastedDestinationFor("kick", listOf(dest("k", platform = "kick", account = "a"))))
        // 加第二路時不能選回計劃裡的那一筆
        assertEquals("old", PlanRules.pastedDestinationFor("twitch", saved, exclude = setOf("new"))?.id)
        assertNull(PlanRules.pastedDestinationFor("twitch", saved, exclude = setOf("new", "old")))
        assertEquals(setOf("twitch", "youtube"), PlanRules.pastedPlatformIds(saved))
    }

    // ---- 第 2 項：面板與導播台照上次的開播（§4.1） ----

    private val catalog = mapOf(
        "twitch" to platform("twitch"),
        "tiktok" to platform("tiktok", freshKey = true),
    )

    private fun resume(last: List<String>, found: List<LiveDestination>, ready: Set<String>) = PlanRules.resumeStep(
        lastIds = last,
        found = found,
        ready = { it.id in ready },
        platform = { catalog[it.platformId] },
    )

    @Test
    fun resumeLandsOnCheckWhenEverythingIsReady() {
        val a = dest("a")
        assertEquals(ResumeStep.CHECK, resume(listOf("a"), listOf(a), ready = setOf("a")))
        // 第二路是每場換金鑰的平台：第 3 步會請使用者貼，照樣落在第 3 步
        val t = dest("t", platform = "tiktok")
        assertEquals(ResumeStep.CHECK, resume(listOf("a", "t"), listOf(a, t), ready = setOf("a")))
    }

    @Test
    fun resumeLandsOnKeyWhenPrimaryChangesKeyEveryStream() {
        val t = dest("t", platform = "tiktok")
        assertEquals(ResumeStep.KEY, resume(listOf("t"), listOf(t), ready = emptySet()))
        // 一鍵目的地不用貼金鑰：就算平台標每場換也不落在第 2 步
        val login = dest("l", platform = "tiktok", account = "acc")
        assertEquals(ResumeStep.CHECK, resume(listOf("l"), listOf(login), ready = setOf("l")))
    }

    @Test
    fun resumeStartsAtPlatformWhenSomethingIsMissing() {
        val a = dest("a")
        assertEquals(ResumeStep.PLATFORM, resume(emptyList(), emptyList(), ready = emptySet()))
        // 上次的有一個被刪了
        assertEquals(ResumeStep.PLATFORM, resume(listOf("a", "gone"), listOf(a), ready = setOf("a")))
        // 沒存金鑰、或一鍵目的地被登出
        assertEquals(ResumeStep.PLATFORM, resume(listOf("a"), listOf(a), ready = emptySet()))
        assertEquals(ResumeStep.PLATFORM, resume(listOf("l"), listOf(dest("l", account = "acc")), ready = emptySet()))
    }

    @Test
    fun resumeNavigatorBacksToPlatformList() {
        val nav = SetupNavigator(SetupEntry.PANEL)
        nav.startAt(SetupStep.CHECK)
        assertEquals(SetupStep.CHECK, nav.current)
        assertEquals(3, nav.indicatorStep)
        assertTrue(nav.back())
        assertEquals(SetupStep.PLATFORM, nav.current)
        assertFalse(nav.back())

        // 已經走到別處再 startAt：先回到第一步，堆疊不會越疊越長
        nav.goTo(SetupStep.KEY)
        nav.goTo(SetupStep.CHECK)
        nav.startAt(SetupStep.KEY)
        assertTrue(nav.back())
        assertEquals(SetupStep.PLATFORM, nav.current)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun onlyPanelAndConsoleResume() {
        assertTrue(SetupEntry.PANEL.resumesLast)
        assertTrue(SetupEntry.CONSOLE.resumesLast)
        assertFalse(SetupEntry.HOME.resumesLast)
        assertFalse(SetupEntry.MANAGE.resumesLast)
    }

    @Test
    fun quickStartAndResumeShareUsability() {
        val t = dest("t", platform = "tiktok")
        assertTrue(PlanRules.usableAgain(t, ready = false, platform = catalog["tiktok"]))
        assertFalse(PlanRules.usableAgain(dest("a"), ready = false, platform = catalog["twitch"]))
        assertTrue(PlanRules.needsFreshKey(t, catalog["tiktok"]))
        assertFalse(PlanRules.needsFreshKey(dest("l", platform = "tiktok", account = "acc"), catalog["tiktok"]))
    }

    // ---- 第 4 項：開播前要知道（§4.2） ----

    @Test
    fun keyNotesPickTheRightLines() {
        val twitch = platform("twitch", access = KeyAccess.BROWSER, requirement = "live_platform_req_twitch")
        val notes = KeyNoteRules.of(twitch)
        assertEquals("live_platform_req_twitch", notes.requirementKey)
        assertEquals(KeyAccessNote.BROWSER, notes.access)
        assertEquals(KeyLifeNote.LongLived, notes.life)
        assertEquals("1080p60", notes.cap?.label)
        assertEquals(8000, notes.cap?.maxBitrateKbps)
    }

    @Test
    fun keyLifeCoversEveryCatalogCombination() {
        assertEquals(KeyLifeNote.LongLived, KeyNoteRules.life(platform("a")))
        // Facebook、Rumble：目錄沒標每場換，但平台預設每場換、可開固定金鑰
        assertEquals(KeyLifeNote.OptInDefault, KeyNoteRules.life(platform("fb", optIn = true)))
        assertEquals(KeyLifeNote.OptInEachStream, KeyNoteRules.life(platform("x", freshKey = true, optIn = true)))
        assertEquals(KeyLifeNote.EachStream, KeyNoteRules.life(platform("tiktok", freshKey = true)))
        // 斗鱼 5 分鐘講分鐘；視頻號 120 分鐘講成 2 小時；90 分鐘不整除就講分鐘
        assertEquals(KeyLifeNote.Window(5, inHours = false), KeyNoteRules.life(platform("douyu", freshKey = true, minutes = 5)))
        assertEquals(KeyLifeNote.Window(2, inHours = true), KeyNoteRules.life(platform("wc", freshKey = true, minutes = 120)))
        assertEquals(KeyLifeNote.Window(90, inHours = false), KeyNoteRules.life(platform("y", freshKey = true, minutes = 90)))
        // 時限比固定金鑰開關優先
        assertEquals(KeyLifeNote.Window(1, inHours = true), KeyNoteRules.life(platform("z", freshKey = true, minutes = 60, optIn = true)))
    }

    @Test
    fun keyNotesHideWhatTheyCannotKnow() {
        // 沒核實過的平台不講金鑰在哪拿
        assertNull(KeyNoteRules.of(platform("a", access = KeyAccess.UNKNOWN)).access)
        // 一鍵登入的畫面不講金鑰的兩行
        val login = KeyNoteRules.of(platform("t", access = KeyAccess.BROWSER, requirement = "r"), includeKeyRows = false)
        assertNull(login.access)
        assertNull(login.life)
        assertEquals("r", login.requirementKey)
        // 自訂伺服器：只剩門檻（沒有）→ 整塊不顯示
        assertTrue(KeyNoteRules.of(platform("custom", tier = PlatformTier.CUSTOM)).isEmpty)
        // 要電腦的平台，沒有掃描器時換一句不提掃碼的
        assertEquals(KeyAccessNote.COMPUTER, KeyNoteRules.access(KeyAccess.COMPUTER, scanAvailable = true))
        assertEquals(KeyAccessNote.COMPUTER_NO_SCAN, KeyNoteRules.access(KeyAccess.COMPUTER, scanAvailable = false))
    }

    @Test
    fun goLiveWindowOnlyForTimedFreshKeys() {
        assertEquals(KeyLifeNote.Window(5, inHours = false), KeyNoteRules.goLiveWindow(platform("douyu", freshKey = true, minutes = 5)))
        assertNull(KeyNoteRules.goLiveWindow(platform("tiktok", freshKey = true)))
        assertNull(KeyNoteRules.goLiveWindow(platform("a", minutes = 5)))
    }

    // ---- 第 6 項：伺服器欄貼整串自動拆（§4.3） ----

    /** 假的解析器：`rtmp://host/app/<key>` 拆成兩半，其餘看不懂。 */
    private val fakeParse: (String) -> ParsedStreamInput? = { raw ->
        val t = raw.trim()
        if (t.startsWith("rtmp://") && t.count { it == '/' } >= 4) {
            ParsedStreamInput(url = t.substringBeforeLast('/'), streamKey = t.substringAfterLast('/'))
        } else {
            null
        }
    }

    @Test
    fun insertedTextFindsThePastedPart() {
        assertEquals("abc", PasteRules.insertedText("", "abc"))
        // 打一個字不算貼上
        assertNull(PasteRules.insertedText("rtmp://a", "rtmp://ab"))
        assertNull(PasteRules.insertedText("abc", "ab"))
        assertNull(PasteRules.insertedText("same", "same"))
        // 貼在預填位址後面
        assertEquals("XYZ", PasteRules.insertedText("rtmp://h/app/", "rtmp://h/app/XYZ"))
        // 選起來整段取代（比原本短也算）：前面相同的 scheme 不算插入的，拆不出來時 splitPasted 會再拆整欄
        assertEquals("n/a/k", PasteRules.insertedText("rtmp://very-long-prefilled/app/", "rtmp://n/a/k"))
    }

    @Test
    fun pastedWholeAddressSplits() {
        val split = PasteRules.splitPasted("", "rtmp://live.example.com/app/live_123_abc", fakeParse)
        assertEquals("rtmp://live.example.com/app", split?.url)
        assertEquals("live_123_abc", split?.streamKey)
        // 貼在預填位址後面：整欄是兩條黏在一起，拆插入的那一段
        val glued = PasteRules.splitPasted("rtmp://pre/live/", "rtmp://pre/live/rtmp://b.example/app/key123456", fakeParse)
        assertEquals("rtmp://b.example/app", glued?.url)
        assertEquals("key123456", glued?.streamKey)
        // 只貼了伺服器位址（拆不出金鑰）：照一般打字處理
        assertNull(PasteRules.splitPasted("", "rtmp://only.example/app", fakeParse))
        // 打字
        assertNull(PasteRules.splitPasted("rtmp://h/app/ke", "rtmp://h/app/key", fakeParse))
    }

    @Test
    fun fixedIngestIsNotOverwritten() {
        assertTrue(StreamUrlRules.urlEditable(null))
        assertTrue(StreamUrlRules.urlEditable(platform("a")))
        val fixed = platform("twitch").copy(ingestUrl = "rtmps://ingest/app", ingestEditable = false)
        assertFalse(StreamUrlRules.urlEditable(fixed))
        assertTrue(StreamUrlRules.urlEditable(fixed.copy(ingestEditable = true)))
    }

    // ---- 第 10 項：「直播目的地」頁新增（§4.7） ----

    @Test
    fun manageEntryHasTwoStepsAndFinishesAfterSave() {
        val nav = SetupNavigator(SetupEntry.MANAGE)
        assertEquals(SetupStep.PLATFORM, nav.current)
        assertEquals(2, nav.totalSteps)
        assertEquals(1, nav.indicatorStep)
        nav.goTo(SetupStep.KEY)
        assertEquals(2, nav.indicatorStep)
        assertTrue(SetupEntry.MANAGE.manageOnly)
        // 新增目的地存好就結束：不管是不是從別的地方帶進來的狀態，都不進第 3 步
        assertEquals(AfterSave.FINISH, SetupRules.afterSave(SetupEntry.MANAGE, adding = false, fixing = false))
        assertEquals(AfterSave.FINISH, SetupRules.afterSave(SetupEntry.MANAGE, adding = true, fixing = true))
    }

    @Test
    fun afterSaveForOtherEntries() {
        SetupEntry.entries.filterNot { it.manageOnly }.forEach { entry ->
            assertEquals(AfterSave.CHECK, SetupRules.afterSave(entry, adding = false, fixing = false))
            assertEquals(AfterSave.ATTACH_EXTRA, SetupRules.afterSave(entry, adding = true, fixing = false))
            // 連線測試的「修正」：回原本的第 3 步，計劃不動
            assertEquals(AfterSave.BACK_TO_CHECK, SetupRules.afterSave(entry, adding = false, fixing = true))
        }
    }

    @Test
    fun fixNavigatorReturnsToTheSameCheck() {
        val nav = SetupNavigator(SetupEntry.PANEL)
        nav.goTo(SetupStep.KEY)
        nav.goTo(SetupStep.CHECK)
        // 「修正」：去第 2 步改那一筆，存好 returnTo 回同一個第 3 步
        nav.goTo(SetupStep.KEY)
        nav.returnTo(SetupStep.CHECK)
        assertEquals(SetupStep.CHECK, nav.current)
        assertTrue(nav.back())
        assertEquals(SetupStep.KEY, nav.current)
    }

    // ---- 第 9 項：錯誤列的動作（§4.6） ----

    @Test
    fun outputFixActionsFollowCoreAdvice() {
        val tiktok = platform("tiktok", requirement = "live_platform_req_tiktok")
        assertEquals(
            listOf(AdviceAction.REPASTE_KEY, AdviceAction.SEE_REQUIREMENTS),
            OutputFixRules.actions(PublishError.REJECTED, tiktok, oneClick = false, hasRequirementText = true),
        )
        // 門檻文字取不到就不給那顆
        assertEquals(
            listOf(AdviceAction.REPASTE_KEY),
            OutputFixRules.actions(PublishError.REJECTED, tiktok, oneClick = false, hasRequirementText = false),
        )
        // 一鍵目的地沒有金鑰可以貼：換成再試一次（引擎重新向平台要），不重複
        assertEquals(
            listOf(AdviceAction.RETRY),
            OutputFixRules.actions(PublishError.TLS, null, oneClick = true, hasRequirementText = false),
        )
        assertEquals(
            listOf(AdviceAction.EDIT_SERVER, AdviceAction.CHECK_NETWORK),
            OutputFixRules.actions(PublishError.DNS, null, oneClick = false, hasRequirementText = false),
        )
        assertTrue(OutputFixRules.opensFixDialog(AdviceAction.REPASTE_KEY))
        assertTrue(OutputFixRules.opensFixDialog(AdviceAction.EDIT_SERVER))
        assertFalse(OutputFixRules.opensFixDialog(AdviceAction.RETRY))
    }
}
