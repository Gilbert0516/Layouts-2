package com.dylan.remotepad.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.home.ConnectPlan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * 主機捷徑小工具（01 §4.6）：主機名稱、世代，「喚醒」與「連線」兩顆。
 *
 * - 喚醒在背景送封包、不開 app（[WakeHostCallback]），結果寫回小工具自己的狀態文字。
 * - 連線開 app 進控制器模式：控制器免費、遇到待機會自己喚醒重連，一顆按鈕就能從待機一路連上。
 *   串流不放在小工具上——串流頁有 Pro 判斷也不會自己喚醒，放在桌面只會多一條走不通的路。
 *
 * 綁哪台主機存在小工具各自的 Glance 狀態裡（設定頁寫入），主機資料每次從資料庫讀，
 * 所以改名、刪除不必另外同步狀態。
 */
class HostWidget : GlanceAppWidget() {

    // 版面依實際尺寸切換（寬版一列、窄版只留按鈕、高版上下排），要拿到準確的 LocalSize
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = widgetEntryPoint(context).hostRepository()
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        // 先讀一次再進組合：Glance 每次重組都會輸出 RemoteViews，不先讀會先閃一幀空白
        val initialHostId = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)[WidgetKeys.HOST_ID]
        val initialHost = observeWidgetHost(repository, initialHostId).first()
        // 「連線」的落點（16 §6.2）：探一輪區網再由 planConnect 決定。算在這裡而不是按下時，
        // 理由與代價都寫在 WidgetConnectPlan.kt
        val plan = widgetConnectPlan(context, initialHostId)

        provideContent {
            val hostId = currentState(WidgetKeys.HOST_ID)
            val host by remember(hostId) { observeWidgetHost(repository, hostId) }
                .collectAsState(initial = if (hostId == initialHostId) initialHost else WidgetHost.Loading)
            val status = WidgetWakeStatus.fromKey(currentState(WidgetKeys.WAKE_STATUS))
            HostWidgetContent(
                host = host,
                status = status,
                appWidgetId = appWidgetId,
                // 設定頁剛換過主機時狀態會先變、plan 還是上一台的：那一輪先當作算不出來
                plan = plan.takeIf { hostId == initialHostId },
            )
        }
    }
}

/** 小工具自己的狀態欄位（Glance 的 Preferences 狀態，每個小工具一份）。 */
internal object WidgetKeys {
    val HOST_ID = stringPreferencesKey("host_id")
    val WAKE_STATUS = stringPreferencesKey("wake_status")

    /** 這次喚醒開始的時間；清狀態前比對，避免清掉使用者後來又按的那一次。 */
    val WAKE_AT = longPreferencesKey("wake_at")
}

/** 喚醒的短暫回饋。 */
internal enum class WidgetWakeStatus(val key: String) {
    SENDING("sending"),
    SENT("sent"),
    FAILED("failed"),
    NO_ADDRESS("no_address"),
    ;

    companion object {
        fun fromKey(key: String?): WidgetWakeStatus? = entries.firstOrNull { it.key == key }
    }
}

/** 小工具綁定的主機現況。 */
internal sealed interface WidgetHost {
    data object Loading : WidgetHost

    /** 設定頁被取消、或狀態還沒寫進來。 */
    data object NotConfigured : WidgetHost

    /** 綁定的主機已從 app 刪除。 */
    data object Removed : WidgetHost

    data class Present(val hostId: String, val name: String, val isPs5: Boolean) : WidgetHost
}

internal fun observeWidgetHost(repository: HostRepository, hostId: String?): Flow<WidgetHost> {
    if (hostId.isNullOrBlank()) return flowOf(WidgetHost.NotConfigured)
    return repository.observeHost(hostId).map { summary ->
        if (summary == null) {
            WidgetHost.Removed
        } else {
            WidgetHost.Present(
                hostId = summary.hostId,
                name = summary.nickname.ifBlank { summary.lastAddress.orEmpty() },
                isPs5 = summary.isPs5,
            )
        }
    }
}

// ---- 版面 ----

/**
 * 配色集中在 res/values/widget_style.xml（色值來源寫在那份檔的註解裡）；
 * 這裡只是轉成 Glance 用的 ColorProvider，不另訂色值。
 */
private object WidgetPalette {
    val background = ColorProvider(R.color.widget_background)
    val button = ColorProvider(R.color.widget_button)
    val text = ColorProvider(R.color.widget_text)
    val textSecondary = ColorProvider(R.color.widget_text_secondary)
    val accent = ColorProvider(R.color.widget_accent)
    val onAccent = ColorProvider(R.color.widget_on_accent)
    val ready = ColorProvider(R.color.widget_ready)
    val error = ColorProvider(R.color.widget_error)
}

/** 高度到這裡就改成上下排（約 2 格高）。 */
private val TALL_MIN_HEIGHT = 110.dp

/** 寬度到這裡才放得下「名稱＋兩顆按鈕」一列（約 3 格寬）。 */
private val WIDE_MIN_WIDTH = 220.dp

/** 窄版還放得下名稱那一行的高度。 */
private val NARROW_NAME_MIN_HEIGHT = 72.dp

