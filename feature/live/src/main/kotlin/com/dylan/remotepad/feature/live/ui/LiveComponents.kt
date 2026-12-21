package com.dylan.remotepad.feature.live.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.ui.components.ProTag
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.insets.findActivity
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import kotlinx.coroutines.delay

/**
 * 直播畫面共用的小元件。只讀主題 token，不寫任何字面顏色（05 §2.2）。
 *
 * core-ui 的 `rpClickable` 是 internal，所以可點的卡片在這裡自己處理按下態：
 * 照 05 §8.1，按下時底色換成 `surfaceElevated`，不用 ripple。
 */

/**
 * 可點的卡片：平台格子、玩法選項、已存目的地。
 * 帶了 [onLongClick] 才接長按（已存目的地長按刪除），長按時震一下；[onLongClickLabel] 給 TalkBack 念。
 */
@Composable
internal fun LiveCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    contentDescription: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill by animateColorAsState(
        when {
            pressed || selected -> colors.surfaceElevated
            else -> colors.surface
        },
        tween(motion.pressMillis, easing = motion.pressEasing),
        label = "liveCardFill",
    )
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.minTouch)
            .background(fill, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(
                width = if (selected) shapes.border else shapes.hairline,
                color = if (selected) colors.primary else colors.outline,
                shape = shapes.panel,
            )
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onLongClickLabel = onLongClickLabel,
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongClick()
                        },
                        onClick = onClick,
                    )
                } else {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                },
            )
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .alpha(if (enabled) 1f else colors.disabledAlpha),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/**
 * 開關列。[locked] 時右邊換成 PRO 標籤、點了交給 [onLocked]（開付費牆，不改設定，docs/28 §9.7）。
 */
@Composable
internal fun LiveToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    locked: Boolean = false,
    onLocked: () -> Unit = {},
    dense: Boolean = true,
) {
    SettingRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        dense = dense,
        modifier = modifier,
        onClick = { if (locked) onLocked() else onCheckedChange(!checked) },
        trailing = {
            if (locked) {
                ProTag()
            } else {
                Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
            }
        },
    )
}

/** 段落小標＋說明，給面板與設定流程裡的分區用（比 SectionLabel 多一行可選的說明）。 */
@Composable
internal fun LiveSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = displayCase(text),
        style = RemotePadTheme.type.label.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = modifier.padding(top = 4.dp, bottom = 2.dp),
    )
}

@Composable
internal fun LiveBodyText(text: String, modifier: Modifier = Modifier, muted: Boolean = true) {
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        color = if (muted) RemotePadTheme.colors.textMuted else RemotePadTheme.colors.textSecondary,
        modifier = modifier,
    )
}

/**
 * 音量表：一條橫桿，[level] 0 到 1。顏色只用主題的 ready 與 error（快爆音時轉 error），
 * 旁邊一定有文字標籤（狀態不只靠顏色，05 §3.1 規則 3）。
 */
@Composable
internal fun LevelMeter(label: String, level: Float, modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val clamped = level.coerceIn(0f, 1f)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary,
            modifier = Modifier.width(56.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
                .background(colors.surface, shapes.small)
                .border(shapes.hairline, colors.outline, shapes.small),
        ) {
            if (clamped > 0.005f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(clamped)
                        .background(if (clamped > CLIP_LEVEL) colors.error else colors.ready, shapes.small),
                )
            }
        }
    }
}

/** 音量表轉紅的門檻：再上去 limiter 就要開始壓了。 */
private const val CLIP_LEVEL = 0.92f

/**
 * 面板頂端那一排快捷鍵的其中一顆：圖示＋一行小字，最小 48dp。
 * 開著的狀態用主色容器底，並把「開／關」念給 TalkBack。
 */
