package com.dylan.remotepad.core.live.chat

import com.dylan.remotepad.core.live.chat.twitch.EventSubFrame
import com.dylan.remotepad.core.live.chat.twitch.EventSubParser
import com.dylan.remotepad.core.live.chat.twitch.TwitchEventMapper
import com.dylan.remotepad.core.live.chat.twitch.TwitchItem
import com.dylan.remotepad.core.live.chat.twitch.TwitchSubscriptions
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** EventSub 訊框與各訂閱類型的解析，樣本取自 dev.twitch.tv 官方文件（2026-11-16）。 */
class EventSubParserTest {

    @Test
    fun welcome() {
        val f = assertIs<EventSubFrame.Welcome>(EventSubParser.parse(EventSubSamples.welcome()))
        assertEquals("AQoQILE98gtqShGmLD7AM6yJThAB", f.sessionId)
        assertEquals(10, f.keepaliveSec)
        assertEquals("96a3f3b5-5dec-4eed-908e-e11ee657416c", f.messageId)
    }

    @Test
    fun keepalive() {
        assertIs<EventSubFrame.Keepalive>(EventSubParser.parse(EventSubSamples.keepalive()))
    }

    @Test
    fun notification() {
        val f = assertIs<EventSubFrame.Notification>(EventSubParser.parse(EventSubSamples.followNotification()))
        assertEquals("channel.follow", f.subscriptionType)
        assertEquals("Awesome_User", f.event["user_name"]?.jsonPrimitive?.content)
        // 2022-11-16T10:11:12.464757833Z
        assertEquals(1668593472464L, f.timestampMs)
    }

    @Test
    fun reconnectKeepsUrlAsIs() {
        val f = assertIs<EventSubFrame.Reconnect>(EventSubParser.parse(EventSubSamples.reconnect()))
        assertEquals("wss://eventsub.wss.twitch.tv?...", f.reconnectUrl)
    }

    @Test
    fun revocation() {
        val f = assertIs<EventSubFrame.Revocation>(EventSubParser.parse(EventSubSamples.revocation))
        assertEquals("channel.follow", f.subscriptionType)
        assertEquals("authorization_revoked", f.status)
    }

    @Test
    fun garbageIsUnknownNotCrash() {
        assertIs<EventSubFrame.Unknown>(EventSubParser.parse("not json"))
        assertIs<EventSubFrame.Unknown>(EventSubParser.parse("""{"metadata":{"message_type":"something_new"}}"""))
        assertIs<EventSubFrame.Unknown>(EventSubParser.parse("""{"metadata":{"message_type":"session_welcome"},"payload":{}}"""))
    }

    // ---- 各訂閱類型 ----

    private fun map(type: String, event: String): TwitchItem? {
        val f = assertIs<EventSubFrame.Notification>(EventSubParser.parse(EventSubSamples.wrap(type, event)))
        return TwitchEventMapper.map(f.subscriptionType, f.event, f.timestampMs, nowMs = 0L)
    }

    @Test
    fun chatMessage() {
        val item = assertIs<TwitchItem.Message>(map(TwitchSubscriptions.CHAT_MESSAGE, EventSubSamples.chatMessageEvent))
        val m = item.message
        assertEquals("cc106a89-1814-919d-454c-f4f2f970aae7", m.id)
        assertEquals("twitch", m.platformId)
        assertEquals("4145994", m.authorId)
        assertEquals("viewer32", m.authorName)
        assertEquals(0xFF00FF7F.toInt(), m.authorColor)
        assertEquals("Hi chat", m.text)
        assertTrue(m.isModerator)
        assertTrue(m.isSubscriber)
        assertEquals(false, m.isBroadcaster)
        assertEquals("viewer32", item.login)
        assertTrue(m.timestampMs > 0)
    }

    @Test
    fun broadcasterOwnMessageIsMarked() {
        val own = EventSubSamples.chatMessageEvent.replace("\"chatter_user_id\": \"4145994\"", "\"chatter_user_id\": \"1971641\"")
        val m = assertIs<TwitchItem.Message>(map(TwitchSubscriptions.CHAT_MESSAGE, own)).message
        assertTrue(m.isBroadcaster)
    }

    @Test
    fun emptyColorIsNull() {
        val noColor = EventSubSamples.chatMessageEvent.replace("\"#00FF7F\"", "\"\"")
        assertNull(assertIs<TwitchItem.Message>(map(TwitchSubscriptions.CHAT_MESSAGE, noColor)).message.authorColor)
    }

