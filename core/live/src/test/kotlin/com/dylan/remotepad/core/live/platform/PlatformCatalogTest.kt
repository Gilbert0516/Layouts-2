package com.dylan.remotepad.core.live.platform

import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.api.PublishError
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 內建目錄與字串檔的一致性、遠端覆蓋與白名單（docs/28 §6.3）。
 * 直接讀 `src/main` 底下的檔案：Gradle 單測的工作目錄是模組根目錄。
 */
class PlatformCatalogTest {

    private val assetFile = File("src/main/assets/live_platforms.json")
    private val stringsFile = File("src/main/res/values/strings_live_platforms.xml")

    private val builtinText: String by lazy { assetFile.readText() }
    private val builtin: List<PlatformEntry> by lazy {
        PlatformCatalogCodec.normalize(assertNotNull(PlatformCatalogCodec.decode(builtinText)))
    }

    private fun stringNames(): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stringsFile)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val el = nodes.item(i)
            el.attributes.getNamedItem("name").nodeValue to el.textContent
        }
    }

    // ---- 內建目錄 ----

    @Test
    fun builtinParsesEveryEntry() {
        val raw = assertNotNull(PlatformCatalogCodec.decode(builtinText))
        // 逐筆解析時壞掉的會被丟掉；內建檔一筆都不能壞
        val count = Regex("\"id\"\\s*:").findAll(builtinText).count()
        assertEquals(count, raw.size)
        assertEquals(raw.size, builtin.size, "normalize 不該丟掉內建的任何一筆")
    }

    @Test
    fun builtinIdsAreUniqueAndCustomIsLast() {
        val ids = builtin.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(PlatformCatalogCodec.CUSTOM_ID, ids.last())
        assertEquals(PlatformTier.CUSTOM, builtin.last().tier)
        assertNull(builtin.last().ingestUrl)
    }

    @Test
    fun oneClickPlatformsComeFirst() {
        val tiers = builtin.map { it.tier }
        val firstNonOneClick = tiers.indexOfFirst { it != PlatformTier.ONE_CLICK }
        assertEquals(listOf("twitch", "youtube", "kick"), builtin.take(firstNonOneClick).map { it.id })
    }

    @Test
    fun builtinUrlsAreWellFormed() {
        for (e in builtin) {
            e.ingestUrl?.let { assertTrue(PlatformCatalogCodec.isRtmpUrl(it), "${e.id} ingest") }
            if (e.tlsOnly && e.ingestUrl != null) assertTrue(e.ingestUrl!!.startsWith("rtmps://"), "${e.id} tlsOnly")
            e.keyPageUrl?.let { assertNotNull(PlatformCatalogCodec.httpsHost(it), "${e.id} keyPage 要是 https") }
            assertEquals("2026-11-16", e.verifiedOn, e.id)
        }
    }

    @Test
    fun everyResourceKeyExistsInStrings() {
        val names = stringNames()
        for (e in builtin) {
            e.requirementKey?.let { assertTrue(it in names, "缺 $it") }
            assertTrue(e.guideStepKeys.size in 3..6, "${e.id} 步驟數 ${e.guideStepKeys.size}")
            e.guideStepKeys.forEachIndexed { i, key ->
                assertEquals("live_platform_guide_${e.id}_${i + 1}", key)
                assertTrue(key in names, "缺 $key")
            }
            if (e.requirementKey != null) assertEquals("live_platform_req_${e.id}", e.requirementKey)
        }
    }

    @Test
    fun stringsHaveNoOrphansAndFollowCopyRules() {
        val names = stringNames()
        val referenced = builtin.flatMap { listOfNotNull(it.requirementKey) + it.guideStepKeys }.toSet()
        val platformStrings = names.keys.filter { it.startsWith("live_platform_") }
        assertEquals(referenced, platformStrings.toSet(), "strings 檔裡有目錄沒用到的 key")
        for ((name, text) in names) {
            assertFalse(text.contains("forever", ignoreCase = true), name)
            assertFalse(text.contains("no subscription", ignoreCase = true), name)
        }
    }

    @Test
    fun everyPublishErrorHasMessageAndActionStrings() {
        val names = stringNames()
        for (error in PublishError.entries) {
            val advice = PublishErrorAdvice.of(error)
            assertTrue(advice.messageKey in names, "缺 ${advice.messageKey}")
            assertTrue(advice.actions.isNotEmpty())
        }
        for (action in AdviceAction.entries) assertTrue(action.labelKey in names, "缺 ${action.labelKey}")
    }

    @Test
    fun rejectedOffersRequirementsOnlyWhenPlatformHasOne() {
        val tiktok = builtin.first { it.id == "tiktok" }
        val custom = builtin.first { it.id == "custom" }
        assertTrue(AdviceAction.SEE_REQUIREMENTS in PublishErrorAdvice.of(PublishError.REJECTED, tiktok).actions)
        assertFalse(AdviceAction.SEE_REQUIREMENTS in PublishErrorAdvice.of(PublishError.REJECTED, custom).actions)
        assertEquals(AdviceAction.REPASTE_KEY, PublishErrorAdvice.of(PublishError.REJECTED, tiktok).actions.first())
    }

    // ---- 遠端覆蓋 ----

    private fun catalog(remote: String) = AssetPlatformCatalog(
        loadBuiltin = { builtinText },
        remoteConfig = object : AppRemoteConfig {
            override fun string(key: String, default: String): String =
                if (key == RemoteConfigKeys.LIVE_PLATFORM_CATALOG) remote else default
            override fun long(key: String, default: Long): Long = default
            override fun boolean(key: String, default: Boolean): Boolean = default
        },
    )

    @Test
    fun emptyOrBrokenRemoteFallsBackToBuiltin() {
        assertEquals(builtin, catalog("").entries.value)
        assertEquals(builtin, catalog("   ").entries.value)
        assertEquals(builtin, catalog("{not json").entries.value)
        assertEquals(builtin, catalog("""{"id":"twitch"}""").entries.value)
        assertEquals(builtin, catalog("[]").entries.value)
        // 每一筆都缺必填欄位：消毒後是空的，也退回內建
        assertEquals(builtin, catalog("""[{"id":"x"}]""").entries.value)
    }

    @Test
    fun validRemoteReplacesWholeCatalogAndKeepsCustom() {
        val remote = """
            [
              {"id":"newsite","name":"New Site","tier":"TEMPLATE","ingestUrl":"rtmp://ingest.newsite.tv/live",
               "keyPageUrl":"https://dashboard.twitch.tv/settings/stream","order":5,"futureField":123},
              {"id":"twitch","name":"Twitch","tier":"ONE_CLICK","order":1}
            ]
        """.trimIndent()
        val c = catalog(remote)
        val ids = c.entries.value.map { it.id }
        assertEquals(listOf("twitch", "newsite", "custom"), ids)
        // 新平台的 ingest 主機不在內建目錄裡：清掉讓使用者自己貼（見 remoteIngestMustPointAtBuiltinHost）
        assertNull(c.byId("newsite")?.ingestUrl)
        assertTrue(c.byId("newsite")!!.ingestEditable)
        assertNull(c.byId("youtube"))
    }

    @Test
    fun remoteIngestMustPointAtBuiltinHost() {
        val allowed = PlatformCatalogCodec.allowedIngestHosts(builtin)
        assertTrue("ingest.global-contribute.live-video.net" in allowed)
        assertTrue("live.restream.io" in allowed)
        fun ingest(url: String, editable: Boolean = false): PlatformEntry {
            val remote = """[{"id":"t","name":"T","tier":"TEMPLATE","ingestUrl":"$url","ingestEditable":$editable}]"""
            return assertNotNull(catalog(remote).byId("t"))
        }
        // 內建出現過的主機：照收，埠與路徑可以不同
        assertEquals("rtmps://ingest.global-contribute.live-video.net/app", ingest("rtmps://ingest.global-contribute.live-video.net/app").ingestUrl)
        assertEquals("rtmp://LIVE.restream.io:1935/live", ingest("rtmp://LIVE.restream.io:1935/live").ingestUrl)
        assertFalse(ingest("rtmp://live.restream.io/live").ingestEditable)
        // 後台被盜時的典型改法：換成自己的伺服器、帳密騙主機、子網域
        for (bad in listOf(
            "rtmp://evil.example.com/app",
            "rtmps://live.restream.io@evil.example.com/live",
            "rtmp://evil.live.restream.io/live",
            "rtmp://live.restream.io.evil.example.com/live",
        )) {
            val t = ingest(bad)
            assertNull(t.ingestUrl, bad)
            // 不可編輯又沒有位址就開不了播：清掉時一律放開編輯
            assertTrue(t.ingestEditable, bad)
        }
    }

    @Test
    fun builtinMarksPlatformsWhoseKeyChangesEveryStream() {
        val changing = builtin.filter { it.keyChangesEachStream }.map { it.id }.toSet()
        assertEquals(setOf("tiktok", "instagram", "bilibili", "douyu", "wechat_channels"), changing)
    }

    // ---- docs/33 §4.2：金鑰在哪拿、多久過期、有沒有固定金鑰 ----

    @Test
    fun builtinKeyAccessAndKeyLifetime() {
        // 自訂位址沒有「去哪拿」可講，其餘每個平台都要核實過
        for (e in builtin) {
            if (e.id == PlatformCatalogCodec.CUSTOM_ID) {
                assertEquals(KeyAccess.UNKNOWN, e.keyAccess)
            } else {
                assertTrue(e.keyAccess != KeyAccess.UNKNOWN, "${e.id} 缺 keyAccess")
            }
            // 有時限的一定是每場換金鑰的平台
            if (e.keyValidMinutes != null) assertTrue(e.keyChangesEachStream, "${e.id} keyValidMinutes")
        }
        assertEquals(KeyAccess.APP, builtin.first { it.id == "telegram" }.keyAccess)
        assertEquals(KeyAccess.COMPUTER, builtin.first { it.id == "wechat_channels" }.keyAccess)
        assertEquals(5, builtin.first { it.id == "douyu" }.keyValidMinutes)
        assertEquals(120, builtin.first { it.id == "wechat_channels" }.keyValidMinutes)
        assertEquals(setOf("facebook", "rumble"), builtin.filter { it.persistentKeyOptIn }.map { it.id }.toSet())
    }

    @Test
    fun prefilledIngestHostsJoinTheRemoteAllowlist() {
        val allowed = PlatformCatalogCodec.allowedIngestHosts(builtin)
        assertTrue("fa723fc1b171.global-contribute.live-video.net" in allowed)
        assertTrue("rtmp-api.facebook.com" in allowed)
        assertTrue("live-push.bilivideo.com" in allowed)
    }

    @Test
    fun oldRemoteCatalogWithoutNewFieldsStillParses() {
        val remote = """[{"id":"t","name":"T","tier":"TEMPLATE","keyChangesEachStream":true}]"""
        val t = assertNotNull(catalog(remote).byId("t"))
        assertEquals(KeyAccess.UNKNOWN, t.keyAccess)
        assertNull(t.keyValidMinutes)
        assertFalse(t.persistentKeyOptIn)
    }

    @Test
    fun unknownKeyAccessFallsBackInsteadOfDroppingTheEntry() {
        val remote = """[{"id":"t","name":"T","tier":"TEMPLATE","keyAccess":"SOMETHING_NEW"}]"""
        assertEquals(KeyAccess.UNKNOWN, assertNotNull(catalog(remote).byId("t")).keyAccess)
    }

    @Test
    fun keyValidMinutesOutOfRangeIsCleared() {
        fun minutes(value: Int): Int? {
            val remote = """[{"id":"t","name":"T","tier":"TEMPLATE","keyValidMinutes":$value}]"""
            return assertNotNull(catalog(remote).byId("t")).keyValidMinutes
        }
        assertEquals(1, minutes(1))
        assertEquals(1440, minutes(1440))
        assertNull(minutes(0))
        assertNull(minutes(-5))
        assertNull(minutes(1441))
    }

    @Test
    fun remoteEntryWithUnknownTierIsDroppedAlone() {
        val remote = """
            [
              {"id":"a","name":"A","tier":"SOMETHING_NEW"},
              {"id":"b","name":"B","tier":"TEMPLATE"}
            ]
        """.trimIndent()
        assertEquals(listOf("b", "custom"), catalog(remote).entries.value.map { it.id })
    }

    @Test
    fun remoteKeyPageMustBeHttpsOnAllowlistedHost() {
        val allowed = PlatformCatalogCodec.allowedHosts(builtin)
        assertTrue("dashboard.twitch.tv" in allowed)
        fun page(url: String): String? {
            val remote = """[{"id":"t","name":"T","tier":"TEMPLATE","keyPageUrl":"$url"}]"""
            return catalog(remote).byId("t")?.keyPageUrl
        }
        assertEquals("https://dashboard.twitch.tv/settings/stream", page("https://dashboard.twitch.tv/settings/stream"))
        assertEquals("https://Dashboard.Twitch.tv/x", page("https://Dashboard.Twitch.tv/x"))
        assertNull(page("http://dashboard.twitch.tv/settings/stream"))
        assertNull(page("https://evil.example.com/phish"))
        assertNull(page("https://dashboard.twitch.tv@evil.example.com/"))
        assertNull(page("https://dashboard.twitch.tv:8443/"))
        assertNull(page("intent://scan#Intent;scheme=zxing;end"))
        assertNull(page("javascript:alert(1)"))
        // 子網域不算：白名單是完整主機
        assertNull(page("https://evil.dashboard.twitch.tv/"))
    }

    @Test
    fun remoteResourceKeysAreRestricted() {
        val remote = """
            [{"id":"t","name":"T","tier":"TEMPLATE",
              "requirementKey":"app_name",
              "guideStepKeys":["live_platform_guide_t_1","faq_a_extra_controller","live_platform_guide_t_2"]}]
        """.trimIndent()
        val t = assertNotNull(catalog(remote).byId("t"))
        assertNull(t.requirementKey)
        assertEquals(listOf("live_platform_guide_t_1", "live_platform_guide_t_2"), t.guideStepKeys)
    }

    @Test
    fun remoteBadIngestAndOutOfRangeNumbersAreCleaned() {
        val remote = """
            [{"id":"t","name":"T","tier":"TEMPLATE","ingestUrl":"https://not-rtmp.example.com/live",
              "maxBitrateKbps":99999999,"maxFps":240,"maxShortSide":10},
             {"id":"t","name":"Dup","tier":"TEMPLATE"},
             {"id":"Bad Id!","name":"X","tier":"TEMPLATE"}]
        """.trimIndent()
        val entries = catalog(remote).entries.value
        assertEquals(listOf("t", "custom"), entries.map { it.id })
        val t = entries.first()
        assertNull(t.ingestUrl)
        assertEquals(100_000, t.maxBitrateKbps)
        assertEquals(60, t.maxFps)
        assertEquals(360, t.maxShortSide)
    }

    @Test
    fun refreshPicksUpNewRemoteValue() {
        var remote = ""
        val c = AssetPlatformCatalog(
            loadBuiltin = { builtinText },
            remoteConfig = object : AppRemoteConfig {
                override fun string(key: String, default: String): String = remote
                override fun long(key: String, default: Long): Long = default
                override fun boolean(key: String, default: Boolean): Boolean = default
            },
        )
        assertEquals(builtin.size, c.entries.value.size)
        remote = """[{"id":"only","name":"Only","tier":"TEMPLATE"}]"""
        c.refresh()
        assertEquals(listOf("only", "custom"), c.entries.value.map { it.id })
    }

    @Test
    fun missingAssetGivesMinimalCatalog() {
        val c = AssetPlatformCatalog(loadBuiltin = { null }, remoteConfig = AppRemoteConfig.Defaults)
        assertEquals(listOf("custom"), c.entries.value.map { it.id })
    }
}
