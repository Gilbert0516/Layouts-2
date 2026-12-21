package com.dylan.remotepad.core.live.chat

import android.content.Context
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.R
import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.ChatOverlaySettings
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.engine.OverlayFeed
import com.dylan.remotepad.core.live.engine.OverlayFrame
import com.dylan.remotepad.core.live.engine.scene.SceneGeometry
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.PlatformConnector
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天室的總管（docs/28 L7，§5.1、§5.4、§6.4、§10）。
 *
 * - 引擎開播時呼叫 [onLiveStarted]：依目的地找平台與帳號，有一鍵登入的帳號、使用條款同意過、Remote Config
 *   `live_chat_enabled` 開著才連聊天室。結束時 [onLiveEnded] 全部斷開、清空。
 * - 合併各平台的訊息給面板（[recent]），同時把最近幾則畫成聊天疊加（[chat]）、把事件排成 alert（[alert]），
 *   每 30 秒問一次觀看人數（[viewers]）。
 * - 同播裡有 Twitch 時，畫進直播的聊天與 alert 只放 Twitch 的（docs/28 §6.4）；面板照樣合併。
 *
 * 執行緒：所有狀態只在聊天執行緒（[ExecutorChatScheduler]）上改；公開方法可以從任何執行緒呼叫，
 * 自己 post 過去。
 *
 * 聊天內容與作者名只在記憶體裡（最近 200 則），不進 log、不進埋點、不寫檔。
 */