    @Test
    fun messageDelete() {
        val r = assertIs<TwitchItem.Removal>(map(TwitchSubscriptions.CHAT_MESSAGE_DELETE, EventSubSamples.messageDeleteEvent)).removal
        assertEquals(ChatRemoval(messageId = "ab24e0b0-2260-4bac-94e4-05eedd4ecd0e"), r)
    }

    @Test
    fun clearUserMessages() {
        val r = assertIs<TwitchItem.Removal>(map(TwitchSubscriptions.CHAT_CLEAR_USER, EventSubSamples.clearUserMessagesEvent)).removal
        assertEquals(ChatRemoval(authorId = "7734"), r)
    }

    @Test
    fun clearAll() {
        val r = assertIs<TwitchItem.Removal>(map(TwitchSubscriptions.CHAT_CLEAR, EventSubSamples.clearEvent)).removal
        assertEquals(ChatRemoval(), r)
    }

    @Test
    fun follow() {
        val e = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.FOLLOW, EventSubSamples.followEvent)).event
        assertEquals(ChatEvent.Follow("twitch", "Cool_User"), e)
    }

    @Test
    fun subscribeSkipsGiftRecipients() {
        val e = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.SUBSCRIBE, EventSubSamples.subscribeEvent(isGift = false))).event
        assertEquals(ChatEvent.Subscribe("twitch", "Cool_User", months = null, gifted = false), e)
        // 送禮的每個收禮人各來一則 is_gift=true，跳 alert 的是 gift 那一則
        assertNull(map(TwitchSubscriptions.SUBSCRIBE, EventSubSamples.subscribeEvent(isGift = true)))
    }

    @Test
    fun gift() {
        val e = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.SUBSCRIPTION_GIFT, EventSubSamples.giftEvent)).event
        assertEquals(ChatEvent.Subscribe("twitch", "Cool_User", months = null, gifted = true), e)
        val anon = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.SUBSCRIPTION_GIFT, EventSubSamples.anonymousGiftEvent)).event
        assertEquals("", anon.userName)
    }

    @Test
    fun resub() {
        val e = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.SUBSCRIPTION_MESSAGE, EventSubSamples.resubEvent)).event
        assertEquals(ChatEvent.Subscribe("twitch", "Cool_User", months = 15, gifted = false), e)
    }

    @Test
    fun cheer() {
        val e = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.CHEER, EventSubSamples.cheerEvent)).event
        assertEquals(ChatEvent.Cheer("twitch", "Cool_User", amount = 1000, unit = "bits"), e)
    }

    @Test
    fun raid() {
        val e = assertIs<TwitchItem.Event>(map(TwitchSubscriptions.RAID, EventSubSamples.raidEvent)).event
        assertEquals(ChatEvent.Raid("twitch", "Cool_User", viewers = 9001), e)
    }

    @Test
    fun unknownTypeIgnored() {
        assertNull(map("channel.poll.begin", "{}"))
    }

    @Test
    fun parseColor() {
        assertEquals(0xFF1E90FF.toInt(), TwitchEventMapper.parseColor("#1E90FF"))
        assertNull(TwitchEventMapper.parseColor(""))
        assertNull(TwitchEventMapper.parseColor("#FFF"))
        assertNull(TwitchEventMapper.parseColor("#GGGGGG"))
    }

    @Test
    fun subscriptionsCoverBriefAndUseDocumentedVersions() {
        val specs = TwitchSubscriptions.forChannel("1337")
        val byType = specs.associateBy { it.type }
        assertEquals("2", byType.getValue("channel.follow").version)
        assertEquals("1", byType.getValue("channel.chat.message").version)
        assertTrue(byType.getValue("channel.chat.message").essential)
        assertEquals(1, specs.count { it.essential })
        // 第一個要是必要的聊天訂閱（welcome 之後要最先建）
        assertEquals("channel.chat.message", specs.first().type)
        // raid 只能帶 from 或 to 其中一個
        assertEquals(setOf("to_broadcaster_user_id"), byType.getValue("channel.raid").condition.keys)
        // 每個需要的 scope 都在給登入那一批的清單裡
        specs.mapNotNull { it.scope }.forEach { assertTrue(it in TwitchSubscriptions.SCOPES, it) }
    }
}
