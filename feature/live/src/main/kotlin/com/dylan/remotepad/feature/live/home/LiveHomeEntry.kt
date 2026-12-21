package com.dylan.remotepad.feature.live.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.ParsedStreamInput
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.StreamInputParser
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.broadcast.BroadcastEditor
import com.dylan.remotepad.feature.live.broadcast.BroadcastFields
import com.dylan.remotepad.feature.live.broadcast.BroadcastSync
import com.dylan.remotepad.feature.live.model.PasteRules
import com.dylan.remotepad.feature.live.model.PlanRules
import com.dylan.remotepad.feature.live.model.StreamUrlRules
import com.dylan.remotepad.feature.live.setup.ExtraOutputsSection
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.setup.StreamKeyInput
import com.dylan.remotepad.feature.live.setup.readClipboardText
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.displayName
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 首頁「開播」的交接點（docs/28 §4.1、§4.3）。
 *
 * 為什麼不在精靈最後一步就 arm 並直接進串流頁：首頁的主按鈕會先探索、待機就先喚醒，
 * 串流頁本身（手機版）不會喚醒主機。所以精靈只把「要播什麼」交到這裡、回到首頁，
 * 由首頁走跟「串流」同一條探索與喚醒的路；真的要進串流頁的那一刻才 arm。
 * 探索沒找到、改走遠端或被取消時就丟掉這筆，不會留一個 Armed 讓下一次普通串流莫名開播。
 */
@Singleton
class LiveLaunchRequests @Inject constructor() {

    data class Request(val hostId: String, val plan: LivePlan)

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    fun request(hostId: String, plan: LivePlan) {
        _pending.value = Request(hostId, plan)
    }

    /** 取走這台主機的那一筆；不是這台或沒有時回 null。 */
    fun take(hostId: String): LivePlan? {
        val current = _pending.value ?: return null
        if (current.hostId != hostId) return null
        _pending.value = null
        return current.plan
    }

    fun clear() {
        _pending.value = null
    }
}

/** 首頁一鍵開播的確認框要顯示的東西。 */
data class LiveQuickStart(
    /** 上次的目的地（還存在的那些），第一筆是主平台。 */
    val destinations: List<LiveDestination>,
    /** 上次同時推的直式那一路（`LiveSettings.dualDestinationId`，不在主畫布裡才算）。 */
    val dualId: String? = null,
    /** 可以拿來當第二個平台或直式那一路的其他目的地（已設定好的，或每場換金鑰的平台）。 */
    val candidates: List<LiveDestination> = emptyList(),
    /** 目的地 id → 目錄裡的平台（顯示名、每場換金鑰判斷）。 */
    val platforms: Map<String, PlatformEntry> = emptyMap(),
) {
    val primary: LiveDestination get() = destinations.first()
    val second: LiveDestination? get() = destinations.getOrNull(1)

    /** 這個目的地是每場換金鑰的平台（TikTok、Instagram、B站、斗鱼）：確認框裡要先貼這一場的。 */
    fun needsFreshKey(destination: LiveDestination): Boolean = PlanRules.needsFreshKey(destination, platforms[destination.id])

    fun byId(id: String): LiveDestination? = (destinations + candidates).firstOrNull { it.id == id }
}

/**
 * 首頁的直播入口狀態（feature-live 提供，app 的首頁用 `hiltViewModel()` 取）。
 * 首頁本身的 ViewModel 不認識直播，入口的判斷都收在這裡。
 */
