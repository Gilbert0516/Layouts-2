package com.dylan.remotepad.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import androidx.lifecycle.lifecycleScope
import com.dylan.remotepad.MainActivity
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.UiPreferences
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.HostCard
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * 小工具的設定頁：放上桌面時選一台已配對主機，之後點「已移除」的小工具也回到這裡。
 *
 * 沒有主機時不讓人放一個空殼上桌面：給一句「先去配對」與開 app 的按鈕，並以取消結束，
 * 桌面會把這次放置收回去。
 */
@AndroidEntryPoint
class HostWidgetConfigActivity : ComponentActivity() {

    @Inject
    lateinit var hostRepository: HostRepository

    @Inject
    lateinit var uiPreferences: UiPreferences

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // 先預設取消：使用者按返回或被系統關掉時，桌面才知道不要留下這個小工具
        setResult(RESULT_CANCELED, resultIntent())
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        setContent {
            // 初值是 null 而不是某一套主題：沒選過主題的人預設哪套要看安裝來源，
            // 拿固定值當初值會先畫錯的主題再跳色；讀到之前什麼都不畫，露出的是視窗底色
            val themeKey by uiPreferences.theme.collectAsStateWithLifecycle<String?>(
                initialValue = null,
            )
            // 轉成可為 null 的型別：null＝還在讀資料庫，和「讀完了但一台都沒有」要分開畫
            val hostsFlow = remember { hostRepository.observeHosts().map<List<StoredHostSummary>, List<StoredHostSummary>?> { it } }
            val hosts by hostsFlow.collectAsStateWithLifecycle(initialValue = null)
            val theme = UiTheme.fromKey(themeKey ?: return@setContent)
            RemotePadTheme(theme = theme) {
                WidgetConfigScreen(
                    hosts = hosts,
                    onPick = ::bindHost,
                    onOpenApp = ::openApp,
                    onClose = ::finish,
                )
            }
        }
    }

    private fun bindHost(hostId: String) {
        lifecycleScope.launch {
            val context = applicationContext
            val glanceId = runCatching { GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId) }.getOrNull()
            if (glanceId != null) {
                updateAppWidgetState(context, glanceId) { prefs ->
                    prefs[WidgetKeys.HOST_ID] = hostId
                    prefs.remove(WidgetKeys.WAKE_STATUS)
                    prefs.remove(WidgetKeys.WAKE_AT)
                }
                HostWidget().update(context, glanceId)
            }
            setResult(RESULT_OK, resultIntent())
            finish()
        }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun resultIntent(): Intent = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
}

@Composable
private fun WidgetConfigScreen(
    hosts: List<StoredHostSummary>?,
    onPick: (String) -> Unit,
    onOpenApp: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    Box(
        modifier = Modifier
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
                title = stringResource(R.string.widget_config_title),
                subtitle = stringResource(R.string.widget_config_subtitle),
                actions = {
                    TextActionButton(text = stringResource(R.string.action_back), onClick = onClose)
                },
            )
            when {
                // 第一次讀資料庫前什麼都不畫，避免空狀態閃一下
                hosts == null -> Unit
                hosts.isEmpty() -> EmptyState(
                    title = stringResource(R.string.widget_config_empty_title),
                    description = stringResource(R.string.widget_config_empty_description),
                    actionText = stringResource(R.string.widget_config_open_app),
                    onAction = onOpenApp,
                )
                else -> hosts.forEachIndexed { index, host ->
                    val generation = stringResource(
                        if (host.isPs5) R.string.console_generation_5 else R.string.console_generation_4,
                    )
                    val connectedBefore = host.lastConnectedAt != null
                    HostCard(
                        name = host.nickname.ifEmpty { host.lastAddress.orEmpty() },
                        address = host.lastAddress ?: generation,
                        statusText = stringResource(
                            if (connectedBefore) R.string.home_host_paired else R.string.home_host_never_connected,
                        ),
                        status = if (connectedBefore) RpStatus.READY else RpStatus.IDLE,
                        unitLabel = String.format(Locale.US, "UNIT %02d", index + 1),
                        onClick = { onPick(host.hostId) },
                    )
                }
            }
        }
    }
}

/** 與首頁同一個內容寬度上限：平板上卡片不被拉成一條。 */
private val CONTENT_MAX_WIDTH = 560.dp
