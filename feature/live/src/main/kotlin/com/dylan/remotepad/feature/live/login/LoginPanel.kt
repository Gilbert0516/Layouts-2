package com.dylan.remotepad.feature.live.login

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.platform.LoginChallenge
import com.dylan.remotepad.core.live.platform.PlatformAccount
import com.dylan.remotepad.core.live.platform.auth.LoginChallengeIntents
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.ui.ExternalIcon
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

/**
 * 一鍵登入的那一塊（docs/28 §4.2 第 2 步、§6.2）：精靈第 2 步上半與聊天分頁的「重新登入」共用。
 *
 * 這個平台已經有登入的帳號時，最上面直接是「以 <頻道> 繼續」：重新加一次同一個平台的人一下就好。
 *
 * @param accounts 這個平台已登入的帳號
 * @param reloginNote 這個目的地的帳號被登出了，先說一句為什麼又要登入
 * @param onUseKey 「改用貼金鑰」；null 時不顯示（聊天分頁沒有金鑰這回事）
 */
@Composable
internal fun LoginPanel(
    platformName: String,
    login: LoginUi,
    launches: Flow<LoginChallenge>,
    onSignIn: () -> Unit,
    onReopen: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    accounts: List<PlatformAccount> = emptyList(),
    onContinueAs: (PlatformAccount) -> Unit = {},
    reloginNote: Boolean = false,
    onUseKey: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    LaunchedEffect(launches) {
        launches.collect { challenge -> context.openChallenge(challenge) }
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        when (login) {
            is LoginUi.Idle -> IdleBlock(
                platformName = platformName,
                problem = login.problem,
                accounts = accounts,
                reloginNote = reloginNote,
                onSignIn = onSignIn,
                onContinueAs = onContinueAs,
            )
            LoginUi.Starting -> Waiting(stringResource(R.string.live_login_starting, platformName))
            LoginUi.Finishing -> Waiting(stringResource(R.string.live_login_signing_in))
            is LoginUi.DeviceCode -> DeviceCodeBlock(
                platformName = platformName,
                state = login,
                onReopen = onReopen,
                onCancel = onCancel,
            )
            LoginUi.Browser -> {
                Waiting(stringResource(R.string.live_login_browser_waiting, platformName))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SecondaryButton(text = stringResource(R.string.live_login_browser_reopen), onClick = onSignIn)
                    TextActionButton(text = stringResource(R.string.live_action_cancel), onClick = onCancel)
                }
            }
            is LoginUi.NotEligible -> {
                Text(
                    text = stringResource(R.string.live_login_not_eligible_title),
                    style = RemotePadTheme.type.titleSmall.localized(),
                    color = RemotePadTheme.colors.text,
                )
                val res = NotEligibleText.res(login.detailKey)
                NoteBlock(
                    if (res != null) stringResource(res) else stringResource(R.string.live_login_not_eligible_generic, platformName),
                )
                SecondaryButton(
                    text = stringResource(R.string.live_login_try_again),
                    onClick = onSignIn,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (onUseKey != null && !login.isWaiting()) {
            TextActionButton(text = stringResource(R.string.live_login_use_key), onClick = onUseKey)
        }
    }
}

private fun LoginUi.isWaiting(): Boolean =
    this == LoginUi.Starting || this == LoginUi.Finishing || this == LoginUi.Browser || this is LoginUi.DeviceCode

@Composable
private fun IdleBlock(
    platformName: String,
    problem: LoginProblem?,
    accounts: List<PlatformAccount>,
    reloginNote: Boolean,
    onSignIn: () -> Unit,
    onContinueAs: (PlatformAccount) -> Unit,
) {
    if (reloginNote) NoteBlock(stringResource(R.string.live_login_relogin_note, platformName))
    LiveBodyText(stringResource(R.string.live_login_body), muted = false)
    if (accounts.isNotEmpty()) {
        accounts.forEachIndexed { index, account ->
            val text = stringResource(R.string.live_login_continue_as, account.displayName)
            if (index == 0) {
                PrimaryButton(text = text, onClick = { onContinueAs(account) }, modifier = Modifier.fillMaxWidth())
            } else {
                SecondaryButton(text = text, onClick = { onContinueAs(account) }, modifier = Modifier.fillMaxWidth())
            }
        }
        SecondaryButton(
            text = stringResource(R.string.live_login_other_account),
            onClick = onSignIn,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        PrimaryButton(
            text = stringResource(R.string.live_login_with, platformName),
            onClick = onSignIn,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    problem?.let { p ->
        Text(
            text = stringResource(
                when (p) {
                    LoginProblem.CANCELLED -> R.string.live_login_cancelled
                    LoginProblem.FAILED -> R.string.live_login_failed
                    LoginProblem.UNAVAILABLE -> R.string.live_login_unavailable
                },
            ),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = RemotePadTheme.colors.error,
        )
    }
}

@Composable
private fun DeviceCodeBlock(
    platformName: String,
    state: LoginUi.DeviceCode,
    onReopen: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    val challenge = state.challenge
    var copied by remember(challenge.userCode) { mutableStateOf(false) }
    val left = rememberCountdownMs(state.expiresAtElapsedMs)
    Text(
        text = stringResource(R.string.live_login_code_title, platformName),
        style = RemotePadTheme.type.titleSmall.localized(),
        color = colors.text,
    )
    LiveBodyText(
        stringResource(R.string.live_login_code_body, platformName, challenge.verificationUri.displayUrl()),
        muted = false,
    )
    // 碼要大、要能一眼對照瀏覽器那頁：用數字字級，字距照字型本身
    val codeCd = stringResource(R.string.live_login_code_cd, challenge.userCode.toCharArray().joinToString(" "))
    Text(
        text = challenge.userCode,
        style = RemotePadTheme.type.number,
        color = colors.primaryBright,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.panel)
            .padding(vertical = 14.dp)
            .semantics { contentDescription = codeCd },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        SecondaryButton(
            text = stringResource(if (copied) R.string.live_login_code_copied else R.string.live_login_copy_code),
            onClick = {
                context.copyText(challenge.userCode)
                copied = true
            },
            modifier = Modifier.weight(1f),
        )
        SecondaryButton(
            text = stringResource(R.string.live_login_open_page, platformName),
            onClick = onReopen,
            leading = { ExternalIcon(color = colors.textSecondary) },
            modifier = Modifier.weight(1f),
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        LiveBodyText(
            stringResource(R.string.live_login_expires, LiveFormat.duration(left)),
            modifier = Modifier.weight(1f),
        )
        TextActionButton(text = stringResource(R.string.live_action_cancel), onClick = onCancel)
    }
}

@Composable
private fun Waiting(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(color = RemotePadTheme.colors.primary, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text = text, style = RemotePadTheme.type.body.localized(), color = RemotePadTheme.colors.text)
    }
}

/** 剩餘毫秒，每秒更新；到 0 停住（過期由連接器回 Cancelled，這裡不自己判）。 */
@Composable
private fun rememberCountdownMs(deadlineElapsedMs: Long): Long {
    var now by remember(deadlineElapsedMs) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val deadline by rememberUpdatedState(deadlineElapsedMs)
    LaunchedEffect(deadlineElapsedMs) {
        while (now < deadline) {
            delay(1000L)
            now = SystemClock.elapsedRealtime()
        }
    }
    return (deadlineElapsedMs - now).coerceAtLeast(0L)
}

/** 顯示用：拿掉 scheme，`https://www.twitch.tv/activate` → `twitch.tv/activate`。 */
private fun String.displayUrl(): String =
    substringAfter("://").removePrefix("www.").trimEnd('/')

/**
 * 開登入要開的東西。一律經 [LoginChallengeIntents.intentFor]：YouTube 的 Browser 挑戰其實是本 app 的回跳網址，
 * 要做成指名 Activity 的顯式 Intent，當一般網頁開會被瀏覽器接走。
 */
internal fun Context.openChallenge(challenge: LoginChallenge) {
    val intent = LoginChallengeIntents.intentFor(this, challenge) ?: return
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}

private fun Context.copyText(text: String) {
    val manager = getSystemService(ClipboardManager::class.java) ?: return
    runCatching { manager.setPrimaryClip(ClipData.newPlainText("code", text)) }
}
