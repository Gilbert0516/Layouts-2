package com.dylan.remotepad.paywall

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.ProTag
import com.dylan.remotepad.core.ui.components.RpCheckIcon
import com.dylan.remotepad.core.ui.components.RpCrossIcon
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.hazardStripe
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import kotlinx.coroutines.delay

/**
 * Pro 付費牆（01 §4.10、03 §7、05 §9 付費牆列）。標準頁邊襯區，底部按鈕靠
 * `standardPageInsets` 的 safeDrawing 避讓手勢列（04 §5.2）。
 *
 * 頁面結構：標題（`display`）與 Mecha 的一條警示條（本頁唯一一處紋理裝飾，05 §5.4）、
 * 直播的免費與 Pro 對照表（docs/28 §9.2）與「既有功能本來就免費」一行、單一價格卡
 * （首發期顯示首發價、劃線原價、折扣與真實倒數）、購買、還原購買、退款政策、隱私連結。
 *
 * 文案守 docs/28 §9.3 第 1、2 點：寫「買斷目前的 Pro 功能」，不寫沒有訂閱、永久、以後所有功能。
 * 從某一項直播功能點進來時那一列排第一並加強調；從試用結束的總結頁進來時多一段說明。
 *
 * 依這次啟動收什麼換說法（docs/28 §9.7，[PaywallViewModel.advancedOffered]）：
 * - 新用戶（進階四項在收）：副標、免費列加 Pro 列、「既有功能本來就免費」，價格卡照首發期。
 * - 早期用戶（進階四項不收）：副標換成實話「直播功能你都有了，Pro 只多關浮水印」，表裡只剩浮水印那一列，
 *   不列免費列、不講試用，價格固定顯示首發價商品、不劃線不倒數。
 *
 * 未購買關閉直接返回，不做二次挽留（01 §4.10）。
 *
 * @param onBack 關閉付費牆，回到觸發它的畫面。
 * @param onOpenPrivacy 進隱私頁。
 * @param tvNote 只在 Android TV 傳入的補充說明（docs/11 D4：手機上同帳號買過會自動解鎖），
 * 放在購買區正下方；手機傳 null 不顯示。
 */
