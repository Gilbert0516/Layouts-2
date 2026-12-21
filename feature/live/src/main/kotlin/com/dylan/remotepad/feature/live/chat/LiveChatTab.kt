package com.dylan.remotepad.feature.live.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.live.chat.ChatConnectionState
import com.dylan.remotepad.core.live.chat.ChatMessage
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpDialogSurface
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.login.LoginPanel
import com.dylan.remotepad.feature.live.login.LoginUi
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle
import com.dylan.remotepad.feature.live.ui.LiveToggleRow
import com.dylan.remotepad.feature.live.ui.openWebPage

/**
 * 直播面板的「聊天」分頁（docs/28 §4.4、§5.4、§10）。
 *
 * - 第一次：使用條款卡＋「同意並開啟」，同意前聊天室不連線（總管自己守這條）。
 * - 直播中：各平台的連線狀態、訊息清單（自動捲到底；往上捲時停住並出現「跳到最新」）、發言框、朗讀開關。
 * - 點一則訊息：刪除、禁言 10 分鐘、封鎖、只在我這裡隱藏、檢舉（平台給不出網址就不顯示）。
 *
 * 高度由外層給：面板裡是剩下的整段（不包在外層的捲動裡），導播台是一段固定高度。
 * 外層高度太矮（橫放的手機）時，清單保底一個高度、整段自己捲，發言框不會被擠掉。
 */
@Composable
fun LiveChatTab(modifier: Modifier = Modifier) {
    val viewModel: LiveChatViewModel = hiltViewModel(key = CHAT_VM_KEY)
    val termsAccepted by viewModel.termsAccepted.collectAsStateWithLifecycle()
    val live by viewModel.live.collectAsStateWithLifecycle()
    val readAloud by viewModel.readAloud.collectAsStateWithLifecycle()
    val connections by viewModel.connections.collectAsStateWithLifecycle()
    val messages by viewModel.recent.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val login by viewModel.loginState.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val available = if (maxHeight == Dp.Infinity) FALLBACK_HEIGHT else maxHeight
        val listHeight = (available - RESERVED_HEIGHT).coerceAtLeast(MIN_LIST_HEIGHT)
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            when {
                !termsAccepted -> TermsCard(onAccept = viewModel::acceptTerms)
                !live -> EmptyState(
                    title = stringResource(R.string.live_chat_empty_title),
                    description = stringResource(R.string.live_chat_empty_body),
                )
                else -> {
                    ConnectionRows(
                        viewModel = viewModel,
                        connections = connections,
                        login = login,
                    )
                    MessageList(
                        messages = messages,
                        height = listHeight,
                        viewModel = viewModel,
                    )
                    notice?.let { n ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = when (n) {
                                    is ChatNotice.ActionFailed -> stringResource(R.string.live_chat_action_failed, viewModel.platformName(n.platformId))
                                    ChatNotice.SendFailed -> stringResource(R.string.live_chat_send_failed)
                                    ChatNotice.ReloginDone -> stringResource(R.string.live_chat_relogin_done)
                                },
                                style = RemotePadTheme.type.bodySmall.localized(),
                                color = if (n is ChatNotice.ReloginDone) RemotePadTheme.colors.textSecondary else RemotePadTheme.colors.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextActionButton(text = stringResource(R.string.live_action_close), onClick = viewModel::dismissNotice)
                        }
                    }
                    val canSend = connections.values.any { it == ChatConnectionState.CONNECTED }
                    ChatInput(enabled = canSend, sending = sending, onSend = viewModel::send)
                }
            }
            if (termsAccepted) {
                // 朗讀：只進主播耳機；沒戴耳機時外放的聲音會被麥克風收進直播，旁邊一定要講
                LiveToggleRow(
                    title = stringResource(R.string.live_chat_read_aloud),
                    subtitle = stringResource(R.string.live_chat_read_aloud_subtitle),
                    checked = readAloud,
                    onCheckedChange = viewModel::setReadAloud,
                )
            }
        }
    }
}

