package com.dylan.remotepad.feature.live.destinations

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.core.live.platform.ParsedStreamInput
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.StreamInputParser
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.SetupEntry
import com.dylan.remotepad.feature.live.model.StreamUrlRules
import com.dylan.remotepad.feature.live.setup.CONTENT_MAX_WIDTH
import com.dylan.remotepad.feature.live.setup.DestinationKeyDialog
import com.dylan.remotepad.feature.live.setup.LiveSetupFlow
import com.dylan.remotepad.feature.live.ui.displayName
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.draw.clip
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 目的地管理頁的一列。 */
data class DestinationRow(
    val destination: LiveDestination,
    val platformName: String,
    val hasKey: Boolean,
    /** 目錄裡的平台；遠端目錄拿掉了為 null。畫面用它挑顯示名（custom 那格要翻譯）。 */
    val platform: PlatformEntry? = null,
    /** 一鍵目的地（綁帳號、每次開播向平台要金鑰）：沒有「換金鑰」，狀態看帳號在不在。 */
    val oneClick: Boolean = false,
    /** 一鍵目的地的帳號還在。 */
    val signedIn: Boolean = false,
)

/** 已登入的一個平台帳號（docs/28 §6.2）。 */
data class AccountRow(val account: PlatformAccount, val platformName: String)

/**
 * 設定 → 直播 → 目的地（docs/28 §4.3）：已登入的帳號（可登出）、改名、換金鑰、刪除，以及「新增目的地」
 * （docs/33 §4.7：走選平台、貼金鑰兩步，存好就回來，不用真的開播）。
 *
 * 登出時把那個帳號的目的地一起刪掉（二選一裡選「刪」而不是「標成要重新登入」）：一鍵目的地本身沒有金鑰，
 * 帳號不在了它就只剩一個名字，留著只會在精靈第 1 步多一張點了還要登入的卡。要再用就在精靈裡登入，
 * 一下就建回來。
 */
