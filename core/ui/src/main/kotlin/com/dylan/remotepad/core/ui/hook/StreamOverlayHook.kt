package com.dylan.remotepad.core.ui.hook

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dylan.remotepad.core.input.aux.AuxInputRegistry
import kotlinx.coroutines.flow.StateFlow

/**
 * 串流頁提供給疊層掛鉤的東西（docs/23/06 §4.1）。
 *
 * 刻意不給 `RemoteSession`：掛鉤只能經 [aux] 送輸入、經 [captureFrame] 拿畫面，
 * 拿不到會話本身，也就改不了畫質、關不了連線。
 */
interface StreamOverlayHost {
    val aux: AuxInputRegistry

    /** 串流中（有畫面、可送輸入）。 */
    val sessionActive: StateFlow<Boolean>

    /** 主機回報的正在執行的遊戲名；遠端會話或主機沒回報時為 null。 */
    val runningGame: StateFlow<String?>
    val isPs5: Boolean

    /** 取目前畫面的縮圖；不在串流中或取不到時回 null。 */
    suspend fun captureFrame(maxWidth: Int, maxHeight: Int): Bitmap?

    /**
     * 開付費牆（docs/28 §9.7）。掛鉤拿不到導航，只能請串流頁代開；[source] 是
     * `PaywallSource` 的代號。預設不做事，讓不需要的 host 實作不用管。
     */
    fun openPaywall(source: String) {}
}

/**
 * 串流頁疊層掛鉤。公開建置裡沒有任何實作（Hilt 的 `Set<StreamOverlayHook>` 是空集合），
 * 內部的 lab 模組以 `@IntoSet` 掛進來；串流頁對每一個呼叫 [Content]。
 */
interface StreamOverlayHook {
    @Composable
    fun Content(host: StreamOverlayHost)
}

/**
 * 串流頁的舞台掛鉤（docs/28 §4.5 純淨模式）。
 *
 * 純淨模式下手機不是用來玩的：串流頁把遊戲畫面縮成預覽、收掉虛擬手把，剩下的空間交給
 * [Console] 畫導播台。串流頁只負責版面切分與預覽那一塊，導播台裡有什麼它不知道。
 * 公開建置由 feature-live 以 `@IntoSet` 提供；沒有任何實作時純淨模式等同一般串流頁。
 */
interface StreamStageHook {
    @Composable
    fun Console(host: StreamOverlayHost, modifier: Modifier)
}
