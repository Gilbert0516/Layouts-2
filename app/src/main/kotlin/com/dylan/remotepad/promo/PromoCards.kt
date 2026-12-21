package com.dylan.remotepad.promo

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.localized

/*
 * 導流卡片：問卷（21 §1）與首頁空狀態的「我沒有主機」面板（27 B1）共用同一套卡片，
 * 兩個入口長得一樣，使用者才認得出是同一份推薦。
 */

/**
 * 一個選項：圖示 + 標題 + 說明，下面一顆按鈕。卡片本身不可點：誤觸帶去商店在數據上是轉化、
 * 在體驗上是事故（21 §1）。
 *
 * @param action null 時不畫按鈕列（目標 app 的系統版本門檻沒過，推過去是死路）。
 */
@Composable
internal fun PromoOptionCard(
    icon: @Composable () -> Unit,
    title: String,
    body: String,
    action: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(shapes.hairline, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = RemotePadTheme.type.titleSmall.localized(),
                    color = colors.text,
                )
                Text(
                    text = body,
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                    textAlign = TextAlign.Start,
                )
            }
        }
        if (action != null) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                action()
            }
        }
    }
}

/**
 * 某個導流目標的卡片：圖示、說明與「取得／打開 <產品名>」都由 [target] 決定，標題由入口自己給
 * （問卷講「你手上有什麼」，面板直接寫產品名）。
 *
 * @param installed 已安裝就顯示「打開」；呼叫方在入口出現時查一次，不必每次重組都問 PackageManager。
 * @param available false 時不給按鈕（[CrossPromo.available]）。
 */
@Composable
internal fun PromoTargetCard(
    target: CrossPromo.Target,
    title: String,
    installed: Boolean,
    available: Boolean,
    onOpen: (CrossPromo.Target) -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(target.nameRes)
    PromoOptionCard(
        icon = { ProductIcon(painterResource(target.iconRes)) },
        title = title,
        body = stringResource(target.bodyRes),
        action = if (available) {
            {
                SecondaryButton(
                    text = stringResource(
                        if (installed) R.string.promo_action_open else R.string.promo_action_get,
                        name,
                    ),
                    onClick = { onOpen(target) },
                )
            }
        } else {
            null
        },
        modifier = modifier,
    )
}

/** 目標 app 的商店 icon（隨 app 打包的 192px 圖），切成小按鈕同款圓角。 */
@Composable
internal fun ProductIcon(painter: Painter) {
    Image(
        painter = painter,
        contentDescription = null,
        modifier = Modifier
            .size(RemotePadDimens.iconEmpty)
            .clip(RemotePadTheme.shapes.small),
    )
}

/** 產品名（不翻譯）。 */
@get:StringRes
internal val CrossPromo.Target.nameRes: Int
    get() = when (this) {
        CrossPromo.Target.GAMEPAD_PRO -> R.string.promo_name_gamepad
        CrossPromo.Target.JOYLINK -> R.string.promo_name_joylink
    }

/** 一段兩行以內的產品介紹；問卷與面板同一句。 */
@get:StringRes
internal val CrossPromo.Target.bodyRes: Int
    get() = when (this) {
        CrossPromo.Target.GAMEPAD_PRO -> R.string.promo_option_gamepad_body
        CrossPromo.Target.JOYLINK -> R.string.promo_option_joylink_body
    }

@get:DrawableRes
internal val CrossPromo.Target.iconRes: Int
    get() = when (this) {
        CrossPromo.Target.GAMEPAD_PRO -> R.drawable.promo_icon_gamepad_pro
        CrossPromo.Target.JOYLINK -> R.drawable.promo_icon_joylink
    }