@HiltViewModel
class LiveHomeViewModel @Inject constructor(
    private val controller: LiveController,
    private val destinationStore: DestinationStore,
    private val requests: LiveLaunchRequests,
    catalog: PlatformCatalog,
    private val parser: StreamInputParser,
    connectors: PlatformConnectors,
    sync: BroadcastSync,
    private val analytics: AppAnalytics,
) : ViewModel() {

    private val keyFlags = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    private val accountIds = run {
        val flows = runCatching { connectors.all.map { it.accounts } }.getOrDefault(emptyList())
        if (flows.isEmpty()) flowOf(emptySet()) else combine(flows) { lists -> lists.flatMap { l -> l.map { it.id } }.toSet() }
    }

    /** 確認框裡的標題與分類（只對一鍵目的地）。 */
    val broadcast = BroadcastEditor(viewModelScope, sync)

    /**
     * 上次的目的地都還能直接開播就給確認框；沒有上次、或其中有一鍵目的地被登出了，就是 null，
     * 首頁直接進設定流程（那裡會請使用者重新登入）。
     */
    val quickStart: StateFlow<LiveQuickStart?> = combine(
        controller.settings,
        destinationStore.destinations,
        catalog.entries,
        keyFlags,
        accountIds,
    ) { settings, destinations, entries, keys, accounts ->
        val last = settings.lastDestinationIds.mapNotNull { id -> destinations.firstOrNull { it.id == id } }
        if (last.isEmpty()) return@combine null
        val platformOf = { d: LiveDestination -> entries.firstOrNull { it.id == d.platformId } }
        val ready = { d: LiveDestination -> PlanRules.isReady(d, keys[d.id] ?: true, accounts) }
        // 跟面板、導播台的落點同一套（PlanRules.resumeStep，docs/33 §4.1）
        val usable = { d: LiveDestination -> PlanRules.usableAgain(d, ready(d), platformOf(d)) }
        if (!last.all(usable)) return@combine null
        val candidates = PlanRules.extraCandidates(destinations, setOf(last.first().id), ready) { id -> entries.firstOrNull { it.id == id } }
        val platforms = (last + candidates).mapNotNull { d -> platformOf(d)?.let { d.id to it } }.toMap()
        LiveQuickStart(
            destinations = last,
            dualId = PlanRules.effectiveDual(settings.dualDestinationId, last.map { it.id })
                ?.takeIf { id -> destinations.any { it.id == id && usable(it) } },
            candidates = candidates,
            platforms = platforms,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    init {
        viewModelScope.launch {
            destinationStore.destinations.collect { list ->
                keyFlags.value = list.associate { d -> d.id to runCatching { destinationStore.hasKey(d.id) }.getOrDefault(false) }
            }
        }
    }

    val orientation: StateFlow<LiveOrientation> = controller.settings
        .map { it.orientation }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), controller.settings.value.orientation)

    fun unlocked(feature: ProFeature): Boolean = controller.unlocked(feature)

    fun paywall(feature: ProFeature, open: (String) -> Unit) {
        analytics.log(AnalyticsEvents.LIVE_PAYWALL, feature.source)
        open(feature.source)
    }

    /** 確認框裡選的目的地一變，標題欄就綁到其中的一鍵目的地。 */
    fun bindBroadcast(destinations: List<LiveDestination>) = broadcast.bind(destinations)

    /**
     * 「貼上」與掃 QR 的內容：拆成位址與金鑰（docs/33 §4.1：整條位址也收，平台這次換了伺服器就連位址一起換）。
     * 兩個都拆不出來回 null。
     */
    fun parseInput(raw: String?): ParsedStreamInput? {
        if (raw.isNullOrBlank()) return null
        val parsed = runCatching { parser.parse(raw) }.getOrNull() ?: return null
        val key = parsed.streamKey?.trim()?.takeIf { it.isNotEmpty() }
        if (parsed.url == null && key == null) return null
        return ParsedStreamInput(url = parsed.url, streamKey = key)
    }

    /** 掃到的 QR 像不像位址或金鑰：QR 裡可能是任何東西，比貼上嚴。 */
    fun looksLikeInput(raw: String): Boolean = runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)

    /**
     * 「開播」：先把這一場的新金鑰存進保管庫，記下這次的選擇（主平台、第二個平台、直式那一路），
     * 送出改過的標題（不等，後面還有探索與喚醒），最後交回 [LivePlan]；金鑰存失敗時交回 null。
     * 引擎開播時照樣從保管庫取金鑰，所以不必把金鑰帶進 [LivePlan]（計劃裡不放秘密）。
     *
     * @param freshUrls 貼上的整串帶了新的伺服器位址的那幾個（docs/33 §4.1），連位址一起更新
     */
    fun prepare(
        mainIds: List<String>,
        dualId: String?,
        freshKeys: Map<String, String>,
        freshUrls: Map<String, String> = emptyMap(),
        onDone: (LivePlan?) -> Unit,
    ) {
        viewModelScope.launch {
            val ok = try {
                for ((id, key) in freshKeys) {
                    val destination = destinationStore.destinations.value.firstOrNull { it.id == id } ?: continue
                    val url = freshUrls[id]?.takeIf { it.isNotBlank() }
                    destinationStore.save(if (url != null) destination.copy(url = url) else destination, key.trim())
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!ok) {
                onDone(null)
                return@launch
            }
            val ids = mainIds.distinct()
            val dual = PlanRules.effectiveDual(dualId, ids)
            controller.updateSettings { it.copy(lastDestinationIds = ids, dualDestinationId = dual) }
            broadcast.push()
            val editor = broadcast.ui.value
            onDone(
                LivePlan(
                    destinationIds = ids,
                    record = controller.settings.value.recordWhileLive,
                    title = editor.title.trim().takeIf { it.isNotEmpty() && editor.visible },
                    category = editor.category?.id,
                ),
            )
        }
    }

    val pending: StateFlow<LiveLaunchRequests.Request?> = requests.pending

    /** 直播正在進行（例如離開串流頁後還在推「馬上回來」）：首頁直播卡的開播鍵要停用，免得同時開兩場。 */
    val busy: StateFlow<Boolean> = controller.state.map { state ->
        state is LiveState.Active || state == LiveState.Preparing || state == LiveState.Ending
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** 真的在播（不含準備與收尾那一兩秒）：首頁的直播卡掛「直播中」。 */
    val onAir: StateFlow<Boolean> = controller.state.map { it is LiveState.Active }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), controller.state.value is LiveState.Active)

    /**
     * 上一場還在收尾（錄影寫檔可能要一兩秒）：引擎這段時間會忽略新的開播，確認框的開播鍵要停住，
     * 不然按了會導去串流頁卻什麼都沒開。
     */
    val ending: StateFlow<Boolean> = controller.state.map { it == LiveState.Ending }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), controller.state.value == LiveState.Ending)

    fun request(hostId: String, plan: LivePlan) = requests.request(hostId, plan)

    /**
     * 首頁的探索有了結果、馬上要進串流頁（或遠端連線頁）：這時才 arm（docs/28 §4.1）。
     * @return 有沒有 arm 到
     */
    fun armFor(hostId: String): Boolean {
        val plan = requests.take(hostId) ?: return false
        armedAwaitingLeave = true
        homeLeftSinceArm = false
        controller.arm(plan)
        return true
    }

    fun clearPending() = requests.clear()

    // ---- 首頁回到前景時清掉沒用到的 Armed（docs/28 R3 第 8 點） ----

    /** 這一輪 arm 是首頁按出來的，而且還沒離開首頁（arm 之後馬上導頁，中間首頁可能剛好收到 ON_RESUME）。 */
    private var armedAwaitingLeave = false
    private var homeLeftSinceArm = false

    /** 首頁被蓋住（ON_STOP）：導去串流頁或遠端連線頁了。 */
    fun onHomeHidden() {
        if (armedAwaitingLeave) homeLeftSinceArm = true
    }

    /**
     * 首頁重新可見（ON_RESUME）。還停在 Armed 表示使用者在遠端連線頁按了返回、沒進到串流頁：
     * 不清的話下一次普通串流一接上畫面就自動開播。
     *
     * 「正要導去串流頁」那一刻不清：arm 之後首頁還沒被蓋住過（[onHomeHidden] 沒來）就收到的 ON_RESUME
     * 是轉場收尾，不是使用者回來了。
     */
    fun onHomeVisible() {
        if (controller.state.value !is LiveState.Armed) {
            armedAwaitingLeave = false
            return
        }
        if (armedAwaitingLeave && !homeLeftSinceArm) return
        armedAwaitingLeave = false
        homeLeftSinceArm = false
        controller.disarm()
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/**
 * 首頁按「開播」而且有上次的目的地時的確認框（docs/28 §4.3：「直接顯示上次的平台與標題，一顆開播」）。
 *
 * 用 core-ui 的 RpDialog：確認鍵是「開播」，另一顆是「更改」（進設定流程）。點框外是取消。
 * 框裡依序：每場換金鑰的平台要貼的這一場金鑰、標題與分類（一鍵目的地）、再加一個平台與直式那一路（Pro）。
 * 內容可能比螢幕高（橫放的手機），整段自己捲。
 *
 * @param onGoLive 金鑰存好、選擇記下之後交回計劃；首頁接著走探索與喚醒
 * @param onOpenPaywall 點了沒解鎖的同播或直式
 * @param viewModel 跟首頁同一個（同一個 NavBackStackEntry）
 */
@Composable
fun LiveQuickStartDialog(
    quick: LiveQuickStart,
    onGoLive: (LivePlan) -> Unit,
    onChange: () -> Unit,
    onDismiss: () -> Unit,
    onOpenPaywall: (source: String) -> Unit = {},
    viewModel: LiveHomeViewModel = hiltViewModel(),
) {
    var secondId by rememberSaveable { mutableStateOf(quick.second?.id) }
    var dualId by rememberSaveable { mutableStateOf(quick.dualId) }
    // 金鑰不進 rememberSaveable：存進 Bundle 等於寫進系統的 saved state（docs/28 §5.5）
    val keys = remember { mutableStateMapOf<String, String>() }
    // 貼上的整串帶了新的伺服器位址（docs/33 §4.1）：開播時連位址一起更新那筆目的地
    val urls = remember { mutableStateMapOf<String, String>() }
    val urlInvalid = remember { mutableStateMapOf<String, Boolean>() }
    val invalid = remember { mutableStateMapOf<String, Boolean>() }
    val pasteEmpty = remember { mutableStateMapOf<String, Boolean>() }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val separator = stringResource(R.string.live_list_separator)
    val orientation by viewModel.orientation.collectAsStateWithLifecycle()
    val broadcast by viewModel.broadcast.ui.collectAsStateWithLifecycle()
    val ending by viewModel.ending.collectAsStateWithLifecycle()

    val mainIds = listOfNotNull(quick.primary.id, secondId).distinct()
    val dual = PlanRules.effectiveDual(dualId, mainIds)
    val selected = (mainIds + listOfNotNull(dual)).mapNotNull { quick.byId(it) }
    val fresh = selected.filter { quick.needsFreshKey(it) }
    LaunchedEffect(selected.map { it.id }) { viewModel.bindBroadcast(selected) }

    val simulcastUnlocked = viewModel.unlocked(ProFeature.LIVE_SIMULCAST)
    val dualUnlocked = simulcastUnlocked && viewModel.unlocked(ProFeature.LIVE_VERTICAL)
    val lockedSimulcast = { viewModel.paywall(ProFeature.LIVE_SIMULCAST, onOpenPaywall) }
    val lockedDual = {
        viewModel.paywall(if (simulcastUnlocked) ProFeature.LIVE_VERTICAL else ProFeature.LIVE_SIMULCAST, onOpenPaywall)
    }
    // 顯示名先算好：custom 那格的名稱要翻譯（displayName 是 composable，不能在一般的 lambda 裡叫）
    val names = (quick.destinations + quick.candidates).associate { d -> d.id to (quick.platforms[d.id]?.displayName() ?: d.platformId) }

    RpDialog(
        title = stringResource(R.string.live_home_confirm_title),
        text = stringResource(R.string.live_home_confirm_body, mainIds.mapNotNull { quick.byId(it)?.label }.joinToString(separator)),
        // RpDialog 的確認鍵沒有停用狀態：收尾期間換成「正在結束直播」的字並且按了不做事
        confirmText = stringResource(
            when {
                ending -> R.string.live_panel_ending
                saving -> R.string.live_check_going_live
                else -> R.string.live_action_go_live
            },
        ),
        onConfirm = confirm@{
            if (saving || ending) return@confirm
            var allOk = true
            fresh.forEach { d ->
                val ok = StreamUrlRules.keyOk(keys[d.id].orEmpty().trim())
                invalid[d.id] = !ok
                if (!ok) allOk = false
                val url = urls[d.id]
                val urlOk = url == null || StreamUrlRules.check(url, quick.platforms[d.id]?.tlsOnly == true) == null
                urlInvalid[d.id] = !urlOk
                if (!urlOk) allOk = false
            }
            if (!allOk) return@confirm
            saving = true
            saveFailed = false
            viewModel.prepare(
                mainIds = mainIds,
                dualId = dual,
                freshKeys = fresh.associate { it.id to keys[it.id].orEmpty() },
                freshUrls = fresh.mapNotNull { d -> urls[d.id]?.let { d.id to it } }.toMap(),
            ) { plan ->
                saving = false
                if (plan != null) {
                    keys.clear()
                    urls.clear()
                    onGoLive(plan)
                } else {
                    saveFailed = true
                }
            }
        },
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.live_action_change),
        onDismiss = onChange,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = DIALOG_BODY_MAX)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (fresh.isNotEmpty()) {
                    NoteBlock(stringResource(R.string.live_home_fresh_key_note))
                    fresh.forEach { d ->
                        val id = d.id
                        val platform = quick.platforms[id]
                        // 貼上、掃到、或在欄位裡長按貼上了整串：有位址就連位址一起換（平台位址不讓改時只取金鑰）
                        val applyParsed: (ParsedStreamInput) -> Unit = { parsed ->
                            parsed.streamKey?.let {
                                keys[id] = it
                                invalid[id] = false
                            }
                            val url = parsed.url
                            if (url != null && StreamUrlRules.urlEditable(platform)) {
                                if (url == d.url) {
                                    urls.remove(id)
                                } else {
                                    urls[id] = url
                                }
                                urlInvalid[id] = false
                            }
                            pasteEmpty[id] = false
                        }
                        StreamKeyInput(
                            value = keys[id].orEmpty(),
                            onValueChange = { value ->
                                val split = PasteRules.splitPasted(keys[id].orEmpty(), value) { raw -> viewModel.parseInput(raw) }
                                if (split != null) {
                                    applyParsed(split)
                                } else {
                                    keys[id] = value
                                    invalid[id] = false
                                    pasteEmpty[id] = false
                                }
                            },
                            onPaste = {
                                val parsed = viewModel.parseInput(context.readClipboardText())
                                if (parsed != null) applyParsed(parsed)
                                pasteEmpty[id] = parsed == null
                            },
                            label = stringResource(R.string.live_home_fresh_key_label, names[id].orEmpty()),
                            isError = invalid[id] == true,
                            errorText = if (invalid[id] == true) stringResource(R.string.live_key_err_key) else null,
                            pasteEmpty = pasteEmpty[id] == true,
                            onScanned = { raw ->
                                val parsed = if (viewModel.looksLikeInput(raw)) viewModel.parseInput(raw) else null
                                if (parsed != null) applyParsed(parsed)
                                parsed != null
                            },
                        )
                        // 現在要推去哪台伺服器：貼了整串換掉位址時看得出來換了（只露主機名稱，路徑可能藏著帳號代號）
                        val newUrl = urls[id]
                        val host = StreamUrlRules.displayHost(newUrl ?: d.url)
                        if (host.isNotBlank()) {
                            LiveBodyText(
                                stringResource(
                                    if (newUrl != null) R.string.live_home_server_changed else R.string.live_home_server_current,
                                    host,
                                ),
                                muted = newUrl == null,
                            )
                        }
                        if (urlInvalid[id] == true) {
                            Text(
                                text = stringResource(R.string.live_home_server_invalid),
                                style = RemotePadTheme.type.bodySmall.localized(),
                                color = RemotePadTheme.colors.error,
                            )
                        }
                    }
                }
                if (saveFailed) {
                    Text(
                        text = stringResource(R.string.live_key_save_failed),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = RemotePadTheme.colors.error,
                    )
                }
                BroadcastFields(
                    ui = broadcast,
                    onTitle = viewModel.broadcast::onTitle,
                    onQuery = viewModel.broadcast::onQuery,
                    onPick = viewModel.broadcast::pickCategory,
                    onRevertCategory = viewModel.broadcast::revertCategory,
                    showSectionTitle = false,
                )
                ExtraOutputsSection(
                    orientation = orientation,
                    secondId = secondId,
                    dualId = dual,
                    secondCandidates = quick.candidates,
                    dualCandidates = quick.candidates.filter { it.id !in mainIds },
                    simulcastUnlocked = simulcastUnlocked,
                    dualUnlocked = dualUnlocked,
                    platformName = { d -> names[d.id] ?: d.platformId },
                    onSecond = { id, on ->
                        secondId = PlanRules.toggleSecond(quick.primary.id, secondId, id, on)
                        if (secondId != null && dualId == secondId) dualId = null
                    },
                    onDual = { id, on -> dualId = if (on) id else dualId?.takeIf { it != id } },
                    onLockedSecond = lockedSimulcast,
                    onLockedDual = lockedDual,
                )
                val outputs = PlanRules.outputCount(mainIds, dual)
                if (PlanRules.kickSimulcastWarning(selected.map { it.platformId }, outputs)) {
                    NoteBlock(stringResource(R.string.live_kick_simulcast_note))
                }
            }
        },
    )
}

/** 確認框內容的最高高度：再高就自己捲，「開播」鍵永遠看得到。 */
private val DIALOG_BODY_MAX = 380.dp