@Composable
fun PaywallScreen(
    onBack: () -> Unit,
    onOpenPrivacy: () -> Unit,
    tvNote: String? = null,
    viewModel: PaywallViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val purchased by viewModel.purchased.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    // 進頁只上報一次；轉屏重建時 rememberSaveable 旗標還在，不重報
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!shown) {
            shown = true
            viewModel.logShow()
        }
    }

    val close: () -> Unit = {
        viewModel.logClose()
        onBack()
    }
    BackHandler(onBack = close)

    // 購買成功後讓「已解鎖」狀態出現一瞬間再退回觸發位置（01 §4.10）
    LaunchedEffect(purchased) {
        if (purchased) {
            delay(CLOSE_AFTER_PURCHASE_MS)
            onBack()
        }
    }

    var message by remember { mutableStateOf<PaywallMessage?>(null) }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { message = it }
    }
    LaunchedEffect(message) {
        if (message != null) {
            delay(MESSAGE_MS)
            message = null
        }
    }

    val colors = RemotePadTheme.colors

    // TV 上遙控器第一下方向鍵會落到右上角的關閉；有 tvNote 就是 TV，直接把焦點放在購買
    val buyFocus = remember { FocusRequester() }
    // pending 時購買按鈕停用拿不到焦點，交給系統預設順序（19 D2）
    LaunchedEffect(tvNote != null, state.isPro, state.purchasePending, state.billingUnavailable) {
        if (tvNote != null && !state.isPro && !state.purchasePending && !state.billingUnavailable) {
            runCatching { buyFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .standardPageInsets()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
        ) {
            PaywallHeader(onClose = close)

            // 試用只對新用戶存在；早期用戶照理進不來這個來源，進來了也不講試用
            if (viewModel.fromTrialEnd && viewModel.advancedOffered) {
                Text(
                    text = stringResource(R.string.live_pro_trial_end_note),
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.text,
                )
            }

            Text(
                text = stringResource(
                    if (viewModel.advancedOffered) R.string.live_pro_subtitle else R.string.live_pro_subtitle_early,
                ),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
            )

            BenefitTable(
                rows = orderedRows(viewModel.highlight, viewModel.offeredFeatures, viewModel.advancedOffered),
                highlight = viewModel.highlight,
            )

            // 直播助手上線後，從串流頁點進來的人最容易誤會成「以前免費的現在要錢了」（docs/28 §9.7）。
            // 早期用戶不放：句尾「Pro 只多了上面這些直播功能」跟副標重複，而且他們表上只有一列
            if (viewModel.advancedOffered) {
                Text(
                    text = stringResource(R.string.live_pro_existing_free),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                )
            }

            PriceCard(state = state)

            if (state.isPro) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.pro_unlocked_title),
                        style = RemotePadTheme.type.title.localized(),
                        color = colors.text,
                    )
                    ProTag()
                }
                Text(
                    text = stringResource(
                        if (viewModel.advancedOffered) R.string.live_pro_unlocked_desc else R.string.live_pro_unlocked_desc_early,
                    ),
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.textSecondary,
                )
            } else {
                // 付款還在處理中：再買一次會重複扣款，按鈕停用並常駐說明，付清或取消後自動恢復（19 D2）
                if (state.purchasePending) {
                    Text(
                        text = stringResource(R.string.pro_pending_note),
                        style = RemotePadTheme.type.body.localized(),
                        color = colors.textSecondary,
                    )
                }
                PrimaryButton(
                    text = stringResource(R.string.pro_buy_now),
                    onClick = { viewModel.onBuyClick(activity) },
                    modifier = Modifier.fillMaxWidth().focusRequester(buyFocus),
                    // 買不了（docs/38 A4）時按了只會失敗，直接停用；價格區已經說明原因
                    enabled = !state.purchasePending && !state.billingUnavailable,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextActionButton(
                        text = stringResource(R.string.pro_restore),
                        onClick = viewModel::onRestoreClick,
                    )
                    TextActionButton(
                        text = stringResource(R.string.pro_privacy_policy),
                        onClick = onOpenPrivacy,
                    )
                }
            }

            // TV 上的人多半已經在手機上買過；緊貼還原按鈕講，讀完往上一格就按得到
            if (tvNote != null) {
                Text(
                    text = tvNote,
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.textSecondary,
                )
            }

            Text(
                text = stringResource(R.string.pro_one_time_note),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )
            Text(
                text = stringResource(R.string.pro_refund_note),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )

            Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
        }

        // 提示疊在畫面底部、不跟著內容捲：放在捲動區最後時，內容超過一屏就整條被推出畫面，
        // 按了購買或還原看起來像沒反應
        message?.let {
            RpSnackbar(
                text = stringResource(messageRes(it)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .standardPageInsets()
                    .padding(horizontal = RemotePadDimens.pageHorizontal)
                    .padding(bottom = RemotePadDimens.sectionGap),
            )
        }
    }
}

/**
 * 標題區。Mecha 在標題下方畫一條警示條（05 §9 付費牆列、§5.4 每頁最多一處），
 * Hud 沒有這個紋理，整條不畫。
 */
@Composable
private fun PaywallHeader(onClose: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = displayCase(stringResource(R.string.pro_title)),
                style = RemotePadTheme.type.display.localized(),
                color = RemotePadTheme.colors.text,
                modifier = Modifier.weight(1f),
            )
            TextActionButton(text = stringResource(R.string.pro_close), onClick = onClose)
        }
        if (RemotePadTheme.texture.hazardEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(HAZARD_HEIGHT)
                    .hazardStripe(),
            )
        }
    }
}

/**
 * 直播的免費與 Pro 對照表（docs/28 §9.2）。免費有的列也列出來打勾，避免看起來像「免費什麼都不能做」。
 *
 * @param rows 要畫的列，已經篩好、排好（[orderedRows]）。
 * @param highlight 使用者點的是哪一項：排到第一列並加強調，讓他一眼看到「剛才那個」在 Pro 裡。
 */
@Composable
private fun BenefitTable(rows: List<BenefitRowSpec>, highlight: ProFeature?) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.panel)
            .carbonTexture()
            .border(RemotePadTheme.shapes.border, colors.outline, RemotePadTheme.shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(modifier = Modifier.weight(1f))
            ColumnHeader(text = stringResource(R.string.pro_column_free), color = colors.textMuted)
            // Hud 的 Pro 欄標題用 primaryBright（05 §9）；Mecha 的 primaryBright 等同主色
            ColumnHeader(text = stringResource(R.string.pro_column_pro), color = colors.primaryBright)
        }
        // 付費牆只講「現在就有」的權益（實機回饋 六-1、09 §4-3 決策）：未實作的不進表
        rows.forEach { row ->
            BenefitRow(
                title = stringResource(row.titleRes),
                inFreeTier = row.inFreeTier,
                highlighted = highlight != null && row.feature == highlight,
            )
        }
    }
}

