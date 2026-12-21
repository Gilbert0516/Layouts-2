package com.dylan.remotepad.faq

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.RpChevronIcon
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import kotlinx.coroutines.launch

/**
 * 常見問題頁（首頁頂欄的 FAQ 鍵、設定 → 關於 → 常見問題）。標準頁邊襯區（04 §5.2）。
 *
 * **為什麼整份內容靜態打包**：會來翻 FAQ 的人，一大半正卡在「連不上」上，那時候他的網路
 * 可能根本不通。答案要是得先連網去抓，最需要它的那一刻剛好讀不到。之後要遠端增刪題目，
 * 用 Remote Config 控制 [FaqEntry.id] 的顯示與否就好。
 *
 * **為什麼預設全部收合**：三十幾題全攤開要滾二十幾屏，而人進來是為了找**一題**；
 * 收合狀態下一屏能掃過七八個標題，找題目比讀答案快得多。
 *
 * **為什麼不做搜尋框**：三十幾題分六區，用捲的就找得到；搜尋要真的好用得處理十九種語言的
 * 分詞與同義詞，做不好的搜尋比沒有更糟——搜一次空結果，人就會認定這頁沒有答案。
 *
 * **頂部的分類列是定位，不是過濾**：題庫長到七十幾題九區之後，光用捲的要翻很久，所以頂欄下面
 * 固定一列可橫劃的分類，點一下捲到那一區。點了不把其他區藏起來——藏起來之後，人在這一區沒找到
 * 答案就會以為整頁都沒有，而題目歸在哪一區，寫的人和找的人常常想的不一樣。
 *
 * @param source 入口來源（[FaqAnalytics.SOURCE_HOME] / [FaqAnalytics.SOURCE_SETTINGS]），
 *   只用來打 `faq_open` 的埋點，不影響畫面也不影響返回行為
 * @param onAction 行動按鈕的分派，由 `AppNavHost` 實作
 * @param onContactSupport 頁尾「還是沒解決？」的寄信。傳 null 整張卡不顯示——一個點下去
 *   只會 toast「沒有 app 能處理」的出口，比沒有出口更傷
 */
@Composable
fun FaqScreen(
    source: String,
    onBack: () -> Unit,
    onAction: (FaqAction) -> Unit,
    onContactSupport: (() -> Unit)?,
    modifier: Modifier = Modifier,
    viewModel: FaqViewModel = hiltViewModel(),
) {
    val colors = RemotePadTheme.colors

    // 進頁只上報一次。旗標用 rememberSaveable：轉屏或行程被回收後重建都會重跑
    // LaunchedEffect，用 remember 會讓同一次瀏覽被算成兩三次開啟，漏斗分母就虛掉了
    var reported by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!reported) {
            viewModel.logOpen(source)
            reported = true
        }
    }

    val sections = viewModel.sections
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val anchors = remember(sections) { sectionAnchors(sections) }

    // 讀到哪一區：清單最上面那一列落在哪個分區裡
    val reading by remember(anchors) {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            anchors.indexOfLast { it <= first }.coerceAtLeast(0)
        }
    }
    // 點過的那一區先釘住，手動捲了才放掉。只看清單位置的話，最後一兩區的題目湊不滿一屏、
    // 捲不到頂，點「其他」亮起來的卻是上一區，看起來像沒點到
    var pinned by remember { mutableStateOf<Int?>(null) }
    var jumps by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress && jumps == 0 }
            .collect { byHand -> if (byHand) pinned = null }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets(),
    ) {
        // 頂欄與分類列固定在清單外面：分類列要捲到哪都點得到才有用；做成清單裡的吸頂列得墊一塊
        // 實心底色才蓋得住底下的題目，會把 Sunset 的天空漸層切出一條色塊
        TopBar(
            title = stringResource(R.string.faq_title),
            subtitle = stringResource(R.string.app_name),
            modifier = Modifier.padding(horizontal = RemotePadDimens.pageHorizontal),
            actions = {
                TextActionButton(text = stringResource(R.string.action_back), onClick = onBack)
            },
        )
        FaqSectionChips(
            sections = sections,
            selected = pinned ?: reading,
            onSelect = { index ->
                pinned = index
                scope.launch {
                    jumps++
                    try {
                        // 第一區直接回頂，連開場說明一起帶回來
                        listState.animateScrollToItem(if (index == 0) 0 else anchors[index])
                    } finally {
                        jumps--
                    }
                }
            },
            modifier = Modifier.padding(bottom = 4.dp),
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = RemotePadDimens.pageHorizontal,
                end = RemotePadDimens.pageHorizontal,
                top = 8.dp,
                bottom = RemotePadDimens.sectionGap,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 清單裡的列數有變（這裡多一列或少一列），[sectionAnchors] 的起點要跟著改
            item(key = "header") {
                Text(
                    text = stringResource(R.string.faq_intro),
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.textSecondary,
                )
            }

            sections.forEach { section ->
                item(key = "section_${section.titleRes}") {
                    Column {
                        Spacer(Modifier.height(RemotePadDimens.sectionGap))
                        SectionLabel(text = stringResource(section.titleRes))
                    }
                }
                items(section.entries, key = { it.id }) { entry ->
                    FaqRow(
                        entry = entry,
                        onExpand = viewModel::logExpand,
                        onAction = onAction,
                    )
                }
            }

            // 翻完還是沒答案的人，出口就擺在這裡
            if (onContactSupport != null) {
                item(key = "footer") {
                    Column {
                        Spacer(Modifier.height(RemotePadDimens.sectionGap))
                        FaqFooter(onContactSupport = onContactSupport)
                    }
                }
            }
        }
    }
}