@Composable
private fun HostWidgetContent(
    host: WidgetHost,
    status: WidgetWakeStatus?,
    appWidgetId: Int,
    plan: ConnectPlan?,
) {
    val context = LocalContext.current
    val root = GlanceModifier
        .fillMaxSize()
        .appWidgetBackground()
        .background(WidgetPalette.background)
        .cornerRadius(R.dimen.widget_corner_radius)
        .padding(horizontal = 12.dp, vertical = 8.dp)

    when (host) {
        WidgetHost.Loading -> Box(modifier = root) {}
        WidgetHost.NotConfigured -> SetupPrompt(
            modifier = root,
            title = context.getString(R.string.widget_not_configured),
            hint = context.getString(R.string.widget_not_configured_hint),
            onClick = reconfigureAction(context, appWidgetId),
        )
        WidgetHost.Removed -> SetupPrompt(
            modifier = root,
            title = context.getString(R.string.widget_host_removed),
            hint = context.getString(R.string.widget_host_removed_hint),
            onClick = reconfigureAction(context, appWidgetId),
        )
        is WidgetHost.Present -> PresentHost(modifier = root, host = host, status = status, plan = plan)
    }
}

@Composable
private fun PresentHost(
    modifier: GlanceModifier,
    host: WidgetHost.Present,
    status: WidgetWakeStatus?,
    plan: ConnectPlan?,
) {
    val context = LocalContext.current
    val size = LocalSize.current
    val wake = actionRunCallback<WakeHostCallback>()
    // 只有「就在區網上」（含待機、控制器路由會自己喚醒重連）才直接進控制器頁；
    // 其餘落點（遠端、缺帳號、缺對應、醫生）一律只開 app 首頁，交給那顆 Play
    val connect = actionStartActivity(
        if (plan is ConnectPlan.Local) {
            LaunchRequest.intent(context, host.hostId, AppMode.CONTROLLER)
        } else {
            LaunchRequest.homeIntent(context)
        },
    )
    val wakeText = context.getString(R.string.widget_action_wake)
    val connectText = context.getString(R.string.widget_action_connect)

    when {
        size.height >= TALL_MIN_HEIGHT -> Column(modifier = modifier) {
            HostInfo(host = host, status = status)
            Spacer(modifier = GlanceModifier.defaultWeight())
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                WidgetButton(wakeText, wake, primary = false, modifier = GlanceModifier.defaultWeight())
                Spacer(modifier = GlanceModifier.width(8.dp))
                WidgetButton(connectText, connect, primary = true, modifier = GlanceModifier.defaultWeight())
            }
        }

        size.width >= WIDE_MIN_WIDTH -> Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                HostInfo(host = host, status = status)
            }
            Spacer(modifier = GlanceModifier.width(8.dp))
            WidgetButton(wakeText, wake, primary = false)
            Spacer(modifier = GlanceModifier.width(8.dp))
            WidgetButton(connectText, connect, primary = true)
        }

        // 2x1：名稱讓位給按鈕；狀態文字在這個尺寸放不下，就用按鈕上的字代替
        else -> Column(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (size.height >= NARROW_NAME_MIN_HEIGHT) {
                Text(
                    text = host.name,
                    style = TextStyle(color = WidgetPalette.text, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                Spacer(modifier = GlanceModifier.height(4.dp))
            }
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                WidgetButton(
                    text = status?.let { statusText(context, it) } ?: wakeText,
                    action = wake,
                    primary = false,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                WidgetButton(connectText, connect, primary = true, modifier = GlanceModifier.defaultWeight())
            }
        }
    }
}

@Composable
private fun HostInfo(host: WidgetHost.Present, status: WidgetWakeStatus?) {
    val context = LocalContext.current
    Text(
        text = host.name,
        style = TextStyle(color = WidgetPalette.text, fontSize = 15.sp, fontWeight = FontWeight.Bold),
        maxLines = 1,
    )
    // 世代的講法與 app 內主機卡片一致（console_generation_*），不寫機型名稱（04 §5.6）
    val secondLine = status?.let { statusText(context, it) }
        ?: context.getString(if (host.isPs5) R.string.console_generation_5 else R.string.console_generation_4)
    val secondColor = when (status) {
        null, WidgetWakeStatus.SENDING -> WidgetPalette.textSecondary
        WidgetWakeStatus.SENT -> WidgetPalette.ready
        WidgetWakeStatus.FAILED, WidgetWakeStatus.NO_ADDRESS -> WidgetPalette.error
    }
    Text(
        text = secondLine,
        style = TextStyle(color = secondColor, fontSize = 12.sp),
        maxLines = 1,
    )
}

@Composable
private fun SetupPrompt(modifier: GlanceModifier, title: String, hint: String, onClick: Action) {
    Column(
        modifier = modifier.clickable(onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = title,
            style = TextStyle(color = WidgetPalette.text, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        Text(
            text = hint,
            style = TextStyle(color = WidgetPalette.accent, fontSize = 12.sp),
            maxLines = 1,
        )
    }
}

@Composable
private fun WidgetButton(
    text: String,
    action: Action,
    primary: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    Box(
        modifier = modifier
            .height(36.dp)
            .background(if (primary) WidgetPalette.accent else WidgetPalette.button)
            .cornerRadius(R.dimen.widget_inner_radius)
            .clickable(action)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TextStyle(
                color = if (primary) WidgetPalette.onAccent else WidgetPalette.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

private fun statusText(context: Context, status: WidgetWakeStatus): String = context.getString(
    when (status) {
        WidgetWakeStatus.SENDING -> R.string.widget_status_sending
        WidgetWakeStatus.SENT -> R.string.widget_status_sent
        WidgetWakeStatus.FAILED -> R.string.widget_status_failed
        WidgetWakeStatus.NO_ADDRESS -> R.string.widget_status_no_address
    },
)

/** 點小工具重新選主機：開自己的設定頁，帶上這個小工具的 id。 */
private fun reconfigureAction(context: Context, appWidgetId: Int): Action = actionStartActivity(
    Intent(context, HostWidgetConfigActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
)
