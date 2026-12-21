package com.dylan.remotepad.feature.live.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.ParsedStreamInput
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.PasteRules
import com.dylan.remotepad.feature.live.model.StreamUrlRules
import com.dylan.remotepad.feature.live.model.UrlProblem
import com.dylan.remotepad.feature.live.ui.displayName
import kotlinx.coroutines.delay

/**
 * 換金鑰／改伺服器位址的小對話框（docs/33 §4.6）。直播中錯誤列的「重新貼上金鑰」「修正伺服器位址」、
 * 「直播目的地」頁的「換金鑰」共用一份。
 *
 * - [editServer] false（重貼金鑰）：只有金鑰欄、焦點在金鑰欄，金鑰必填；貼上或掃到的內容帶了別的伺服器位址時，
 *   伺服器欄自己冒出來（平台的位址不讓改時不會）。
 * - [editServer] true（改伺服器）：多一個伺服器欄、焦點在它；金鑰可以留空（沿用存著的）。
 *   平台的位址不讓改（`ingestEditable == false`）時不顯示伺服器欄，退回重貼金鑰。
 *
 * 金鑰只放一般 remember，不進 rememberSaveable（docs/28 §5.5）。
 *
 * @param parse 解析貼上與掃到的字串（`StreamInputParser.parse`）；解不出來回 null
 * @param looksLike 掃到的 QR 像不像位址或金鑰（`StreamInputParser.looksLikeStreamInput`）：掃碼比貼上嚴
 * @param onSave 存檔。[url] 只有改過才帶，[key] 留空時為 null（不動存著的）；存好或失敗時呼叫 `onDone`，
 *   成功時由呼叫端關掉對話框
 */
@Composable
internal fun DestinationKeyDialog(
    destination: LiveDestination,
    platform: PlatformEntry?,
    editServer: Boolean,
    parse: (String) -> ParsedStreamInput?,
    looksLike: (String) -> Boolean,
    onSave: (url: String?, key: String?, onDone: (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    val urlEditable = StreamUrlRules.urlEditable(platform)
    var url by remember { mutableStateOf(destination.url) }
    var key by remember { mutableStateOf("") }
    var serverShown by remember { mutableStateOf(editServer && urlEditable) }
    var keyInvalid by remember { mutableStateOf(false) }
    var urlProblem by remember { mutableStateOf<UrlProblem?>(null) }
    var pasteEmpty by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val platformName = platform?.displayName() ?: destination.label
    val focus = remember { FocusRequester() }

    /** 貼上、掃到、或在欄位裡長按貼上了整串：有位址就連位址一起換。 */
    fun applyInput(parsed: ParsedStreamInput?): Boolean {
        if (parsed == null || (parsed.url == null && parsed.streamKey == null)) return false
        val newUrl = parsed.url
        if (newUrl != null && urlEditable) {
            url = newUrl
            serverShown = true
            urlProblem = null
        }
        parsed.streamKey?.let {
            key = it
            keyInvalid = false
        }
        pasteEmpty = false
        saveFailed = false
        return true
    }

    RpDialog(
        title = stringResource(
            if (editServer && urlEditable) R.string.live_fix_dialog_title_server else R.string.live_dest_key_title,
            destination.label,
        ),
        text = stringResource(R.string.live_key_private),
        confirmText = stringResource(if (saving) R.string.live_fix_dialog_saving else R.string.live_action_save),
        onConfirm = confirm@{
            if (saving) return@confirm
            val trimmedKey = key.trim()
            val trimmedUrl = url.trim()
            // 有伺服器欄時金鑰可以留空（只改位址）；只有金鑰欄時一定要貼
            val keyProblem = if (trimmedKey.isEmpty()) !serverShown else !StreamUrlRules.keyOk(trimmedKey)
            val problem = if (serverShown) StreamUrlRules.check(trimmedUrl, platform?.tlsOnly == true) else null
            keyInvalid = keyProblem
            urlProblem = problem
            if (keyProblem || problem != null) return@confirm
            val urlChanged = serverShown && trimmedUrl != destination.url
            if (!urlChanged && trimmedKey.isEmpty()) {
                onDismiss()
                return@confirm
            }
            saving = true
            saveFailed = false
            onSave(trimmedUrl.takeIf { urlChanged }, trimmedKey.ifEmpty { null }) { ok ->
                saving = false
                if (!ok) saveFailed = true
            }
        },
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.live_action_cancel),
        content = {
            // 重貼金鑰時焦點在金鑰欄、改伺服器時在伺服器欄（FocusRequester 掛在欄位外框上，會交給裡面第一個可聚焦的輸入框）。
            // 放在對話框自己的組合裡、等視窗起來再要焦點；要不到就算了，使用者點一下欄位一樣能打
            LaunchedEffect(Unit) {
                delay(FOCUS_DELAY_MS)
                runCatching { focus.requestFocus() }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = DIALOG_BODY_MAX)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (serverShown) {
                    RpTextField(
                        value = url,
                        onValueChange = { value ->
                            val split = PasteRules.splitPasted(url, value, parse)
                            if (split != null) {
                                applyInput(split)
                            } else {
                                url = value
                                urlProblem = null
                                saveFailed = false
                            }
                        },
                        label = stringResource(R.string.live_key_url_label),
                        placeholder = stringResource(R.string.live_key_url_hint),
                        isError = urlProblem != null,
                        errorText = urlProblem?.let { urlProblemText(it, platformName) },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next,
                        ),
                        modifier = if (editServer) Modifier.focusRequester(focus) else Modifier,
                    )
                }
                StreamKeyInput(
                    value = key,
                    onValueChange = { value ->
                        val split = PasteRules.splitPasted(key, value, parse)
                        if (split != null && split.url != null && urlEditable) {
                            applyInput(split)
                        } else {
                            key = value
                            keyInvalid = false
                            pasteEmpty = false
                            saveFailed = false
                        }
                    },
                    onPaste = {
                        val raw = context.readClipboardText()
                        pasteEmpty = raw.isNullOrBlank() || !applyInput(parse(raw))
                    },
                    placeholder = stringResource(
                        if (serverShown) R.string.live_key_key_saved_hint else R.string.live_key_key_hint,
                    ),
                    isError = keyInvalid,
                    errorText = if (keyInvalid) stringResource(R.string.live_key_err_key) else null,
                    pasteEmpty = pasteEmpty,
                    onScanned = { raw -> looksLike(raw) && applyInput(parse(raw)) },
                    modifier = if (editServer && serverShown) Modifier else Modifier.focusRequester(focus),
                )
                if (saveFailed) {
                    Text(
                        text = stringResource(R.string.live_key_save_failed),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.error,
                    )
                }
            }
        },
    )
}

/** 對話框視窗起來到能要焦點之間的等待。 */
private const val FOCUS_DELAY_MS = 150L

/** 對話框內容的最高高度：再高就自己捲，存檔鍵永遠看得到（同首頁確認框）。 */
private val DIALOG_BODY_MAX = 380.dp