@Singleton
internal class LiveChatHubImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val destinationStore: DestinationStore,
    private val connectors: PlatformConnectors,
    private val remoteConfig: AppRemoteConfig,
    /** Lazy：引擎本身依賴 `Set<OverlayFeed>`（就是這個類別），直接注入會形成循環。 */
    private val controller: dagger.Lazy<LiveController>,
    private val prefs: ChatPrefsStore,
    private val clientFactory: ChatClientFactory,
    private val speaker: ChatSpeaker,
    private val scheduler: ExecutorChatScheduler,
) : LiveChatHub, OverlayFeed {

    private val scope = CoroutineScope(SupervisorJob() + scheduler.dispatcher)
    private val painters by lazy { ChatPainters(context) }
    private val log = ChatLog.ANDROID

    private val _recent = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val recent: StateFlow<List<ChatMessage>> = _recent

    private val _connections = MutableStateFlow<Map<String, ChatConnectionState>>(emptyMap())
    override val connections: StateFlow<Map<String, ChatConnectionState>> = _connections

    override val termsAccepted: StateFlow<Boolean> = prefs.termsAccepted
    override val readAloud: StateFlow<Boolean> = prefs.readAloud

    override fun chatAvailable(): Boolean = chatEnabled() && runCatching {
        connectors.all.any { it.available && clientFactory.supports(it.platformId) }
    }.getOrDefault(false)

    private val _chat = MutableStateFlow<OverlayFrame?>(null)
    override val chat: StateFlow<OverlayFrame?> = _chat

    private val _alert = MutableStateFlow<OverlayFrame?>(null)
    override val alert: StateFlow<OverlayFrame?> = _alert

    private val _viewers = MutableStateFlow<Int?>(null)
    override val viewers: StateFlow<Int?> = _viewers

    // ---- 以下只在聊天執行緒上碰 ----

    private class Candidate(val platformId: String, val accountId: String, val connector: PlatformConnector)

    private class Slot(val platformId: String, val client: LiveChatClient)

    private inner class LiveRun(
        val canvas: CanvasSize,
        /** 目的地的平台（同播規則看這個）。 */
        val platforms: Set<String>,
        val candidates: List<Candidate>,
        val startedWallMs: Long,
    ) {
        val job = SupervisorJob(scope.coroutineContext[Job])
        val runScope = CoroutineScope(scope.coroutineContext + job)
        val slots = LinkedHashMap<String, Slot>() // key：accountId
    }

    private var active: LiveRun? = null
    private val buffer = ChatBuffer()

    /** reportUrl 會從主執行緒來，給它一份不用鎖就能讀的快照。 */
    @Volatile private var reportSources: Map<String, LiveChatClient> = emptyMap()

    private var chatVersion = 0L
    private var chatJob: Job? = null
    private var lastChatDrawMs = Long.MIN_VALUE / 2

    private val alerts = AlertQueue<ChatEvent>()
    private var alertJob: Job? = null
    private var alertItem: ChatEvent? = null
    private var alertSteps: List<android.graphics.Bitmap> = emptyList()
    private var alertShownStep = 0
    private var alertVersion = 0L

    /** 同一場直播裡同一個人追蹤兩次（取消再追蹤的洗版手法）只跳一次。 */
    private val followed = HashSet<String>()

    // ---- OverlayFeed ----

    override fun onLiveStarted(destinationIds: List<String>, canvas: CanvasSize) {
        scope.launch { startLive(destinationIds, canvas) }
    }

    override fun onLiveEnded() {
        scope.launch { endLive() }
    }

    // ---- LiveChatHub ----

    override fun acceptTerms() {
        prefs.acceptTerms()
        scope.launch { active?.let(::connectClients) }
    }

    override fun setReadAloud(on: Boolean) {
        prefs.setReadAloud(on)
        if (!on) speaker.stop()
    }

    override suspend fun send(text: String): Boolean {
        val clients = withContext(scheduler.dispatcher) { active?.slots?.values?.map { it.client }.orEmpty() }
        if (clients.isEmpty() || text.isBlank()) return false
        // 同播時兩邊都發：主播在面板打一句話，兩個平台的觀眾都看得到
        return withContext(Dispatchers.IO) {
            clients.map { c -> async { runCatching { c.send(text) }.getOrDefault(false) } }.awaitAll().any { it }
        }
    }

    override suspend fun deleteMessage(message: ChatMessage): Boolean {
        val client = clientFor(message.platformId) ?: return false
        val ok = runCatching { client.deleteMessage(message.id) }.getOrDefault(false)
        // 平台隨後也會送刪除事件；先在本機拿掉，面板上馬上看到
        if (ok) withContext(scheduler.dispatcher) { applyRemoval(message.platformId, ChatRemoval(messageId = message.id)) }
        return ok
    }

    override suspend fun timeout(message: ChatMessage, seconds: Int?): Boolean {
        val client = clientFor(message.platformId) ?: return false
        val ok = runCatching { client.timeout(message.authorId, seconds) }.getOrDefault(false)
        if (ok) withContext(scheduler.dispatcher) { applyRemoval(message.platformId, ChatRemoval(authorId = message.authorId)) }
        return ok
    }

    override fun blockLocally(message: ChatMessage) {
        prefs.block(ChatBuffer.blockKey(message.platformId, message.authorId))
        scope.launch {
            publishRecent()
            markChatDirty()
        }
    }

    override fun reportUrl(message: ChatMessage): String? {
        val source = reportSources[message.platformId] as? ReportLinkSource
        return source?.reportUrl(message) ?: ReportLinks.fallback(message)
    }

    // ---- 開播與收播 ----

    private fun startLive(destinationIds: List<String>, canvas: CanvasSize) {
        if (active != null) endLive()
        val all = destinationStore.destinations.value
        val dests = destinationIds.mapNotNull { id -> all.firstOrNull { it.id == id } }
        val platforms = dests.map { it.platformId }.toSet()
        val candidates = dests.mapNotNull { d ->
            val accountId = d.accountId ?: return@mapNotNull null
            val connector = connectors.forAccount(accountId) ?: connectors.forPlatform(d.platformId) ?: return@mapNotNull null
            Candidate(d.platformId, accountId, connector)
        }.distinctBy { it.accountId }

        val current = LiveRun(canvas, platforms, candidates, System.currentTimeMillis())
        active = current

        // 每個目的地的平台先給一個狀態：有機會連的是 DISCONNECTED（等同意條款），其餘 UNSUPPORTED
        val chatEnabled = chatEnabled()
        val candidatePlatforms = candidates.map { it.platformId }.toSet()
        _connections.value = platforms.associateWith { p ->
            if (chatEnabled && p in candidatePlatforms && clientFactory.supports(p)) ChatConnectionState.DISCONNECTED else ChatConnectionState.UNSUPPORTED
        }

        connectClients(current)
        watchSettings(current)
        pollViewers(current)
    }

    private fun endLive() {
        val current = active ?: return
        active = null
        current.job.cancel()
        current.slots.values.forEach { runCatching { it.client.close() } }
        reportSources = emptyMap()
        buffer.clear()
        followed.clear()
        alerts.clear()
        alertJob?.cancel()
        alertJob = null
        alertItem = null
        alertSteps = emptyList()
        alertShownStep = 0
        chatJob?.cancel()
        chatJob = null
        _recent.value = emptyList()
        _chat.value = null
        _alert.value = null
        _viewers.value = null
        _connections.value = emptyMap()
        speaker.shutdown()
    }

    /** 條件都滿足才建 client；開播後才同意條款時再叫一次就會補連。 */
    private fun connectClients(current: LiveRun) {
        if (active !== current || !chatEnabled() || !prefs.termsAccepted.value) return
        for (c in current.candidates) {
            if (current.slots.containsKey(c.accountId)) continue
            val client = clientFactory.create(c.platformId, c.accountId, c.connector)
            if (client == null) {
                setConnection(c.platformId, ChatConnectionState.UNSUPPORTED)
                continue
            }
            current.slots[c.accountId] = Slot(c.platformId, client)
            val rs = current.runScope
            rs.launch { client.state.collect { setConnection(c.platformId, it) } }
            rs.launch { client.messages.collect { onMessage(current, it) } }
            rs.launch { client.removals.collect { applyRemoval(c.platformId, it) } }
            rs.launch { client.events.collect { onEvent(current, it) } }
            client.connect()
        }
        reportSources = current.slots.values.associate { it.platformId to it.client }
    }

    private fun setConnection(platformId: String, state: ChatConnectionState) {
        if (active == null) return
        _connections.value = _connections.value + (platformId to state)
    }

    /** 設定一改（位置、透明度、版面、開關）就重畫；alert 被關掉時清掉排隊的。 */
    private fun watchSettings(current: LiveRun) {
        current.runScope.launch {
            controller.get().effective
                .map { OverlayKey.of(it) }
                .distinctUntilChanged()
                .collect { key ->
                    markChatDirty()
                    if (!key.alertsEnabled) clearAlerts()
                }
        }
    }

    /** @param watermarkCorner side 版面的聊天格子會讓浮水印（[SceneGeometry.regions]），換角落或開關浮水印也要重畫 */
    private data class OverlayKey(
        val chatOverlay: ChatOverlaySettings,
        val layoutId: String,
        val orientation: LiveOrientation,
        val camera: CameraSettings,
        val alertsEnabled: Boolean,
        val watermarkCorner: Corner?,
    ) {
        companion object {
            fun of(s: LiveSettings) =
                OverlayKey(s.chatOverlay, s.layoutId, s.orientation, s.camera, s.alertsEnabled, watermarkCornerOf(s))

            /**
             * 有畫浮水印時它在哪個角，沒畫時 null。`effective` 的 watermarkEnabled 已經把強制顯示算進去了，
             * 跟 `ScenePlanner.showsWatermark` 的結果一樣。
             */
            fun watermarkCornerOf(s: LiveSettings): Corner? = s.watermarkCorner.takeIf { s.watermarkEnabled }
        }
    }

    /**
     * 觀看人數（docs/28 §5.4）：每 30 秒向各連接器問一次，多平台加總；都沒有就 null。
     * 這不是聊天室連線，條款沒同意、`live_chat_enabled` 關著也照問（膠囊與總結頁的最高觀看要用）。
     */
    private fun pollViewers(current: LiveRun) {
        val sources = current.candidates
        if (sources.isEmpty()) return
        current.runScope.launch {
            delay(VIEWERS_FIRST_DELAY_MS)
            while (isActive) {
                val counts = withContext(Dispatchers.IO) {
                    sources.map { s -> async { runCatching { s.connector.viewerCount(s.accountId) }.getOrNull() } }.awaitAll()
                }
                if (active !== current) return@launch
                _viewers.value = counts.filterNotNull().takeIf { it.isNotEmpty() }?.sum()
                delay(VIEWERS_INTERVAL_MS)
            }
        }
    }

    // ---- 訊息、刪除、事件 ----

    private fun onMessage(current: LiveRun, message: ChatMessage) {
        if (active !== current || !buffer.add(message)) return
        val blocked = prefs.blocked.value
        _recent.value = buffer.visible(blocked)
        markChatDirty()
        maybeSpeak(current, message, blocked)
    }

    private fun applyRemoval(platformId: String, removal: ChatRemoval) {
        if (active == null) return
        if (buffer.remove(platformId, removal)) {
            publishRecent()
            markChatDirty()
        }
    }

    private fun publishRecent() {
        if (active == null) return
        _recent.value = buffer.visible(prefs.blocked.value)
    }

    private fun maybeSpeak(current: LiveRun, message: ChatMessage, blocked: Set<String>) {
        if (!prefs.readAloud.value) return
        // 自己打的不唸；開播前的舊留言（YouTube 第一頁）不唸
        if (message.isBroadcaster) return
        if (message.timestampMs < current.startedWallMs - OLD_MESSAGE_SLACK_MS) return
        if (ChatBuffer.blockKey(message.platformId, message.authorId) in blocked) return
        val line = ReadAloudText.line(message.authorName, message.text) { author, text ->
            context.getString(R.string.live_chat_read_aloud_line, author, text)
        } ?: return
        speaker.speak(line)
    }

    private fun onEvent(current: LiveRun, event: ChatEvent) {
        if (active !== current) return
        if (!controller.get().effective.value.alertsEnabled) return
        if (!OverlayRules.overlayEvent(event, current.platforms)) return
        if (event is ChatEvent.Follow && !followed.add("${event.platformId}:${event.userName}")) return
        alerts.offer(event)
        if (alertJob?.isActive != true) tickAlert()
    }

    // ---- 聊天疊加 ----

    /** 有變動就排一次重畫；距離上次重畫不到 [CHAT_MIN_INTERVAL_MS] 就等到那時候（每秒最多約 4 次）。 */
    private fun markChatDirty() {
        val current = active ?: return
        if (chatJob?.isActive == true) return
        val wait = (lastChatDrawMs + CHAT_MIN_INTERVAL_MS - scheduler.nowMs()).coerceAtLeast(0L)
        chatJob = current.runScope.launch {
            if (wait > 0) delay(wait)
            drawChat(current)
        }
    }

    private fun drawChat(current: LiveRun) {
        if (active !== current) return
        lastChatDrawMs = scheduler.nowMs()
        val eff = controller.get().effective.value
        if (!eff.chatOverlay.enabled) {
            _chat.value = null
            return
        }
        val canvas = current.canvas
        // 雙格式時以主畫布為準（onLiveStarted 給的就是主畫布）
        val orientation = if (canvas.width >= canvas.height) LiveOrientation.LANDSCAPE else LiveOrientation.PORTRAIT
        // 浮水印的角落要跟場景規劃傳的一樣，side 版面的聊天格子才會一樣大（點陣圖照這個大小畫）
        val rect = SceneGeometry.regions(eff.layoutId, orientation, canvas, eff.camera, eff.chatOverlay, OverlayKey.watermarkCornerOf(eff)).chat
        val messages = OverlayRules.overlayMessages(buffer.visible(prefs.blocked.value), current.platforms).takeLast(MAX_OVERLAY_ENTRIES)
        if (rect == null || messages.isEmpty()) {
            _chat.value = null
            return
        }
        val (w, h) = SceneGeometry.pixelSize(rect, canvas)
        val entries = messages.map {
            OverlayEntry(
                name = it.authorName.ifBlank { "?" },
                nameColor = ChatColors.nameColor(it.authorColor, it.authorId),
                text = it.text,
            )
        }
        val textSize = painters.chatTextSize(minOf(canvas.width, canvas.height))
        painters.setChatTextSize(textSize)
        val spec = painters.chatSpec(w, h, textSize)
        val layout = ChatLayout.layout(entries, spec, painters.measurer)
        val bitmap = try {
            painters.chat(w, h, layout, entries, eff.chatOverlay.opacity, spec)
        } catch (e: OutOfMemoryError) {
            log.log("chat overlay OOM")
            null
        }
        _chat.value = bitmap?.let { OverlayFrame(it, ++chatVersion) }
    }

    // ---- alert ----

    private fun tickAlert() {
        val current = active ?: return
        val now = scheduler.nowMs()
        val frame = alerts.frameAt(now)
        if (frame == null) {
            if (_alert.value != null) _alert.value = null
            alertItem = null
            alertSteps = emptyList()
            alertShownStep = 0
        } else {
            if (frame.item !== alertItem) {
                alertItem = frame.item
                alertShownStep = 0
                alertSteps = try {
                    painters.alphaSteps(painters.alert(alertText(frame.item), current.canvas.width, current.canvas.height))
                } catch (e: OutOfMemoryError) {
                    log.log("alert OOM")
                    emptyList()
                }
            }
            val bitmap = alertSteps.getOrNull(frame.alphaStep - 1)
            if (bitmap != null && frame.alphaStep != alertShownStep) {
                alertShownStep = frame.alphaStep
                _alert.value = OverlayFrame(bitmap, ++alertVersion)
            }
        }
        val next = alerts.nextChangeAt(now)
        if (next == null) {
            alertJob = null
            return
        }
        alertJob = current.runScope.launch {
            delay((next - now).coerceAtLeast(0L))
            tickAlert()
        }
    }

    private fun clearAlerts() {
        alerts.clear()
        alertJob?.cancel()
        alertJob = null
        alertItem = null
        alertSteps = emptyList()
        alertShownStep = 0
        _alert.value = null
    }

    private fun alertText(event: ChatEvent): String {
        val res = context.resources
        val name = event.userName.ifBlank { res.getString(R.string.live_chat_anonymous) }
        return when (event) {
            is ChatEvent.Follow -> res.getString(R.string.live_chat_alert_follow, name)
            is ChatEvent.Subscribe -> when {
                event.gifted -> res.getString(R.string.live_chat_alert_gift, name)
                (event.months ?: 0) > 1 -> res.getQuantityString(R.plurals.live_chat_alert_resubscribe, event.months!!, name, event.months)
                else -> res.getString(R.string.live_chat_alert_subscribe, name)
            }
            is ChatEvent.Cheer -> if (event.unit == "bits") {
                res.getQuantityString(R.plurals.live_chat_alert_bits, event.amount, name, event.amount)
            } else {
                res.getString(R.string.live_chat_alert_tip, name, money(event.amount, event.unit))
            }
            is ChatEvent.Raid -> res.getQuantityString(R.plurals.live_chat_alert_raid, event.viewers, name, event.viewers)
        }
    }

    /** 幣別代碼（ISO 4217）照目前語系格式化，例如 `$5`、`¥500`；代碼不認得就「5 XXX」。 */
    private fun money(amount: Int, currencyCode: String): String {
        val locale = context.resources.configuration.locales.let { if (it.isEmpty) Locale.getDefault() else it[0] }
        return try {
            NumberFormat.getCurrencyInstance(locale).apply {
                currency = Currency.getInstance(currencyCode)
                maximumFractionDigits = 0
            }.format(amount)
        } catch (_: Exception) {
            "$amount $currencyCode".trim()
        }
    }

    // ---- 小工具 ----

    private suspend fun clientFor(platformId: String): LiveChatClient? =
        withContext(scheduler.dispatcher) { active?.slots?.values?.firstOrNull { it.platformId == platformId }?.client }

    private fun chatEnabled(): Boolean = try {
        remoteConfig.boolean(RemoteConfigKeys.LIVE_CHAT_ENABLED, RemoteConfigKeys.LIVE_CHAT_ENABLED_DEFAULT)
    } catch (_: Exception) {
        RemoteConfigKeys.LIVE_CHAT_ENABLED_DEFAULT
    }

    private companion object {
        const val CHAT_MIN_INTERVAL_MS = 250L
        const val MAX_OVERLAY_ENTRIES = 40
        const val VIEWERS_FIRST_DELAY_MS = 10_000L
        const val VIEWERS_INTERVAL_MS = 30_000L

        /** 手機與平台的時鐘可能差幾秒，開播前這麼久以內的訊息還是算新的。 */
        const val OLD_MESSAGE_SLACK_MS = 5_000L
    }
}
