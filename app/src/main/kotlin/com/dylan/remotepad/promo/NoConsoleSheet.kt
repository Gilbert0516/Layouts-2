package com.dylan.remotepad.promo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.RpDialogSurface
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 首頁空狀態「我沒有主機」的底部面板（27 B1）：講清楚 Relaypad 要有 PS5 或 PS4，
 * 再放同開發者的 Gamepad Pro／JoyLink 卡片（與問卷同一套，PromoCards.kt）。
 *
 * 疊在首頁上而不是開新頁：使用者只是想確認「沒主機還能做什麼」，關掉就回到原地。
 * 面板浮在底部、四周留白，外觀沿用對話框容器（[RpDialogSurface]）：
 * - 邊襯區：整個面板區避讓 safeDrawing（狀態列、手勢列、挖孔、橫屏左右兩側），遮罩本身鋪滿全螢幕；
 * - 平板與橫屏：寬度上限與首頁內容相同、置中；內容超過可用高度就在面板裡捲動。
 *
 * 曝光與點擊的上報由呼叫方處理（HomeViewModel），這裡只畫與轉發。點遮罩、返回鍵、「關閉」都是關掉。
 *
 * @param targets 要放的卡片；呼叫方已濾掉裝過的與不可用的，空清單時入口按鈕本來就不畫。
 */
@Composable
fun NoConsoleSheet(
    visible: Boolean,
    targets: List<CrossPromo.Target>,
    onOpenTarget: (CrossPromo.Target) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val millis = RemotePadTheme.motion.screenMillis
    BackHandler(enabled = visible, onBack = onDismiss)

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(millis)),
            exit = fadeOut(tween(millis)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.immersiveBackground.copy(alpha = SCRIM_ALPHA))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = RemotePadDimens.pageHorizontal, vertical = RemotePadDimens.sectionGap),
            contentAlignment = Alignment.BottomCenter,
        ) {
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(tween(millis)) { it / 2 } + fadeIn(tween(millis)),
                exit = slideOutVertically(tween(millis)) { it / 2 } + fadeOut(tween(millis)),
            ) {
                RpDialogSurface(
                    modifier = Modifier
                        .widthIn(max = SHEET_MAX_WIDTH)
                        // 面板上沒點到按鈕的地方要吃掉點擊，否則會穿到下面的遮罩把面板關掉
                        .pointerInput(Unit) { detectTapGestures { } },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.promo_no_console_title),
                                style = RemotePadTheme.type.titleSmall.localized(),
                                color = colors.text,
                                modifier = Modifier.weight(1f),
                            )
                            TextActionButton(
                                text = stringResource(com.dylan.remotepad.core.ui.R.string.rp_close),
                                onClick = onDismiss,
                            )
                        }
                        Text(
                            text = stringResource(R.string.promo_no_console_body),
                            style = RemotePadTheme.type.body.localized(),
                            color = colors.textSecondary,
                        )
                        targets.forEach { target ->
                            PromoTargetCard(
                                target = target,
                                title = stringResource(target.nameRes),
                                // 呼叫方只給沒裝的；可用與否也已濾過
                                installed = false,
                                available = true,
                                onOpen = onOpenTarget,
                            )
                        }
                        Text(
                            text = stringResource(R.string.promo_from_developer),
                            style = RemotePadTheme.type.bodySmall.localized(),
                            color = colors.textMuted,
                        )
                    }
                }
            }
        }
    }
}

/** 與首頁內容區同寬：橫屏與平板上不拉成一條。 */
private val SHEET_MAX_WIDTH = 560.dp

/** 遮罩濃度：看得出底下還是首頁，但不搶面板的視線。 */
private const val SCRIM_ALPHA = 0.6f