@Composable
private fun ColumnHeader(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text = text,
        style = RemotePadTheme.type.label.localized(),
        color = color,
        textAlign = TextAlign.Center,
        modifier = Modifier.width(CELL_WIDTH),
    )
}

@Composable
private fun BenefitRow(title: String, inFreeTier: Boolean, highlighted: Boolean) {
    val colors = RemotePadTheme.colors
    // 強調列只鋪底色、不加左右內距：兩個勾選欄要跟其他列對齊，文字往內縮一點就好
    val rowModifier = if (highlighted) {
        Modifier
            .fillMaxWidth()
            .background(colors.primaryContainer, RemotePadTheme.shapes.small)
            .padding(vertical = 6.dp)
    } else {
        Modifier.fillMaxWidth()
    }
    Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = if (highlighted) 8.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = RemotePadTheme.type.body.localized(),
                color = if (highlighted) colors.primaryBright else colors.text,
            )
        }
        Box(modifier = Modifier.width(CELL_WIDTH), contentAlignment = Alignment.Center) {
            if (inFreeTier) {
                RpCheckIcon(color = colors.ready)
            } else {
                RpCrossIcon(color = colors.textMuted)
            }
        }
        Box(modifier = Modifier.width(CELL_WIDTH), contentAlignment = Alignment.Center) {
            RpCheckIcon(color = colors.primary)
        }
    }
}

/**
 * 單一價格卡（01 §4.10）。首發期顯示首發價（`number`）、劃線原價、`-N%` 與真實倒數；
 * 倒數歸零後這張卡自動變成原價卡（04 §1.3）。
 * 早期用戶（[PaywallUiState.fixedLaunchPrice]）只顯示首發價商品的價格本身：不掛標籤、不劃線、不倒數。
 * 確定買不了（[PaywallUiState.billingUnavailable]，docs/38 A4）時整張卡只放一句說明：
 * 俄羅斯等 Play 不提供付款的地區以前會看到美元兜底價，按了購買才失敗。已解鎖的人照舊顯示價格。
 */
