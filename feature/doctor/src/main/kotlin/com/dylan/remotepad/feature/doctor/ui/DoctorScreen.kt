package com.dylan.remotepad.feature.doctor.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.ui.components.DoctorRow
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpCheckState
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.doctor.DoctorChecks
import com.dylan.remotepad.feature.doctor.DoctorUiState
import com.dylan.remotepad.feature.doctor.DoctorViewModel
import com.dylan.remotepad.feature.doctor.R
import com.dylan.remotepad.feature.doctor.model.CheckAction
import com.dylan.remotepad.feature.doctor.model.CheckItem
import com.dylan.remotepad.feature.doctor.model.CheckStatus
import com.dylan.remotepad.feature.doctor.model.ReportLabels
import java.text.DateFormat
import java.util.Date

/**
 * 連線醫生頁（01 §4.5、05 §9 連線醫生列）。標準頁邊襯區（04 §5.2）。
 *
 * @param onBack 返回上一頁。
 * @param onSendReport 把報告純文字寄給支援信箱（01 §4.9）；feature 不依賴 app，
 * 實際的寄信動作由 app 的 NavHost 接線。支援信箱未定案時為 null，按鈕整顆不顯示。
 * @param onOpenPortForward 進埠轉發頁，參數是這一輪檢查的主機 id（可能為 null）。
 * @param onOpenSettings 進設定頁（PSN 連線代理在那裡）；null 時修法底下不出現「開啟設定」。
 */
@Composable
fun DoctorScreen(
    onBack: () -> Unit,
    onSendReport: ((reportText: String) -> Unit)? = null,
    onOpenPortForward: ((hostId: String?) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    viewModel: DoctorViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var shareFailed by remember { mutableStateOf(false) }

    val labels = reportLabels(state)
    val resolver: (Int) -> String = { res -> context.getString(res) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.doctor_title),
            actions = {
                TextActionButton(text = stringResource(R.string.doctor_back), onClick = onBack)
            },
        )

        StatusChip(text = summaryText(state), status = summaryStatus(state))

        if (state.noConsole && !state.running) {
            HintText(text = stringResource(R.string.doctor_hint_no_console))
        }

        if (copied) {
            RpSnackbar(
                text = stringResource(R.string.doctor_copied),
                actionText = stringResource(R.string.doctor_dismiss),
                onAction = { copied = false },
            )
        }
        if (shareFailed) {
            RpSnackbar(
                text = stringResource(R.string.doctor_share_unavailable),
                actionText = stringResource(R.string.doctor_dismiss),
                onAction = { shareFailed = false },
            )
        }

        // 主機網路三項排在最後；在第一項前面插分區標題，編號照舊接續（報告與畫面同一套編號）
        val hostSectionStart = state.items.indexOfFirst { it.id in DoctorChecks.HostNetwork }
        state.items.forEachIndexed { position, item ->
            if (position == hostSectionStart) {
                HostSectionHeader()
            }
            val index = position + 1
            val fixable = item.fixRes != null
            val runAction: (() -> Unit)? = when (item.action) {
                CheckAction.OPEN_SETTINGS -> onOpenSettings
                // 帶著這一輪檢查的主機過去（10 §2 P1-4），與頁底那顆同一個理由
                CheckAction.OPEN_PORT_FORWARD -> onOpenPortForward?.let { open -> { open(state.hostId) } }
                null -> null
            }
            DoctorRow(
                index = index,
                title = stringResource(item.titleRes),
                description = detailText(item),
                state = item.status.toRowState(),
                expanded = state.expandedIndex == index,
                onExpandedChange = if (fixable) {
                    { viewModel.toggleRow(index) }
                } else {
                    null
                },
                footer = if (item.value != null || fixable) {
                    { RowFooter(item, fixable) { viewModel.toggleRow(index) } }
                } else {
                    null
                },
                expandedContent = if (fixable) {
                    {
                        FixContent(
                            fix = stringResource(item.fixRes!!),
                            action = item.action,
                            onAction = runAction,
                        )
                    }
                } else {
                    null
                },
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.base * 2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SecondaryButton(
                text = stringResource(R.string.doctor_copy_report),
                onClick = {
                    copyReport(context, state.report().toPlainText(resolver, labels))
                    shareFailed = false
                    copied = true
                },
                enabled = !state.running,
            )
            TextActionButton(
                text = stringResource(R.string.doctor_share),
                onClick = {
                    copied = false
                    shareFailed = !shareReport(
                        context = context,
                        subject = labels.title,
                        body = state.report().toPlainText(resolver, labels),
                    )
                },
                enabled = !state.running,
            )
            // 寄信給我們：信的內文是完整診斷塊，這份報告只當寄不出去時的剪貼簿退路
            onSendReport?.let { send ->
                SecondaryButton(
                    text = stringResource(R.string.doctor_send_report),
                    onClick = {
                        copied = false
                        shareFailed = false
                        send(state.report().toPlainText(resolver, labels))
                    },
                    enabled = !state.running,
                )
            }
        }

        // 遠端連線的現場記錄：這個行程沒跑過遠端連線就沒有東西可分享，整顆不顯示
        if (state.hasRemoteDiagnostics) {
            val subject = stringResource(R.string.doctor_share_diagnostics_subject)
            SecondaryButton(
                text = stringResource(R.string.doctor_share_diagnostics),
                onClick = {
                    copied = false
                    shareFailed = !shareReport(
                        context = context,
                        subject = subject,
                        body = viewModel.diagnosticsShareText(),
                    )
                },
                enabled = !state.running,
            )
        }

        // 報告是「診斷」，這一頁是「修」：UPnP 那一列常出現紅燈，使用者正好在這裡會想動手
        onOpenPortForward?.let { open ->
            SecondaryButton(
                text = stringResource(R.string.doctor_port_open),
                // 帶著這一輪檢查的主機過去（10 §2 P1-4）：診斷講的是哪一台，映射就做到哪一台
                onClick = { open(state.hostId) },
                enabled = !state.running,
            )
        }

        PrimaryButton(
            text = stringResource(R.string.doctor_run_again),
            onClick = {
                copied = false
                shareFailed = false
                viewModel.runAgain()
            },
            enabled = !state.running,
        )

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }
}