@Composable
private fun TermsCard(onAccept: () -> Unit) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.panel)
            .border(RemotePadTheme.shapes.hairline, colors.outline, RemotePadTheme.shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.live_chat_terms_title),
            style = RemotePadTheme.type.titleSmall.localized(),
            color = colors.text,
        )
        NoteBlock(stringResource(R.string.live_chat_terms_others))
        NoteBlock(stringResource(R.string.live_chat_terms_tools))
        NoteBlock(stringResource(R.string.live_chat_terms_storage))
        PrimaryButton(
            text = stringResource(R.string.live_chat_terms_accept),
            onClick = onAccept,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 各平台一列：名稱＋狀態標記；不支援、被登出時多一句話（狀態不只靠顏色）。 */
@Composable
private fun ConnectionRows(
    viewModel: LiveChatViewModel,
    connections: Map<String, ChatConnectionState>,
    login: LoginUi,
) {
    if (connections.isEmpty()) return
    connections.forEach { (platformId, state) ->
        val name = viewModel.platformName(platformId)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = name,
                style = RemotePadTheme.type.body.localized(),
                color = RemotePadTheme.colors.text,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = stringResource(state.textRes()),
                status = when (state) {
                    ChatConnectionState.CONNECTED -> RpStatus.READY
                    ChatConnectionState.UNAUTHORIZED -> RpStatus.FAILED
                    else -> RpStatus.IDLE
                },
            )
        }
        when (state) {
            ChatConnectionState.UNSUPPORTED -> LiveBodyText(stringResource(R.string.live_chat_unsupported))
            ChatConnectionState.UNAUTHORIZED -> {
                LiveBodyText(stringResource(R.string.live_chat_unauthorized, name), muted = false)
                if (viewModel.canSignIn(platformId)) {
                    val inProgress = viewModel.login.platformId == platformId && login !is LoginUi.Idle
                    if (inProgress) {
                        LoginPanel(
                            platformName = name,
                            login = login,
                            launches = viewModel.login.launches,
                            onSignIn = { viewModel.relogin(platformId) },
                            onReopen = viewModel::reopenLogin,
                            onCancel = viewModel::cancelLogin,
                        )
                    } else {
                        SecondaryButton(
                            text = stringResource(R.string.live_chat_relogin),
                            onClick = { viewModel.relogin(platformId) },
                        )
                    }
                }
            }
            else -> Unit
        }
    }
}

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    height: Dp,
    viewModel: LiveChatViewModel,
) {
    val colors = RemotePadTheme.colors
    val listState = rememberLazyListState()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    // 跟著最新的訊息走；使用者自己往上拖就停住，拖回底部（或按「跳到最新」）再接著走
    var follow by remember { mutableStateOf(true) }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            info.totalItemsCount == 0 || (last != null && last.index >= info.totalItemsCount - 1)
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { atBottom }.collect { bottom -> if (bottom) follow = true }
    }
    LaunchedEffect(dragged, atBottom) {
        if (dragged && !atBottom) follow = false
    }
    val lastId = messages.lastOrNull()?.id
    LaunchedEffect(lastId, follow) {
        if (follow && messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .background(colors.surface, RemotePadTheme.shapes.panel)
            .border(RemotePadTheme.shapes.hairline, colors.outline, RemotePadTheme.shapes.panel),
    ) {
        if (messages.isEmpty()) {
            LiveBodyText(
                stringResource(R.string.live_chat_waiting),
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(messages, key = { "${it.platformId}:${it.id}" }) { message ->
                MessageRow(message, onClick = { selectedId = message.id })
            }
        }
        if (!follow && messages.isNotEmpty()) {
            SecondaryButton(
                text = stringResource(R.string.live_chat_jump_latest),
                onClick = { follow = true },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            )
        }
    }

    messages.firstOrNull { it.id == selectedId }?.let { message ->
        MessageActions(message = message, viewModel = viewModel, onDismiss = { selectedId = null })
    }
}

@Composable
private fun MessageRow(message: ChatMessage, onClick: () -> Unit) {
    val colors = RemotePadTheme.colors
    val nameColor = message.authorColor?.let { Color(it or OPAQUE) } ?: colors.primaryBright
    val mod = stringResource(R.string.live_chat_badge_mod)
    val sub = stringResource(R.string.live_chat_badge_sub)
    val host = stringResource(R.string.live_chat_badge_host)
    val description = stringResource(R.string.live_chat_message_cd, message.authorName, message.text)
    val text = buildAnnotatedString {
        // 小標記用文字而不是圖示：版主、訂閱者在每個平台的圖示都不一樣，文字最不會誤會
        val badges = buildList {
            if (message.isBroadcaster) add(host)
            if (message.isModerator) add(mod)
            if (message.isSubscriber) add(sub)
        }
        badges.forEach { badge ->
            withStyle(SpanStyle(color = colors.textMuted, fontWeight = FontWeight.Bold)) { append(displayCase(badge)) }
            append(' ')
        }
        withStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.Bold)) { append(message.authorName) }
        append("  ")
        withStyle(SpanStyle(color = colors.text)) { append(message.text) }
    }
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        modifier = Modifier
            .fillMaxWidth()
            // 主播自己的訊息沒有管理動作可做
            .then(if (message.isBroadcaster) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .semantics { contentDescription = description }
            .padding(vertical = 4.dp),
    )
}

