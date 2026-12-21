package com.dylan.remotepad.feature.hosts.wizard.steps

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.hosts.R
import com.dylan.remotepad.feature.hosts.common.BodyText
import com.dylan.remotepad.feature.hosts.common.ErrorText
import com.dylan.remotepad.feature.hosts.common.HintText
import com.dylan.remotepad.feature.hosts.common.MonoBlock
import com.dylan.remotepad.feature.hosts.common.PairCodeField
import com.dylan.remotepad.feature.hosts.wizard.PairingUiState
import com.dylan.remotepad.feature.hosts.wizard.WizardFlowState
import java.util.Locale

/**
 * PIN 配對表單（01 §4.1）：畫面上先給主機端的設定路徑與一張「碼會出現在哪裡」的示意圖，
 * PIN 輸入格附主機端的 300 秒倒數，逾時只能回主機重新取碼。
 *
 * 16 §5.4 之後它不再是獨立的一步，而是註冊步（[RegisterStep]）的兩種型態之一：
 * 使用者在方式選擇上點了「配對碼」、或這台主機只能用配對碼時才落到這裡。
 *
 * 示意圖是實機回饋 二-6 的直接對應：純文字路徑講不清楚「等一下要抄哪一串數字」。
 */
@Composable
fun PairStep(
    flow: WizardFlowState,
    pairing: PairingUiState,
    onPinChange: (String) -> Unit,
    onConsolePinChange: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 是否由這個 Composable 自己提供垂直捲動。
     *
     * 單獨當一步時要（TV 與舊流程）；被 [RegisterStep] 內嵌時**不要**——外層已經在捲動，
     * 再套一層 `verticalScroll` 會讓內層拿到無限高度，Compose 直接拋
     * `Vertically scrollable component was measured with an infinity maximum height`（實機崩潰）。
     */
    scrollable: Boolean = true,
) {
    Column(
        modifier = if (scrollable) {
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        } else {
            modifier.fillMaxWidth()
        },
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        BodyText(text = stringResource(R.string.hosts_wizard_pair_intro))
        MonoBlock(
            text = stringResource(
                if (flow.isGen4) {
                    R.string.hosts_wizard_pair_path_gen4
                } else {
                    R.string.hosts_wizard_pair_path_gen5
                },
            ),
        )
        PairCodeDiagram()
        HintText(text = stringResource(R.string.hosts_wizard_pair_hint))
        HintText(text = stringResource(R.string.hosts_wizard_remote_play_hint))

        // 8 位數字要照著主機畫面抄：大字等寬 4+4，再給一顆貼上鍵（實機回饋 二-9）
        PairCodeField(
            value = flow.pin,
            onValueChange = onPinChange,
            label = stringResource(R.string.hosts_wizard_pair_code_label),
            placeholder = stringResource(R.string.hosts_wizard_pair_code_hint),
            enabled = !pairing.running,
        )
        RpTextField(
            value = flow.consolePin,
            onValueChange = onConsolePinChange,
            label = stringResource(R.string.hosts_wizard_pair_console_pin_label),
            placeholder = stringResource(R.string.hosts_wizard_pair_console_pin_hint),
            enabled = !pairing.running,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            visualTransformation = PasswordVisualTransformation(),
        )
        HintText(text = stringResource(R.string.hosts_wizard_pair_console_pin_desc))

        if (flow.countdownStarted) {
            SectionLabel(text = stringResource(R.string.hosts_wizard_pair_countdown_label))
            Text(
                text = formatCountdown(flow.secondsLeft),
                style = RemotePadTheme.type.number,
                color = if (flow.countdownExpired) {
                    RemotePadTheme.colors.error
                } else {
                    RemotePadTheme.colors.primaryBright
                },
            )
        }

        if (flow.countdownExpired) {
            ErrorText(text = stringResource(R.string.hosts_wizard_pair_expired))
            SecondaryButton(
                text = stringResource(R.string.hosts_wizard_pair_retry),
                onClick = onRetry,
            )
        }

        if (pairing.errorRes != null) {
            ErrorText(text = stringResource(pairing.errorRes))
            SecondaryButton(
                text = stringResource(R.string.hosts_wizard_pair_retry),
                onClick = onRetry,
            )
        }
    }
}

/**
 * 「碼會出現在哪裡、要填到哪裡」的示意圖（實機回饋 二-6）。
 *
 * 左邊是主機畫面（路徑 +8 位數碼的長相），右邊是這支手機要填的欄位。純文字路徑講不清楚
 * 「等一下要抄哪一串」，這一格是整段流程最容易卡住的地方。數字用固定樣本，不翻譯。
 */
@Composable
private fun PairCodeDiagram() {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DiagramPanel(
            title = stringResource(R.string.hosts_wizard_pair_diagram_console),
            value = PAIR_CODE_SAMPLE,
            highlight = true,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "→",
            style = RemotePadTheme.type.label.localized(),
            color = colors.primaryBright,
        )
        DiagramPanel(
            title = stringResource(R.string.hosts_wizard_pair_code_label),
            value = PAIR_CODE_SAMPLE,
            highlight = false,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 示意圖的單一格：標題 + 一行等寬數字；[highlight] 代表「主機上真正顯示的那個」。 */
@Composable
private fun DiagramPanel(
    title: String,
    value: String,
    highlight: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = modifier
            .background(colors.surfaceElevated, shapes.panel)
            .border(shapes.padStrokeWidth, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        Text(
            text = title,
            style = RemotePadTheme.type.label.localized(),
            color = colors.textMuted,
        )
        Text(
            text = value,
            style = RemotePadTheme.type.number.localized(),
            color = if (highlight) colors.primaryBright else colors.textSecondary,
        )
    }
}

/** mm:ss；秒數是計時值，固定用 [Locale.US] 排版（05 §4.3 number 樣式）。 */
private fun formatCountdown(secondsLeft: Int): String {
    val safe = secondsLeft.coerceAtLeast(0)
    return String.format(Locale.US, "%02d:%02d", safe / SECONDS_PER_MINUTE, safe % SECONDS_PER_MINUTE)
}

private const val SECONDS_PER_MINUTE = 60

/** 示意圖的樣本碼，不翻譯（只是讓人認得「8 位數字長什麼樣」）。 */
private const val PAIR_CODE_SAMPLE = "1234 5678"