@Composable
private fun PriceCard(state: PaywallUiState) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.panel)
            .carbonTexture()
            .border(RemotePadTheme.shapes.border, colors.outline, RemotePadTheme.shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.billingUnavailable && !state.isPro) {
            Text(
                text = stringResource(R.string.pro_billing_unavailable),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
            )
            return@Column
        }
        // 早期用戶不掛標籤：「首發價」會讓人以為有期限，「原價」又不是他實際付的那一檔
        if (!state.fixedLaunchPrice) {
            Text(
                text = stringResource(
                    if (state.launchPriceActive) R.string.pro_discount_label else R.string.pro_price_original_label,
                ),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = state.price,
                style = RemotePadTheme.type.number.localized(),
                color = colors.text,
            )
            if (state.launchPriceActive) {
                Text(
                    text = state.originalPrice,
                    style = RemotePadTheme.type.bodySmall.localized()
                        .copy(textDecoration = TextDecoration.LineThrough),
                    color = colors.textMuted,
                )
                if (state.discountPercent > 0) {
                    Text(
                        text = stringResource(R.string.pro_discount_off, state.discountPercent),
                        style = RemotePadTheme.type.label.localized(),
                        color = colors.primaryBright,
                        modifier = Modifier
                            .background(colors.primaryContainer, RemotePadTheme.shapes.small)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        if (state.launchPriceActive) {
            Text(
                text = stringResource(
                    R.string.pro_discount_countdown,
                    formatRemaining(state.remainingMillis),
                ),
                style = RemotePadTheme.type.number.localized(),
                color = colors.primaryBright,
            )
        }
    }
}

/** 剩餘時間：不到一天用 hh:mm:ss，超過一天用「d 天 hh:mm」（01 §4.10 只顯示真實剩餘時間）。 */
@Composable
private fun formatRemaining(millis: Long): String {
    val totalSeconds = (millis / 1_000L).coerceAtLeast(0L)
    val days = totalSeconds / SECONDS_PER_DAY
    val hours = (totalSeconds % SECONDS_PER_DAY) / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return if (days > 0) {
        stringResource(R.string.pro_countdown_days, days.toInt(), hours.toInt(), minutes.toInt())
    } else {
        stringResource(R.string.pro_countdown_hms, hours.toInt(), minutes.toInt(), seconds.toInt())
    }
}

private fun messageRes(message: PaywallMessage): Int = when (message) {
    PaywallMessage.PURCHASE_SUCCESS -> R.string.pro_purchase_success
    PaywallMessage.PURCHASE_FAILED -> R.string.pro_purchase_failed
    PaywallMessage.PURCHASE_CANCELED -> R.string.pro_purchase_canceled
    PaywallMessage.RESTORE_SUCCESS -> R.string.pro_restore_success
    PaywallMessage.RESTORE_NONE -> R.string.pro_restore_none
    PaywallMessage.PRICE_NOT_READY -> R.string.pro_price_not_ready
    PaywallMessage.PURCHASE_PENDING -> R.string.pro_purchase_pending
    PaywallMessage.RESTORE_ERROR -> R.string.pro_restore_error
    PaywallMessage.RESTORE_PENDING -> R.string.pro_restore_pending
    PaywallMessage.BILLING_UNAVAILABLE -> R.string.pro_billing_unavailable
}

/** launchPurchase 需要 Activity；Compose 只拿得到 Context，沿 ContextWrapper 鏈往上找。 */
internal fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * 對照表的一列。[inFreeTier] 為 true 代表免費欄也打勾。
 *
 * [feature] 是這一列對應的直播 Pro 功能，付費牆依來源（`PaywallSource.LIVE_*`）把它排到第一列；
 * 免費列為 null。
 *
 * 2026-11 之前這張表列的是既有的串流 Pro 權益（1080p、HEVC、外網、TV 等，`pro_row_*`）。
 * 那些功能 17 D10 起已經免費（docs/28 §9.1 不回收），整張換成直播這一組；舊字串留著不刪，19 語都翻好了。
 */
private data class BenefitRowSpec(
    val titleRes: Int,
    val inFreeTier: Boolean,
    val feature: ProFeature? = null,
)

/**
 * 列的順序照 docs/28 §9.2：免費也有的排前面，Pro 專屬排後面。這裡列的是全集，這次啟動畫哪幾列由 [orderedRows] 篩。
 *
 * 畫質那一列 2026-11-16 拿掉（直播畫質不收費），字串 `live_pro_row_hq` 也一併從 19 語刪了。
 * 圖片與文字圖層還沒有介面，鏡頭那一列不提它。
 */
private val BENEFIT_ROWS = listOf(
    BenefitRowSpec(R.string.live_pro_row_free_live, inFreeTier = true),
    BenefitRowSpec(R.string.live_pro_row_free_tools, inFreeTier = true),
    BenefitRowSpec(R.string.live_pro_row_overlays, inFreeTier = false, feature = ProFeature.LIVE_OVERLAYS),
    BenefitRowSpec(R.string.live_pro_row_vertical, inFreeTier = false, feature = ProFeature.LIVE_VERTICAL),
    BenefitRowSpec(R.string.live_pro_row_simulcast, inFreeTier = false, feature = ProFeature.LIVE_SIMULCAST),
    BenefitRowSpec(R.string.live_pro_row_replay, inFreeTier = false, feature = ProFeature.LIVE_REPLAY),
    BenefitRowSpec(R.string.live_pro_row_watermark, inFreeTier = false, feature = ProFeature.LIVE_NO_WATERMARK),
)

/**
 * 這次啟動要畫的列：Pro 列只留真的在收費的（[offered]），免費列只在進階四項有在收時畫
 * （早期用戶的進階功能本來就免費，再列「免費可以在一個平台直播」反而像被限制）。
 * 點進來的那一項排第一，其餘照原順序。
 */
private fun orderedRows(
    highlight: ProFeature?,
    offered: Set<ProFeature>,
    advancedOffered: Boolean,
): List<BenefitRowSpec> {
    val rows = BENEFIT_ROWS.filter { row -> row.feature?.let { it in offered } ?: advancedOffered }
    if (highlight == null) return rows
    val (first, rest) = rows.partition { it.feature == highlight }
    return first + rest
}

private val CELL_WIDTH = 56.dp
private val HAZARD_HEIGHT = 6.dp
private const val CLOSE_AFTER_PURCHASE_MS = 300L
private const val MESSAGE_MS = 3_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val SECONDS_PER_DAY = 86_400L
