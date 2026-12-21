package com.dylan.remotepad.feature.live.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.live.api.OutputStatus
import com.dylan.remotepad.core.live.platform.AdviceAction
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.ParsedStreamInput
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PublishErrorAdvice
import com.dylan.remotepad.core.live.platform.StreamInputParser
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.OutputFixRules
import com.dylan.remotepad.feature.live.setup.DestinationKeyDialog
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.displayName
import com.dylan.remotepad.feature.live.ui.stringByName
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 總結頁修目的地用（docs/33 §4.6）。總結卡片有兩個出現的地方（串流頁、全域），各自的 ViewModel 不一樣，所以獨立一個。 */
@HiltViewModel
class LiveEndedFixViewModel @Inject constructor(
    private val catalog: PlatformCatalog,
    private val destinationStore: DestinationStore,
    private val parser: StreamInputParser,
) : ViewModel() {

    val destinations: StateFlow<List<LiveDestination>> = destinationStore.destinations

    fun platform(id: String): PlatformEntry? = catalog.byId(id)

    fun parseInput(raw: String): ParsedStreamInput? = runCatching { parser.parse(raw) }.getOrNull()

    fun looksLikeInput(raw: String): Boolean = runCatching { parser.looksLikeStreamInput(raw) }.getOrDefault(false)

    /** @param url 改過才帶；[key] 為 null 表示不動存著的金鑰 */
    fun save(destinationId: String, url: String?, key: String?, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = try {
                val destination = destinationStore.find(destinationId)
                if (destination == null) {
                    false
                } else {
                    destinationStore.save(if (url != null) destination.copy(url = url) else destination, key)
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 存檔失敗：對話框說一句，金鑰不進 log
                false
            }
            onDone(ok)
        }
    }
}

/**
 * 結束當下還壞著的推流：哪個平台、為什麼、怎麼修（docs/33 §4.6）。
 *
 * 整場已經結束，沒有「這一路」可以重連（直播中的錯誤列才有 `retryOutput`）：這裡只把金鑰或位址改好存起來，
 * 下一場直接能用。所以動作只留「重新貼上金鑰」「修正伺服器位址」「看資格門檻」，不放「再試一次」與網路設定。
 */
@Composable
internal fun FailedOutputsBlock(outputs: List<OutputStatus>) {
    if (outputs.none { it.error != null }) return
    val viewModel: LiveEndedFixViewModel = hiltViewModel()
    val destinations by viewModel.destinations.collectAsStateWithLifecycle()
    outputs.forEach { output ->
        key(output.destinationId) {
            FailedOutput(viewModel, output, destinations.firstOrNull { it.id == output.destinationId })
        }
    }
}

@Composable
private fun FailedOutput(viewModel: LiveEndedFixViewModel, output: OutputStatus, destination: LiveDestination?) {
    val error = output.error ?: return
    val context = LocalContext.current
    val platform = viewModel.platform(output.platformId)
    val requirement = context.stringByName(platform?.requirementKey) ?: platform?.fallbackNote
    // 不進 rememberSaveable：存過的提示與展開狀態跟著這張卡，轉向重來一次無妨
    var fixAction by remember { mutableStateOf<AdviceAction?>(null) }
    var saved by remember { mutableStateOf(false) }
    var showRequirement by remember { mutableStateOf(false) }
    val actions = OutputFixRules.actions(
        error = error,
        platform = platform,
        oneClick = destination?.accountId != null,
        hasRequirementText = requirement != null,
    )
    // 目的地已經不在（被刪了）就沒有東西可以修
    val fix = actions.firstOrNull(OutputFixRules::opensFixDialog)?.takeIf { destination != null }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = destination?.label ?: platform?.displayName() ?: output.platformId,
            style = RemotePadTheme.type.label.localized(),
            color = RemotePadTheme.colors.textMuted,
        )
        // 錯誤說明先找平台代理放的字串（docs/28 §4.6），找不到用這裡的通用句
        LiveBodyText(
            context.stringByName(PublishErrorAdvice.messageKey(error)) ?: stringResource(error.fallbackRes()),
            muted = false,
        )
        if (saved) LiveBodyText(stringResource(R.string.live_dest_key_saved))
        if (fix != null) {
            SecondaryButton(text = actionLabel(fix), onClick = { fixAction = fix }, modifier = Modifier.fillMaxWidth())
        }
        if (AdviceAction.SEE_REQUIREMENTS in actions) {
            if (showRequirement && requirement != null) {
                NoteBlock(requirement)
            } else {
                TextActionButton(text = actionLabel(AdviceAction.SEE_REQUIREMENTS), onClick = { showRequirement = true })
            }
        }
    }

    val fixing = fixAction
    if (fixing != null && destination != null) {
        DestinationKeyDialog(
            destination = destination,
            platform = platform,
            editServer = fixing == AdviceAction.EDIT_SERVER,
            parse = viewModel::parseInput,
            looksLike = viewModel::looksLikeInput,
            onSave = { url, key, onDone ->
                viewModel.save(destination.id, url, key) { ok ->
                    onDone(ok)
                    if (ok) {
                        saved = true
                        fixAction = null
                    }
                }
            },
            onDismiss = { fixAction = null },
        )
    }
}