@HiltViewModel
class LiveDestinationsViewModel @Inject constructor(
    private val store: DestinationStore,
    private val catalog: PlatformCatalog,
    private val parser: StreamInputParser,
    private val connectors: PlatformConnectors,
    private val controller: LiveController,
) : ViewModel() {

    private val keyFlags = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    private val accounts: Flow<List<PlatformAccount>> = run {
        val flows = runCatching { connectors.all.map { it.accounts } }.getOrDefault(emptyList())
        if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { lists -> lists.toList().flatten() }
    }

    val accountRows: StateFlow<List<AccountRow>> = accounts.map { list ->
        list.map { a -> AccountRow(a, catalog.byId(a.platformId)?.name ?: a.platformId) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val rows: StateFlow<List<DestinationRow>> = combine(store.destinations, keyFlags, accounts) { list, keys, accountList ->
        val ids = accountList.map { it.id }.toSet()
        list.map { d ->
            val platform = catalog.byId(d.platformId)
            DestinationRow(
                destination = d,
                platformName = platform?.name ?: d.platformId,
                hasKey = keys[d.id] ?: true,
                platform = platform,
                oneClick = d.accountId != null,
                signedIn = d.accountId != null && d.accountId in ids,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _signingOut = MutableStateFlow<Set<String>>(emptySet())
    val signingOut: StateFlow<Set<String>> = _signingOut

    /** 登出並刪掉它的目的地。連接器那邊會撤銷授權（YouTube 同一個 Google 帳號還有別的頻道時只在本機登出）。 */
    fun signOut(account: PlatformAccount) {
        if (account.id in _signingOut.value) return
        _signingOut.value = _signingOut.value + account.id
        viewModelScope.launch {
            safely {
                val connector = connectors.forAccount(account.id) ?: connectors.forPlatform(account.platformId)
                connector?.logout(account.id)
            }
            store.destinations.value.filter { it.accountId == account.id }.forEach { d -> removeDestination(d) }
            _signingOut.value = _signingOut.value - account.id
        }
    }

    init {
        viewModelScope.launch {
            store.destinations.collect { list ->
                keyFlags.value = list.associate { d -> d.id to runCatching { store.hasKey(d.id) }.getOrDefault(false) }
            }
        }
    }

    fun rename(destination: LiveDestination, label: String) {
        val trimmed = label.trim()
        if (trimmed.isEmpty() || trimmed == destination.label) return
        viewModelScope.launch { safely { store.save(destination.copy(label = trimmed), streamKey = null) } }
    }

    fun platform(id: String): PlatformEntry? = catalog.byId(id)

    fun parse(raw: String): ParsedStreamInput? = runCatching { parser.parse(raw) }.getOrNull()

    fun looksLike(raw: String): Boolean = runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)

    /**
     * 換金鑰（[DestinationKeyDialog]）。貼進來的整串帶了別的伺服器位址時連位址一起換（docs/33 §4.6）。
     * @param url 改過才帶；[key] 為 null 表示不動存著的金鑰
     */
    fun saveKey(destination: LiveDestination, url: String?, key: String?, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                store.save(if (url != null) destination.copy(url = url) else destination, streamKey = key)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 存檔失敗時對話框說一句，不帶任何內容進 log
                false
            }
            if (ok && key != null) keyFlags.value = keyFlags.value + (destination.id to true)
            onDone(ok)
        }
    }

    fun delete(destination: LiveDestination) {
        viewModelScope.launch { removeDestination(destination) }
    }

    /**
     * 刪目的地，順手清掉設定裡指到它的地方：直式那一路（`dualDestinationId` 存在設定裡、每次開播都會帶上）
     * 與上次的目的地（首頁一鍵開播用）。不清的話下一次開播會推向一個不存在的目的地。
     */
    private suspend fun removeDestination(destination: LiveDestination) {
        safely { store.delete(destination.id) }
        controller.updateSettings { s ->
            s.copy(
                dualDestinationId = s.dualDestinationId?.takeIf { it != destination.id },
                lastDestinationIds = s.lastDestinationIds.filterNot { it == destination.id },
            )
        }
    }

    private suspend fun safely(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 存檔失敗時清單維持原樣，使用者看得出來沒改成；不帶任何內容進 log
        }
    }
}

@Composable
internal fun LiveDestinationsScreen(
    onBack: () -> Unit,
    viewModel: LiveDestinationsViewModel = hiltViewModel(),
) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val accounts by viewModel.accountRows.collectAsStateWithLifecycle()
    val signingOut by viewModel.signingOut.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    var signOutId by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var rekeying by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }

    // 新增目的地（docs/33 §4.7）：整頁換成開播精靈的前兩步，存好或返回就回到這一頁
    if (adding) {
        AddDestinationPage(onClose = { adding = false })
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture(),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .standardPageInsetsWithIme()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            TopBar(
                title = stringResource(R.string.live_dest_title),
                actions = { TextActionButton(text = stringResource(R.string.live_action_back), onClick = onBack) },
            )
            if (accounts.isNotEmpty()) {
                SectionLabel(text = stringResource(R.string.live_dest_accounts_section))
                accounts.forEach { row ->
                    SettingRow(
                        title = row.account.displayName,
                        subtitle = stringResource(R.string.live_dest_account_subtitle, row.platformName),
                        trailing = {
                            TextActionButton(
                                text = stringResource(R.string.live_dest_sign_out),
                                onClick = { signOutId = row.account.id },
                                enabled = row.account.id !in signingOut,
                            )
                        },
                    )
                }
                SectionLabel(text = stringResource(R.string.live_dest_section))
            }
            if (rows.isEmpty()) {
                EmptyState(
                    title = stringResource(R.string.live_dest_empty_title),
                    description = stringResource(R.string.live_dest_empty_body),
                )
            }
            rows.forEach { row ->
                DestinationCard(
                    row = row,
                    onRename = { renaming = row.destination.id },
                    onChangeKey = { rekeying = row.destination.id },
                    onDelete = { deleting = row.destination.id },
                )
            }
            SecondaryButton(
                text = stringResource(R.string.live_dest_add),
                onClick = { adding = true },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
            )
        }
    }

    accounts.firstOrNull { it.account.id == signOutId }?.let { row ->
        RpDialog(
            title = stringResource(R.string.live_dest_sign_out_title, row.account.displayName),
            text = stringResource(R.string.live_dest_sign_out_body),
            confirmText = stringResource(R.string.live_dest_sign_out),
            onConfirm = {
                viewModel.signOut(row.account)
                signOutId = null
            },
            onDismissRequest = { signOutId = null },
            dismissText = stringResource(R.string.live_action_cancel),
        )
    }
    rows.firstOrNull { it.destination.id == renaming }?.let { row ->
        RenameDialog(
            current = row.destination.label,
            onSave = { label ->
                viewModel.rename(row.destination, label)
                renaming = null
            },
            onDismiss = { renaming = null },
        )
    }
    rows.firstOrNull { it.destination.id == rekeying }?.let { row ->
        DestinationKeyDialog(
            destination = row.destination,
            platform = row.platform,
            editServer = false,
            parse = viewModel::parse,
            looksLike = viewModel::looksLike,
            onSave = { url, key, onDone ->
                viewModel.saveKey(row.destination, url, key) { ok ->
                    onDone(ok)
                    if (ok) rekeying = null
                }
            },
            onDismiss = { rekeying = null },
        )
    }
    rows.firstOrNull { it.destination.id == deleting }?.let { row ->
        RpDialog(
            title = stringResource(R.string.live_dest_delete_title, row.destination.label),
            text = stringResource(R.string.live_dest_delete_body),
            confirmText = stringResource(R.string.live_action_delete),
            onConfirm = {
                viewModel.delete(row.destination)
                deleting = null
            },
            onDismissRequest = { deleting = null },
            dismissText = stringResource(R.string.live_action_cancel),
        )
    }
}

