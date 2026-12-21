package com.dylan.remotepad.feature.live.broadcast

import com.dylan.remotepad.core.live.platform.BroadcastCategory
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.feature.live.model.PlanRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 標題與分類欄位的畫面狀態。 */
data class BroadcastEditorUi(
    /** 計劃裡有一鍵目的地才顯示（模板平台改不了標題，docs/28 §5.4）。 */
    val visible: Boolean = false,
    val title: String = "",
    /** 正在向平台讀現在的標題。 */
    val loading: Boolean = false,
    /** 計劃裡有可以選分類的平台（Twitch）；YouTube 沒有分類，不顯示（docs/28 L6）。 */
    val showCategory: Boolean = false,
    val category: BroadcastCategory? = null,
    val query: String = "",
    val results: List<BroadcastCategory> = emptyList(),
    val searching: Boolean = false,
    /** 搜過了、一筆都沒有。 */
    val noResults: Boolean = false,
    /** 直播中按「更新」送出中。 */
    val sending: Boolean = false,
    /** 直播中上一次送出的結果；改了任何欄位就清掉。 */
    val sent: Boolean? = null,
    /** 有沒有改過（沒改就不送，免得每次開播都打一次平台 API）。 */
    val changed: Boolean = false,
    /** 分類換過（顯示「復原」）。 */
    val categoryChanged: Boolean = false,
)

/**
 * 標題與分類欄位的狀態（精靈第 3 步、首頁一鍵確認框、面板狀態分頁三處共用，各自掛在自己的 viewModelScope）。
 *
 * - [bind] 換一組目的地時從平台讀一次現在的標題預填；使用者已經開始打字就不蓋掉。
 * - 分類輸入防抖 400ms 才搜（docs/28 L6），新的字進來就取消上一次。
 * - 沒改過就不送。
 */
class BroadcastEditor(
    private val scope: CoroutineScope,
    private val sync: BroadcastSync,
) {
    private val _ui = MutableStateFlow(BroadcastEditorUi())
    val ui: StateFlow<BroadcastEditorUi> = _ui.asStateFlow()

    private var targets: List<LiveDestination> = emptyList()
    private var loadedTitle: String? = null
    private var loadedCategory: BroadcastCategory? = null
    private var titleEdited = false
    private var categoryEdited = false
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    /** 這一組目的地裡的一鍵目的地（同一個帳號只算一次）。 */
    val oneClickTargets: List<LiveDestination> get() = targets

    fun bind(destinations: List<LiveDestination>) {
        val oneClick = destinations.filter { it.accountId != null }.distinctBy { it.accountId }
        if (oneClick.map { it.id } == targets.map { it.id }) return
        targets = oneClick
        loadJob?.cancel()
        searchJob?.cancel()
        titleEdited = false
        categoryEdited = false
        loadedTitle = null
        loadedCategory = null
        _ui.value = BroadcastEditorUi(
            visible = oneClick.isNotEmpty(),
            showCategory = oneClick.any { PlanRules.supportsCategory(it.platformId) },
            loading = oneClick.isNotEmpty(),
        )
        if (oneClick.isEmpty()) return
        loadJob = scope.launch {
            // 標題以第一個一鍵目的地為準；分類只有 Twitch 有，從 Twitch 那一家讀
            val first = sync.info(oneClick.first())
            val categorySource = oneClick.firstOrNull { PlanRules.supportsCategory(it.platformId) }
            val categoryInfo = when {
                categorySource == null -> null
                categorySource.id == oneClick.first().id -> first
                else -> sync.info(categorySource)
            }
            loadedTitle = first?.title
            loadedCategory = categoryInfo?.category
            _ui.update { s ->
                s.copy(
                    loading = false,
                    title = if (titleEdited) s.title else first?.title.orEmpty(),
                    category = if (categoryEdited) s.category else categoryInfo?.category,
                )
            }
        }
    }

    fun onTitle(value: String) {
        titleEdited = true
        _ui.update { it.copy(title = value, sent = null).withChanged() }
    }

    fun onQuery(value: String) {
        _ui.update { it.copy(query = value, noResults = false) }
        searchJob?.cancel()
        val source = targets.firstOrNull { PlanRules.supportsCategory(it.platformId) } ?: return
        if (value.isBlank()) {
            _ui.update { it.copy(results = emptyList(), searching = false) }
            return
        }
        searchJob = scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _ui.update { it.copy(searching = true) }
            val found = sync.search(source, value.trim())
            _ui.update { it.copy(results = found.take(MAX_RESULTS), searching = false, noResults = found.isEmpty()) }
        }
    }

    fun pickCategory(category: BroadcastCategory) {
        searchJob?.cancel()
        categoryEdited = category.id != loadedCategory?.id
        _ui.update {
            it.copy(category = category, query = "", results = emptyList(), searching = false, noResults = false, sent = null)
                .withChanged()
        }
    }

    /** 放棄這次選的分類、回到平台上原本的（`updateBroadcast` 的 null 是「不動」，清不掉平台上的分類）。 */
    fun revertCategory() {
        categoryEdited = false
        _ui.update { it.copy(category = loadedCategory, sent = null).withChanged() }
    }

    /** 要送的標題：改過而且不是空的才送；沒改回 null（不動平台上的）。 */
    fun pendingTitle(): String? {
        val t = _ui.value.title.trim()
        return t.takeIf { titleEdited && it.isNotEmpty() && it != loadedTitle?.trim() }
    }

    fun pendingCategory(): BroadcastCategory? = _ui.value.category.takeIf { categoryEdited }

    val hasChanges: Boolean get() = pendingTitle() != null || pendingCategory() != null

    /** 送出（在 app 層級的 scope 裡跑，呼叫端可以不等）。沒改過回 null。 */
    fun push(): Deferred<Boolean>? {
        if (!hasChanges || targets.isEmpty()) return null
        return sync.push(targets, pendingTitle(), pendingCategory())
    }

    /** 直播中按「更新」：等結果，並把結果顯示在欄位下面。 */
    fun sendNow() {
        val deferred = push() ?: return
        _ui.update { it.copy(sending = true, sent = null) }
        scope.launch {
            val ok = runCatching { deferred.await() }.getOrDefault(false)
            if (ok) {
                pendingTitle()?.let { loadedTitle = it }
                pendingCategory()?.let { loadedCategory = it }
                titleEdited = false
                categoryEdited = false
            }
            // 結果就寫在欄位下面，不用再跳一次全域提示
            sync.clearFailure()
            _ui.update { it.copy(sending = false, sent = ok).withChanged() }
        }
    }

    private fun BroadcastEditorUi.withChanged(): BroadcastEditorUi =
        copy(changed = hasChangesFor(this), categoryChanged = categoryEdited)

    private fun hasChangesFor(state: BroadcastEditorUi): Boolean {
        val t = state.title.trim()
        val titleChanged = titleEdited && t.isNotEmpty() && t != loadedTitle?.trim()
        return titleChanged || categoryEdited
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 400L
        const val MAX_RESULTS = 6
    }
}