/** 每個分區標題在清單裡的列號：第 0 列是開場說明，之後每區一列標題加它的題目。 */
private fun sectionAnchors(sections: List<FaqSection>): List<Int> {
    var next = 1
    return sections.map { section -> next.also { next += 1 + section.entries.size } }
}

/**
 * 頂欄下面那一列可橫劃的分類。點一下把清單捲到那一區，清單自己捲的時候亮著的那顆跟著換。
 *
 * 文字直接用分區標題，不另造一批短名：這一列和清單裡的標題是同一樣東西，叫兩個名字反而要人對照。
 * 最長的那幾個（德文的「Pro、購買與退款」）放不下也沒關係，這一列本來就是用劃的。
 */
@Composable
private fun FaqSectionChips(
    sections: List<FaqSection>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val chipState = rememberLazyListState()
    // 亮著的那顆留在左邊三分之一的位置：前一區還看得到，後面幾區也露出來
    LaunchedEffect(selected) {
        chipState.animateScrollToItem(selected, -chipState.layoutInfo.viewportSize.width / 3)
    }
    LazyRow(
        state = chipState,
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        contentPadding = PaddingValues(horizontal = RemotePadDimens.pageHorizontal),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(sections, key = { _, section -> section.titleRes }) { index, section ->
            FaqSectionChip(
                text = stringResource(section.titleRes),
                selected = index == selected,
                onClick = { onSelect(index) },
            )
        }
    }
}

/** 分類列的一顆。長相跟攻略面板的版本 chip 一致：選中是主色容器底加主色描邊。 */
@Composable
private fun FaqSectionChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = RemotePadDimens.chipHeight + 8.dp)
            .background(if (selected) colors.primaryContainer else colors.surface, shapes.small)
            .border(shapes.hairline, if (selected) colors.primary else colors.outline, shapes.small)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = RemotePadTheme.type.bodySmall.localized(),
            color = if (selected) colors.primaryBright else colors.textSecondary,
            maxLines = 1,
        )
    }
}

/**
 * 一則問答列：整列可點，展開後才顯示答案。
 *
 * 展開狀態用 `rememberSaveable`：轉屏之後讀到一半的那題還開著，不必重找。
 * 收合狀態靠右邊的 V 形指示，不掛「展開 / 收合」文字——一頁三十幾列，每列多一句
 * 會把版面吵死，箭頭翻轉在多列並置時反而更好掃。
 */
@Composable
private fun FaqRow(
    entry: FaqEntry,
    onExpand: (String) -> Unit,
    onAction: (FaqAction) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.row)
            .clickable {
                expanded = !expanded
                // 只在展開那一刻上報。收合也打的話，反覆開關同一題會把它的熱度灌成假的高
                if (expanded) onExpand(entry.id)
            }
            .padding(horizontal = RemotePadDimens.cardPadding, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.defaultMinSize(minHeight = RemotePadDimens.iconCard),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(entry.questionRes),
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            // 收合時 V 形朝下（可以往下展開），展開後翻上來
            RpChevronIcon(pointingDown = !expanded)
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(motion.stateMillis)) + fadeIn(tween(motion.stateMillis)),
            exit = shrinkVertically(tween(motion.stateMillis)) + fadeOut(tween(motion.stateMillis)),
        ) {
            Column {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(entry.answerRes),
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.textSecondary,
                )
                val action = entry.action
                if (action != null) {
                    Spacer(Modifier.height(12.dp))
                    // 這顆是答案的附屬，用次要按鈕，不該比題目本身還搶眼
                    SecondaryButton(
                        text = stringResource(action.labelRes),
                        onClick = { onAction(action) },
                    )
                }
            }
        }
    }
}

/** 頁尾寄信卡。客服信箱為空時整張卡不顯示（由呼叫端傳 null 決定）。 */
@Composable
private fun FaqFooter(onContactSupport: () -> Unit) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.faq_footer_title),
            style = RemotePadTheme.type.title.localized(),
            color = colors.text,
        )
        Text(
            text = stringResource(R.string.faq_footer_body),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textMuted,
        )
        Spacer(Modifier.height(4.dp))
        SecondaryButton(
            text = stringResource(R.string.faq_action_email),
            onClick = onContactSupport,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 開 [FaqAction.Url] 的外部連結。沒有瀏覽器時安靜略過，不讓系統丟出未處理的例外。
 * 本階段沒有題目用到，留著給之後的官方說明頁。
 */
fun openFaqUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // 裝置上沒有可以開網址的 app
    }
}
