package com.dylan.remotepad.feature.hosts.wizard.steps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.hosts.R

/**
 * 歡迎頁（01 §5.1）：一屏講完四件事——三步流程、要有自己的主機（27 B1-3）、先開主機的遠端遊玩、
 * 無廣告無訂閱。這幾段不可點，所以不用 [com.dylan.remotepad.feature.hosts.common.ChoiceCard]：無底無框、左側一條主色短條，
 * 和後面要點選的卡片一眼分得開（實機回饋：長得一樣會被當成按鈕去點）。唯一的動作是外層骨架的主按鈕。
 *
 * 付費相關（串流先試後買、高畫質買斷）不放這裡：第一次打開還沒用過任何功能就談錢，
 * 只會讓人覺得後面有坑，等到真的碰到 Pro 功能時由付費牆講。
 * 準備卡只講「主機端開遠端遊玩＋開機或待機」（實機回饋 二-11）：這個開關沒開，免 PIN 註冊與
 * 遠端連線全都失敗，等到註冊失敗才講已經太遲。不提同一個 Wi‑Fi：登入帳號後走網路打洞，
 * 不在同一個網路也能設定，同網路只是 PIN 備援與區網掃描的條件，由那兩處自己講。
 */
@Composable
fun WelcomeStep(modifier: Modifier = Modifier) {
    // 幾段字量少，貼頂排會在下半屏留一大片空白：撐滿可用高度後垂直置中，
    // 底部多留一點讓視覺重心略偏上。字多到超出一屏（大字級、橫屏）時照常捲動。
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val viewport = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = viewport)
                .padding(bottom = viewport * OPTICAL_LIFT),
            verticalArrangement = Arrangement.spacedBy(ITEM_GAP, Alignment.CenterVertically),
        ) {
            InfoItem(
                title = stringResource(R.string.hosts_wizard_welcome_steps_title),
                description = stringResource(R.string.hosts_wizard_welcome_steps_desc),
            )
            // 需求放在「先開遠端遊玩」之前（27 B1-3）：沒有主機的人要在登入之前就知道這裡沒有東西給他
            InfoItem(
                title = stringResource(R.string.hosts_wizard_welcome_need_title),
                description = stringResource(R.string.hosts_wizard_welcome_need_desc),
            )
            InfoItem(
                title = stringResource(R.string.hosts_wizard_welcome_prepare_title),
                description = stringResource(R.string.hosts_wizard_welcome_prepare_desc),
            )
            InfoItem(
                title = stringResource(R.string.hosts_wizard_welcome_ads_title),
                description = stringResource(R.string.hosts_wizard_welcome_ads_desc),
            )
        }
    }
}

/** 三段之間的距離：比頁面 sectionGap 大一倍，一屏只有三段時才不會擠成一團。 */
private val ITEM_GAP = 32.dp

/** 置中後再往上提的比例（占可用高度）。 */
private const val OPTICAL_LIFT = 0.08f

/** 不可點的說明段：左側主色短條 + 標題 + 說明，沒有卡片底色與描邊。 */
@Composable
private fun InfoItem(title: String, description: String, modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.cardPadding),
    ) {
        Spacer(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(colors.primary),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = RemotePadTheme.type.title.localized(),
                color = colors.text,
            )
            Text(
                text = description,
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
            )
        }
    }
}