@Composable
internal fun QuickActionTile(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    locked: Boolean = false,
    stateText: String? = null,
    icon: @Composable (tint: androidx.compose.ui.graphics.Color) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = when {
        active -> colors.primaryContainer
        pressed -> colors.surfaceElevated
        else -> colors.surface
    }
    val tint = when {
        danger -> colors.error
        active -> colors.primaryBright
        else -> colors.textSecondary
    }
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 60.dp, minWidth = RemotePadDimens.minTouch)
            .background(fill, shapes.small)
            .border(
                shapes.hairline,
                when {
                    danger -> colors.error
                    active -> colors.primary
                    else -> colors.outline
                },
                shapes.small,
            )
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                if (stateText != null) stateDescription = stateText
            }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            icon(tint)
        }
        Text(
            text = displayCase(label),
            style = RemotePadTheme.type.label.localized(),
            color = tint,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        if (locked) {
            Text(
                text = stringResource(com.dylan.remotepad.core.ui.R.string.rp_tag_pro),
                style = RemotePadTheme.type.label.localized(),
                color = colors.onAccent,
                modifier = Modifier
                    .background(colors.accent, shapes.small)
                    .padding(horizontal = 4.dp),
            )
        }
    }
}

/** 每秒跳一次的時長，從 `SystemClock.elapsedRealtime()` 起算（LiveState.Active 的約定）。 */
@Composable
internal fun rememberElapsedMs(startedAtElapsedMs: Long): Long {
    var now by remember(startedAtElapsedMs) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(startedAtElapsedMs) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            // 對齊到下一個整秒，時長才不會在 0.9 秒和 1.1 秒之間抖
            val elapsed = now - startedAtElapsedMs
            delay(1000L - (elapsed % 1000L).coerceIn(0L, 999L))
        }
    }
    return (now - startedAtElapsedMs).coerceAtLeast(0L)
}

/** 檔位的顯示名稱（`720p30`）。這是規格寫法，各語言一樣，不走字串資源。 */
internal fun LiveQuality.label(): String = "${shortSide}p$fps"

/**
 * 依名稱取字串資源：平台目錄（docs/28 §6.3）與推流錯誤的說明放在 core-live，key 名稱是資料。
 * 取不到（遠端新增的平台、平台代理還沒放）回 null，由呼叫端退回 fallback。
 */
internal fun Context.stringByName(name: String?): String? {
    if (name.isNullOrBlank()) return null
    val id = resources.getIdentifier(name, "string", packageName)
    return if (id == 0) null else runCatching { getString(id) }.getOrNull()
}

/**
 * 吃掉落在面板空白處的觸控，免得穿過去按到底下的虛擬手把（同串流頁攻略面板的做法）。
 * 只吃 down：吃 move 會讓子元件的捲動放棄拖動。
 */
internal fun Modifier.swallowTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false).consume()
    }
}

/**
 * 開網址（平台的金鑰頁）。只吃 https，目錄被遠端覆蓋時也不會變成注入口（docs/28 §6.3）。
 *
 * 在 app 裡用 Custom Tabs 開（docs/33 §4.3）：關掉就回到原本那一步，不用自己切回 app。
 * 開不了（沒有支援的瀏覽器、系統擋掉）才退回一般的 ACTION_VIEW。
 */
internal fun Context.openWebPage(url: String) {
    if (!url.startsWith("https://")) return
    val uri = Uri.parse(url)
    val activity = findActivity()
    try {
        val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
        // 不是從 Activity 叫的（理論上不會）才另開工作；從 Activity 開，關掉分頁才會回到原位
        if (activity == null) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        tab.launchUrl(activity ?: this, uri)
        return
    } catch (_: RuntimeException) {
        // 往下退回一般的瀏覽器
    }
    try {
        startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // 沒有瀏覽器的裝置（極少見）：按了沒反應比崩潰好
    } catch (_: SecurityException) {
        // 同上
    }
}

/** 開這個 app 的系統設定頁（權限被永久拒絕時唯一的出路）。 */
internal fun Context.openAppSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

internal fun Context.openSystemSettings(action: String) {
    runCatching { startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** 圖示按鈕的外框：48dp 點擊區、置中放圖示，帶 contentDescription。 */
@Composable
internal fun LiveIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = RemotePadDimens.minTouch,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}

/** 數字＋單位的小格，膠囊與導播台狀態列用（比 StatTile 更緊）。 */
@Composable
internal fun InlineStat(number: String, unit: String?, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = number, style = RemotePadTheme.type.button, color = RemotePadTheme.colors.text)
        if (unit != null) {
            Text(text = unit, style = RemotePadTheme.type.numberUnit, color = RemotePadTheme.colors.textMuted)
        }
    }
}