/**
 * 點一則訊息之後的動作（docs/28 §10：每則訊息可以檢舉與封鎖）。
 * 封鎖是永久的，多一道確認；其餘點了就做，結果失敗時分頁底下講一句。
 */
@Composable
private fun MessageActions(message: ChatMessage, viewModel: LiveChatViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var confirmBan by remember(message.id) { mutableStateOf(false) }
    val reportUrl = remember(message.id) { viewModel.reportUrl(message) }
    if (confirmBan) {
        RpDialog(
            title = stringResource(R.string.live_chat_ban_confirm_title, message.authorName),
            text = stringResource(R.string.live_chat_ban_confirm_body),
            confirmText = stringResource(R.string.live_chat_action_ban),
            onConfirm = {
                viewModel.ban(message)
                onDismiss()
            },
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.live_action_cancel),
            onDismiss = onDismiss,
        )
        return
    }
    Dialog(onDismissRequest = onDismiss) {
        RpDialogSurface {
            Text(
                text = stringResource(R.string.live_chat_actions_title, message.authorName),
                style = RemotePadTheme.type.titleSmall.localized(),
                color = RemotePadTheme.colors.text,
            )
            Text(
                text = message.text,
                style = RemotePadTheme.type.bodySmall.localized(),
                color = RemotePadTheme.colors.textSecondary,
                maxLines = 3,
            )
            LiveSectionTitle(viewModel.platformName(message.platformId))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingRow(title = stringResource(R.string.live_chat_action_delete), onClick = {
                    viewModel.delete(message)
                    onDismiss()
                })
                SettingRow(title = stringResource(R.string.live_chat_action_timeout), onClick = {
                    viewModel.timeout(message)
                    onDismiss()
                })
                SettingRow(title = stringResource(R.string.live_chat_action_ban), onClick = { confirmBan = true })
                SettingRow(
                    title = stringResource(R.string.live_chat_action_hide),
                    subtitle = stringResource(R.string.live_chat_action_hide_subtitle),
                    onClick = {
                        viewModel.hide(message)
                        onDismiss()
                    },
                )
                // 兩個平台都沒有「檢舉這一則」的公開網址，開的是對方的頁面，在那裡檢舉
                if (reportUrl != null) {
                    SettingRow(title = stringResource(R.string.live_chat_action_report), onClick = {
                        context.openWebPage(reportUrl)
                        onDismiss()
                    })
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextActionButton(text = stringResource(R.string.live_action_cancel), onClick = onDismiss)
            }
        }
    }
}

@Composable
private fun ChatInput(enabled: Boolean, sending: Boolean, onSend: (String, () -> Unit) -> Unit) {
    // 自己打的字可以留過轉螢幕；別人的聊天內容一律不進 saved state
    var text by rememberSaveable { mutableStateOf("") }
    val submit = {
        if (text.isNotBlank()) onSend(text) { text = "" }
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RpTextField(
            value = text,
            onValueChange = { text = it.take(MAX_MESSAGE_LENGTH) },
            label = stringResource(R.string.live_chat_input_label),
            placeholder = stringResource(R.string.live_chat_input_hint),
            enabled = enabled,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(
            text = stringResource(R.string.live_chat_send),
            onClick = submit,
            enabled = enabled && !sending && text.isNotBlank(),
        )
    }
}

private fun ChatConnectionState.textRes(): Int = when (this) {
    ChatConnectionState.DISCONNECTED -> R.string.live_chat_state_disconnected
    ChatConnectionState.CONNECTING -> R.string.live_chat_state_connecting
    ChatConnectionState.CONNECTED -> R.string.live_chat_state_connected
    ChatConnectionState.UNAUTHORIZED -> R.string.live_chat_state_unauthorized
    ChatConnectionState.UNSUPPORTED -> R.string.live_chat_state_unsupported
}

internal const val CHAT_VM_KEY = "live_chat"

/** 平台給的顏色有時不帶 alpha。 */
private const val OPAQUE = 0xFF000000.toInt()

/** Twitch 一則上限 500 字。 */
private const val MAX_MESSAGE_LENGTH = 500

/** 狀態列、發言框與間距大約佔的高度：剩下的給清單。 */
private val RESERVED_HEIGHT = 150.dp
private val MIN_LIST_HEIGHT = 160.dp
private val FALLBACK_HEIGHT = 420.dp
