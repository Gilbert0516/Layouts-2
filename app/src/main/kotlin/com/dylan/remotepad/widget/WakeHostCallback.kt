package com.dylan.remotepad.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.dylan.remotepad.core.data.repo.HostLoadResult
import com.dylan.remotepad.core.session.HostWakeup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 小工具的「喚醒」：背景送一次喚醒封包，不開 app。
 *
 * 位址用資料庫裡最後已知的 IP（首頁與主機頁探索到時會寫回）：這裡沒有時間跑一輪探索，
 * 而待機中的主機本來就還會回探索，位址通常沒變。封包送出不代表主機醒了，
 * 所以文字只說「已送出」，醒沒醒要看主機本身。
 */
class WakeHostCallback : ActionCallback {

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val state = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
        val hostId = state[WidgetKeys.HOST_ID] ?: return
        val now = System.currentTimeMillis()
        // 連點時不重送；但行程在送出中途被殺掉會留下 SENDING，過一段時間就不再擋
        val lastAt = state[WidgetKeys.WAKE_AT] ?: 0L
        if (state[WidgetKeys.WAKE_STATUS] == WidgetWakeStatus.SENDING.key && now - lastAt < SENDING_STALE_MS) return

        setStatus(context, glanceId, WidgetWakeStatus.SENDING, now)
        setStatus(context, glanceId, sendWake(context, hostId), now)

        delay(STATUS_VISIBLE_MS)
        updateAppWidgetState(context, glanceId) { prefs ->
            if (prefs[WidgetKeys.WAKE_AT] == now) {
                prefs.remove(WidgetKeys.WAKE_STATUS)
                prefs.remove(WidgetKeys.WAKE_AT)
            }
        }
        HostWidget().update(context, glanceId)
    }

    private suspend fun sendWake(context: Context, hostId: String): WidgetWakeStatus = try {
        when (val loaded = widgetEntryPoint(context).hostRepository().load(hostId)) {
            is HostLoadResult.Loaded -> {
                val host = loaded.host
                val address = host.lastAddress
                when {
                    address.isNullOrBlank() -> WidgetWakeStatus.NO_ADDRESS
                    HostWakeup.wake(address, host.registKey, host.isPs5).isSuccess -> WidgetWakeStatus.SENT
                    else -> WidgetWakeStatus.FAILED
                }
            }
            // 主機被刪掉時小工具本身會換成「已移除」；金鑰解不開要回 app 重新配對
            HostLoadResult.NotFound, is HostLoadResult.NeedsRepair -> WidgetWakeStatus.FAILED
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        WidgetWakeStatus.FAILED
    }

    private suspend fun setStatus(context: Context, glanceId: GlanceId, status: WidgetWakeStatus, at: Long) {
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[WidgetKeys.WAKE_STATUS] = status.key
            prefs[WidgetKeys.WAKE_AT] = at
        }
        HostWidget().update(context, glanceId)
    }

    private companion object {
        /** 結果文字留在小工具上的時間；整個回呼要在廣播的時限內跑完，不能留太久。 */
        const val STATUS_VISIBLE_MS = 3_500L
        const val SENDING_STALE_MS = 15_000L
    }
}
