package com.dylan.remotepad.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import com.dylan.remotepad.core.data.repo.HostRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 主機改名、刪除時把桌面上的小工具一起更新。
 *
 * 只看小工具會顯示的欄位（id、暱稱、位址、世代）：探索寫回的韌體版本、執行中應用這類欄位
 * 變動很頻繁，跟著刷只會白白重畫。第一筆就是 app 啟動時的現況，所以啟動時也會刷一次。
 * 桌面上沒有這個小工具時什麼都不做。
 */
@Singleton
class HostWidgetSync @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val hostRepository: HostRepository,
) {

    fun start(scope: CoroutineScope) {
        scope.launch {
            hostRepository.observeHosts()
                .map { hosts -> hosts.map { listOf(it.hostId, it.nickname, it.lastAddress, it.isPs5) } }
                .distinctUntilChanged()
                .collect { refresh() }
        }
    }

    private suspend fun refresh() {
        try {
            val placed = GlanceAppWidgetManager(context).getGlanceIds(HostWidget::class.java)
            if (placed.isNotEmpty()) HostWidget().updateAll(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 桌面服務不可用（少數精簡系統）時放掉：小工具下次被點或 app 下次啟動會再刷
        }
    }
}
