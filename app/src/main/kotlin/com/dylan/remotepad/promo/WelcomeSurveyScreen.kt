package com.dylan.remotepad.promo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient

/**
 * 首次進入首頁的導流問卷（21 §2、05 §9）：全屏三選一，「你手邊有什麼？」
 *
 * - 有主機 → 留在本 app（主按鈕「繼續」）
 * - 只有手把 → Gamepad Pro（次級按鈕「取得／打開」）
 * - 都沒有 → JoyLink（同上）
 *
 * 整張卡不可點，只有按鈕響應：誤觸帶去商店在數據上是轉化、在體驗上是事故。卡片元件與首頁空狀態的
 * 「我沒有主機」面板共用（PromoCards.kt）。
 * 曝光在這裡計一次，旗標用 `rememberSaveable`：轉屏或行程被回收後重建不會再吃一次額度。
 * 返回鍵等同「先略過」。跳轉與作答的落盤由呼叫方（HomeViewModel）處理，這裡只畫與轉發。
 *
 * @param onShown 本次瀏覽第一次組合時呼叫一次；呼叫方去記曝光。
 * @param onContinue 選「有主機」。
 * @param onOpenTarget 選了某個導流目標；呼叫方負責跳轉與作答。
 * @param onSkip 略過或返回鍵。
 */
@Composable
fun WelcomeSurveyScreen(
    onShown: () -> Unit,
    onContinue: () -> Unit,
    onOpenTarget: (CrossPromo.Target) -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val context = LocalContext.current

    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!shown) {
            shown = true
            onShown()
        }
    }
    BackHandler(onBack = onSkip)

    val gamepadInstalled = remember(context) { CrossPromo.isInstalled(context, CrossPromo.Target.GAMEPAD_PRO) }
    val joylinkInstalled = remember(context) { CrossPromo.isInstalled(context, CrossPromo.Target.JOYLINK) }
    val gamepadAvailable = remember { CrossPromo.available(CrossPromo.Target.GAMEPAD_PRO) }
    val joylinkAvailable = remember { CrossPromo.available(CrossPromo.Target.JOYLINK) }

    Box(
        modifier = modifier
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
                .standardPageInsets()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
        ) {
            TopBar(
                title = stringResource(R.string.promo_welcome_title),
                subtitle = stringResource(R.string.promo_welcome_subtitle),
            )
            Text(
                text = stringResource(R.string.promo_welcome_body),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
            )

            SectionLabel(text = stringResource(R.string.promo_welcome_section))

            PromoOptionCard(
                icon = { OwnAppIcon() },
                title = stringResource(R.string.promo_option_console_title),
                body = stringResource(R.string.promo_option_console_body),
                action = {
                    PrimaryButton(
                        text = stringResource(R.string.promo_option_console_action),
                        onClick = onContinue,
                    )
                },
            )
            PromoTargetCard(
                target = CrossPromo.Target.GAMEPAD_PRO,
                title = stringResource(R.string.promo_option_gamepad_title),
                installed = gamepadInstalled,
                available = gamepadAvailable,
                onOpen = onOpenTarget,
            )
            PromoTargetCard(
                target = CrossPromo.Target.JOYLINK,
                title = stringResource(R.string.promo_option_joylink_title),
                installed = joylinkInstalled,
                available = joylinkAvailable,
                onOpen = onOpenTarget,
            )
            Text(
                text = stringResource(R.string.promo_from_developer),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )

            Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TextActionButton(text = stringResource(R.string.promo_skip), onClick = onSkip)
            }
            Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
        }
    }
}

/**
 * 本 app 自己的 launcher icon。adaptive icon 的 XML 不能直接給 painterResource，
 * 改問 PackageManager 拿系統畫好的（含遮罩）再轉 bitmap，跟桌面上看到的一樣。
 */
@Composable
private fun OwnAppIcon() {
    val context = LocalContext.current
    val density = LocalDensity.current
    val sizePx = with(density) { RemotePadDimens.iconEmpty.roundToPx() }
    val bitmap: ImageBitmap? = remember(context, sizePx) {
        runCatching {
            context.packageManager.getApplicationIcon(context.packageName)
                .toBitmap(sizePx, sizePx)
                .asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier
                .size(RemotePadDimens.iconEmpty)
                .clip(RemotePadTheme.shapes.small),
        )
    } else {
        ProductIcon(painterResource(R.drawable.splash_icon))
    }
}

/** 內容區寬度上限，與首頁相同：橫放時不把卡片拉成一條。 */
private val CONTENT_MAX_WIDTH = 560.dp