@Composable
private fun DestinationCard(
    row: DestinationRow,
    onRename: () -> Unit,
    onChangeKey: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(shapes.hairline, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = row.destination.label,
            style = RemotePadTheme.type.titleSmall.localized(),
            color = colors.text,
        )
        // 位址只露主機名稱；金鑰從來不顯示，只說有沒有存。一鍵目的地的位址是平台給的，不用看
        val host = StreamUrlRules.displayHost(row.destination.url)
        Text(
            text = if (row.oneClick || host.isBlank()) {
                row.platform?.displayName() ?: row.platformName
            } else {
                stringResource(R.string.live_dest_subtitle, row.platform?.displayName() ?: row.platformName, host)
            },
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textMuted,
        )
        // 一鍵目的地沒有金鑰可講：講的是帳號還在不在（不在就是開播時要重新登入）
        val ok = if (row.oneClick) row.signedIn else row.hasKey
        Text(
            text = stringResource(
                when {
                    row.oneClick && row.signedIn -> R.string.live_dest_signed_in
                    row.oneClick -> R.string.live_dest_signed_out
                    row.hasKey -> R.string.live_dest_key_saved
                    else -> R.string.live_dest_key_missing
                },
            ),
            style = RemotePadTheme.type.label.localized(),
            color = if (ok) colors.ready else colors.error,
        )
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        ) {
            TextActionButton(text = stringResource(R.string.live_dest_rename), onClick = onRename)
            if (!row.oneClick) {
                TextActionButton(text = stringResource(R.string.live_dest_change_key), onClick = onChangeKey)
            }
            TextActionButton(text = stringResource(R.string.live_action_delete), onClick = onDelete)
        }
    }
}

@Composable
private fun RenameDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(current) }
    RpDialog(
        title = stringResource(R.string.live_dest_rename_title),
        text = "",
        confirmText = stringResource(R.string.live_action_save),
        onConfirm = { onSave(text) },
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.live_action_cancel),
        content = {
            RpTextField(value = text, onValueChange = { text = it }, label = stringResource(R.string.live_dest_name_label))
        },
    )
}

/**
 * 「新增目的地」整頁（docs/33 §4.7）：開播精靈的 [SetupEntry.MANAGE] 入口，只有選平台、貼金鑰兩步。
 * 版面照開播精靈全頁（LiveSetupScreen）：背景鋪滿、內容限寬置中，safeDrawing 與鍵盤一起避讓。
 */
@Composable
private fun AddDestinationPage(onClose: () -> Unit) {
    val colors = RemotePadTheme.colors
    // 在第一步按返回就回目的地頁；第二步的返回由設定流程自己的 BackHandler 接（後註冊的優先）
    BackHandler(onBack = onClose)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture(),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .standardPageInsetsWithIme()
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            TopBar(
                title = stringResource(R.string.live_dest_add_title),
                actions = { TextActionButton(text = stringResource(R.string.live_action_back), onClick = onClose) },
            )
            LiveSetupFlow(
                entry = SetupEntry.MANAGE,
                // 這個入口不開播、不進第 3 步，用不到開播與付費牆
                onReady = {},
                onOpenPaywall = {},
                onExit = onClose,
                onFinished = onClose,
                modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 8.dp),
            )
        }
    }
}
