package com.dylan.remotepad.live

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dylan.remotepad.MainActivity
import com.dylan.remotepad.R

/**
 * 背景直播的常駐通知（docs/28 §7.8、L9）：直播時長（chronometer）、狀態一行、「結束直播」與「回到 app」。
 *
 * 頻道是低重要性：不響、不跳橫幅，只在通知欄與鎖定畫面上常駐。頻道只在第一次真的要起服務時才建，
 * 功能關著的人系統設定裡不會多出一個頻道。
 */
internal object LiveNotifications {

    const val CHANNEL_ID = "live_background"

    /** 跟 app 其他通知（目前沒有）錯開；28 號文件的 01。 */
    const val NOTIFICATION_ID = 2801

    private const val REQUEST_OPEN = 0
    private const val REQUEST_END = 1

    fun ensureChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.live_service_channel_name))
            .setDescription(context.getString(R.string.live_service_channel_description))
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    /** @param content null 表示服務剛起、還沒拿到直播狀態（起服務那一瞬間） */
    fun build(context: Context, content: LiveNotificationContent?): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.live_service_title))
            .setContentText(context.getString(statusText(content?.status)))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // 內容只有狀態與時長，鎖定畫面上整則顯示也不會露出頻道或平台
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            // Android 12 起前景服務通知預設會延後最多 10 秒才顯示；直播在跑要馬上看得到
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent(context))
            .addAction(R.drawable.ic_launcher_monochrome, context.getString(R.string.live_service_action_end), endIntent(context))
            .addAction(R.drawable.ic_launcher_monochrome, context.getString(R.string.live_service_action_open), openIntent(context))
        if (content != null) {
            // chronometer 吃的是牆上時間：由開播的 elapsedRealtime 換算，使用者改系統時間也只影響這一則的起點
            val elapsed = SystemClock.elapsedRealtime() - content.startedAtElapsedMs
            builder.setWhen(System.currentTimeMillis() - elapsed.coerceAtLeast(0))
                .setShowWhen(true)
                .setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
        }
        return builder.build()
    }

    private fun statusText(status: LiveNotificationStatus?): Int = when (status) {
        null -> R.string.live_service_status_starting
        LiveNotificationStatus.LIVE -> R.string.live_service_status_live
        LiveNotificationStatus.LIVE_RECORDING -> R.string.live_service_status_live_recording
        LiveNotificationStatus.RECORDING_ONLY -> R.string.live_service_status_recording
        LiveNotificationStatus.RECONNECTING -> R.string.live_service_status_reconnecting
        LiveNotificationStatus.HOST_LOST -> R.string.live_service_status_host_lost
    }

    /**
     * 回到 app：跟桌面圖示同一個 Intent（MAIN／LAUNCHER）。MainActivity 是 singleTop、task 還在，
     * 系統只把既有的 task 帶到前面，停在原本的串流頁；不會重建頁面，也不會被當成小工具請求（沒有 extras）。
     */
    private fun openIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun endIntent(context: Context): PendingIntent = PendingIntent.getService(
        context,
        REQUEST_END,
        LiveBackgroundService.endIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
