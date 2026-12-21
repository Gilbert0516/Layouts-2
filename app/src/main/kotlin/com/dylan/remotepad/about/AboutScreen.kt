package com.dylan.remotepad.about

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.dylan.remotepad.BuildConfig
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.RpChevronEndIcon
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.support.SupportEmail
import com.dylan.remotepad.support.SupportViewModel

/**
 * 關於頁（02 §2.1）。三組：幫助（常見問題、反饋）、App 資訊（版本、隱私、開源授權、原始碼）、商標聲明。
 *
 * 原始碼連結由 `about_source_url` 決定，空字串就不顯示那一列（倉庫網址在 04 §1.3 未定）。
 * 反饋列依 01 §4.9：`support_email` 空字串時整列不出現（04 §1.3 待定）。
 *
 * @param onOpenFaq 進常見問題頁（來源記為 settings）。
 * @param onOpenLicenses 進開源授權二級頁。
 * @param onOpenPrivacy 進隱私頁。
 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onOpenFaq: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    val context = LocalContext.current
    val sourceUrl = stringResource(R.string.about_source_url)
    // 反饋郵件（01 §4.9）：支援信箱未定案（04 §1.3）時 support_email 是空字串，整列不出現
    val supportViewModel: SupportViewModel = hiltViewModel()
    val feedbackAvailable = SupportEmail.isAvailable(context)
    val feedbackSubject = stringResource(R.string.feedback_subject)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RemotePadTheme.colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.about_title),
            subtitle = stringResource(R.string.app_name),
            actions = { TextActionButton(text = stringResource(R.string.action_back), onClick = onBack) },
        )

        // 幫助排最前：進關於頁的人多半是來找答案或寄信的。常見問題在反饋之前（01 §4.9）：
        // 大半的來信問的都是 FAQ 裡已經有答案的題目
        SectionLabel(text = stringResource(R.string.about_section_help))
        SettingRow(
            title = stringResource(R.string.settings_faq),
            // 沒在賣 Pro 時副標去掉「and Pro」（17 §4.3、17 D10）：付費版，或既有功能全部免費之後，FAQ 都沒有 Pro 分區
            subtitle = stringResource(
                if (supportViewModel.proOffered) R.string.settings_faq_desc else R.string.settings_faq_desc_paid,
            ),
            onClick = onOpenFaq,
            trailing = { RpChevronEndIcon() },
        )
        if (feedbackAvailable) {
            SettingRow(
                title = stringResource(R.string.settings_feedback),
                subtitle = stringResource(R.string.settings_feedback_desc),
                // 內文在點擊當下才組：Pro 狀態、連線醫生摘要隨時會變
                onClick = { supportViewModel.send(context, feedbackSubject) },
                trailing = { RpChevronEndIcon() },
            )
        }

        SectionLabel(text = stringResource(R.string.about_section_app))
        SettingRow(
            title = stringResource(R.string.settings_row_version),
            // 帶 versionCode：反饋信與商店後台都用它對版本，使用者截圖回報時一眼對得上
            value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        )
        SettingRow(
            title = stringResource(R.string.settings_row_privacy),
            subtitle = stringResource(R.string.settings_row_privacy_subtitle),
            onClick = onOpenPrivacy,
            trailing = { RpChevronEndIcon() },
        )
        SettingRow(
            title = stringResource(R.string.settings_row_licenses),
            onClick = onOpenLicenses,
            trailing = { RpChevronEndIcon() },
        )
        if (sourceUrl.isNotBlank()) {
            SettingRow(
                title = stringResource(R.string.about_row_source),
                subtitle = sourceUrl,
                onClick = { openUrl(context, sourceUrl) },
                trailing = { RpChevronEndIcon() },
            )
        }

        // 商標聲明：文字與商店長描述的 ⚖️ 段落同一份，app 內與商店口徑一致
        SectionLabel(text = stringResource(R.string.about_trademark_title))
        Text(
            text = stringResource(R.string.about_trademark_notice),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = RemotePadTheme.colors.textMuted,
        )

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }
}

/** 沒有瀏覽器時安靜略過，不彈系統崩潰。 */
internal fun openUrl(context: android.content.Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // 裝置上沒有可以開網址的 app
    }
}

/** 關於系列頁共用的段落標題。 */
@Composable
internal fun AboutSectionTitle(text: String, modifier: Modifier = Modifier) {
    SectionLabel(text = text, modifier = modifier)
}

/** 關於系列頁共用的說明文（body）。 */
@Composable
internal fun AboutBodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.body.localized(),
        color = RemotePadTheme.colors.textSecondary,
        modifier = modifier,
    )
}
