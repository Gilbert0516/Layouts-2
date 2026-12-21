package com.dylan.remotepad.about

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 開源授權二級頁（02 §2.1）。三段：一行說明與原始碼連結、第三方清單、AGPL 全文。
 *
 * 全部靜態、不需要網路。全文以 `res/raw/license_agpl.txt` 讀進來，按段落餵給 LazyColumn，
 * 讀檔在 IO 執行緒。這是 AGPL §6(d) 在 app 內的那一半（另一半是商店長描述末尾一行）。
 */
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val sourceUrl = stringResource(R.string.about_source_url)

    val paragraphs by produceState(initialValue = emptyList<String>(), context) {
        value = withContext(Dispatchers.IO) {
            context.resources.openRawResource(R.raw.license_agpl)
                .bufferedReader()
                .use { it.readText() }
                .split(PARAGRAPH_SEPARATOR)
                .map(String::trimEnd)
                .filter { it.isNotBlank() }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(RemotePadTheme.colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        item(key = "top") {
            TopBar(
                title = stringResource(R.string.licenses_title),
                actions = {
                    TextActionButton(text = stringResource(R.string.action_back), onClick = onBack)
                },
            )
        }

        item(key = "summary") {
            AboutBodyText(
                text = if (sourceUrl.isBlank()) {
                    stringResource(R.string.licenses_summary)
                } else {
                    stringResource(R.string.licenses_summary_with_source, sourceUrl)
                },
            )
        }

        // AGPL §6(d) 要求對應原始碼「以同一途徑提供」，光印出網址不夠，要點得開。
        // 沿用關於頁那一列的字串，不新增 key，因此不必再跑一輪翻譯。
        if (sourceUrl.isNotBlank()) {
            item(key = "source_link") {
                SettingRow(
                    title = stringResource(R.string.about_row_source),
                    subtitle = sourceUrl,
                    onClick = { openUrl(context, sourceUrl) },
                )
            }
        }

        item(key = "third_party_label") {
            AboutSectionTitle(text = stringResource(R.string.licenses_section_third_party))
        }
        items(ThirdPartyNotices.All, key = { it.name }) { component ->
            SettingRow(
                title = component.name,
                subtitle = "${component.version} · ${component.url}",
                value = component.license,
            )
        }

        item(key = "license_label") {
            AboutSectionTitle(text = stringResource(R.string.licenses_section_license))
        }
        if (paragraphs.isEmpty()) {
            item(key = "license_loading") {
                AboutBodyText(text = stringResource(R.string.licenses_loading))
            }
        } else {
            items(paragraphs.size, key = { "license_$it" }) { index ->
                Text(
                    text = paragraphs[index],
                    style = RemotePadTheme.type.mono.localized(),
                    color = RemotePadTheme.colors.textSecondary,
                    overflow = TextOverflow.Visible,
                )
            }
        }

        item(key = "bottom") {
            Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
        }
    }
}

private const val PARAGRAPH_SEPARATOR = "\n\n"
