package com.dylan.remotepad.core.live.chat

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 最近訊息的上限、去重、刪除、本機封鎖，以及同播時疊加只放 Twitch（docs/28 §6.4）。 */
class ChatBufferTest {

    private fun msg(id: String, author: String = "a", platform: String = "twitch", text: String = "hi $id") =
        ChatMessage(id = id, platformId = platform, authorId = author, authorName = author, authorColor = null, text = text, timestampMs = 0L)

    @Test
    fun keepsLatest200() {
        val b = ChatBuffer()
        repeat(250) { b.add(msg("m$it")) }
        val v = b.visible(emptySet())
        assertEquals(200, v.size)
        assertEquals("m50", v.first().id)
        assertEquals("m249", v.last().id)
    }

    @Test
    fun duplicateIdKeptOnce() {
        val b = ChatBuffer()
        assertTrue(b.add(msg("x")))
        assertFalse(b.add(msg("x")))
        // 不同平台同一個 id 是兩則
        assertTrue(b.add(msg("x", platform = "youtube")))
        assertEquals(2, b.size)
    }

    @Test
    fun removeByMessageId() {
        val b = ChatBuffer()
        b.add(msg("1"))
        b.add(msg("2"))
        assertTrue(b.remove("twitch", ChatRemoval(messageId = "1")))
        assertEquals(listOf("2"), b.visible(emptySet()).map { it.id })
        // 被刪過的 id 晚到也不能出現
        assertFalse(b.add(msg("1")))
    }

    @Test
    fun removalBeforeArrival() {
        val b = ChatBuffer()
        b.remove("twitch", ChatRemoval(messageId = "early"))
        assertFalse(b.add(msg("early")))
    }

    @Test
    fun removeByAuthorOnlyThatPlatform() {
        val b = ChatBuffer()
        b.add(msg("1", author = "bad"))
        b.add(msg("2", author = "good"))
        b.add(msg("3", author = "bad", platform = "youtube"))
        assertTrue(b.remove("twitch", ChatRemoval(authorId = "bad")))
        assertEquals(listOf("2", "3"), b.visible(emptySet()).map { it.id })
        // 被禁言的人之後的新訊息照樣進來（禁言到期後能說話）
        assertTrue(b.add(msg("4", author = "bad")))
    }

    @Test
    fun clearAllForOnePlatform() {
        val b = ChatBuffer()
        b.add(msg("1"))
        b.add(msg("2", platform = "youtube"))
        assertTrue(b.remove("twitch", ChatRemoval()))
        assertEquals(listOf("2"), b.visible(emptySet()).map { it.id })
        assertFalse(b.remove("twitch", ChatRemoval()))
    }

    @Test
    fun localBlockFiltersByPlatformAndAuthor() {
        val b = ChatBuffer()
        b.add(msg("1", author = "troll"))
        b.add(msg("2", author = "fan"))
        b.add(msg("3", author = "troll", platform = "youtube"))
        val blocked = setOf(ChatBuffer.blockKey("twitch", "troll"))
        assertEquals(listOf("2", "3"), b.visible(blocked).map { it.id })
        // 封鎖不改緩衝區本身
        assertEquals(3, b.visible(emptySet()).size)
    }

    @Test
    fun simulcastWithTwitchOverlayOnlyTwitch() {
        val visible = listOf(msg("t1"), msg("y1", platform = "youtube"), msg("t2"))
        assertEquals(listOf("t1", "t2"), OverlayRules.overlayMessages(visible, setOf("twitch", "youtube")).map { it.id })
        // 沒有 Twitch 時全部都畫
        assertEquals(3, OverlayRules.overlayMessages(visible, setOf("youtube", "kick")).size)
        // 只播 Twitch 一家時也只會有 Twitch 的（其他平台本來就沒連）
        assertEquals(2, OverlayRules.overlayMessages(visible, setOf("twitch")).size)
    }

    @Test
    fun simulcastAlertRule() {
        val yt = ChatEvent.Follow("youtube", "x")
        val tw = ChatEvent.Follow("twitch", "x")
        assertFalse(OverlayRules.overlayEvent(yt, setOf("twitch", "youtube")))
        assertTrue(OverlayRules.overlayEvent(tw, setOf("twitch", "youtube")))
        assertTrue(OverlayRules.overlayEvent(yt, setOf("youtube")))
    }
}