/**
 * 說明下方的插槽：有數值就顯示數值，需要修法再往下接一顆「How to fix」。
 * 以前放右側一橫排，標題和說明被擠成一欄一兩個字，所以改成上下疊。
 */
@Composable
private fun RowFooter(item: CheckItem, fixable: Boolean, onFix: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base * 2)) {
        item.value?.let { value ->
            Text(
                text = value,
                style = RemotePadTheme.type.number.localized(),
                color = RemotePadTheme.colors.text,
            )
        }
        if (fixable) {
            SecondaryButton(text = stringResource(R.string.doctor_how_to_fix), onClick = onFix)
        }
    }
}

/**
 * 展開後的修法：說明文字，需要的話底下接一顆直接過去的按鈕。
 * app 沒接對應的導航回呼時（[onAction] 為 null）只留文字，修法裡本來就寫了設定路徑。
 */
@Composable
private fun FixContent(fix: String, action: CheckAction?, onAction: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base * 2)) {
        BodyText(text = fix)
        if (action != null && onAction != null) {
            SecondaryButton(
                text = stringResource(
                    when (action) {
                        CheckAction.OPEN_SETTINGS -> R.string.doctor_action_open_settings
                        CheckAction.OPEN_PORT_FORWARD -> R.string.doctor_port_open
                    },
                ),
                onClick = onAction,
            )
        }
    }
}

/**
 * 「主機網路」分區標題與一句說明。
 *
 * 前面的 UPnP、NAT、公網 IPv4 量的是手機當下的網路，這一區講的是主機家裡那一側；
 * 不分開標示的話，人在外面看到兩組長得很像的結果會不知道該信哪一組。
 */
@Composable
private fun HostSectionHeader() {
    Column(modifier = Modifier.padding(top = RemotePadDimens.base * 2)) {
        SectionLabel(text = stringResource(R.string.doctor_section_host_network))
        HintText(text = stringResource(R.string.doctor_section_host_network_hint))
    }
}

// internal 而非 private：埠轉發頁在同一個模組裡，兩頁的文字層級要一致
@Composable
internal fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.body.localized(),
        color = RemotePadTheme.colors.textSecondary,
        modifier = modifier,
    )
}

// internal 而非 private：埠轉發頁在同一個模組裡，兩頁的文字層級要一致
@Composable
internal fun HintText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = modifier,
    )
}

/**
 * 說明文字。
 *
 * 參數型別跟模板對不上時（例如 `%d` 收到字串）`String.format` 會當場丟例外，整個頁面跟著掛掉。
 * 這一格寧可顯示沒代入參數的模板，也不要把連線醫生炸掉——複製報告那條路（[CheckItem.detailText]）
 * 早就是這樣兜的，畫面這條之前漏了。
 */
@Composable
private fun detailText(item: CheckItem): String {
    val template = stringResource(item.detailRes)
    if (item.detailArgs.isEmpty()) return template
    return runCatching { String.format(template, *item.detailArgs.toTypedArray()) }.getOrDefault(template)
}

@Composable
private fun summaryText(state: DoctorUiState): String = when {
    state.running -> stringResource(R.string.doctor_status_checking)
    state.issueCount == 0 -> stringResource(R.string.doctor_status_all_good)
    state.issueCount == 1 -> stringResource(R.string.doctor_status_issue_one)
    else -> stringResource(R.string.doctor_status_issues, state.issueCount)
}

private fun summaryStatus(state: DoctorUiState): RpStatus = when {
    state.running -> RpStatus.IDLE
    state.issueCount == 0 -> RpStatus.READY
    else -> RpStatus.FAILED
}

@Composable
private fun reportLabels(state: DoctorUiState): ReportLabels = ReportLabels(
    title = stringResource(R.string.doctor_title),
    consoleLabel = stringResource(R.string.doctor_report_console),
    generatedLabel = stringResource(R.string.doctor_report_generated),
    generatedValue = remember(state.generatedAt) {
        if (state.generatedAt <= 0L) {
            ""
        } else {
            DateFormat.getDateTimeInstance().format(Date(state.generatedAt))
        }
    },
    summary = summaryText(state),
    fixLabel = stringResource(R.string.doctor_report_fix),
)

/** WARN 與 FAIL 在畫面上共用叉號，兩者的差別在文案與修法（05 §7 只有勾／叉／待跑三態）。 */
private fun CheckStatus.toRowState(): RpCheckState = when (this) {
    CheckStatus.PASS -> RpCheckState.PASS
    CheckStatus.WARN, CheckStatus.FAIL -> RpCheckState.FAIL
    CheckStatus.SKIPPED -> RpCheckState.PENDING
}

private fun copyReport(context: Context, text: String) {
    runCatching {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching
        manager.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
    }
}

/** @return 有沒有 app 接得住這個分享意圖。 */
private fun shareReport(context: Context, subject: String, body: String): Boolean {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(intent, subject))
        true
    }.getOrElse { error ->
        if (error is ActivityNotFoundException) false else throw error
    }
}

private const val CLIP_LABEL = "connection-doctor"
