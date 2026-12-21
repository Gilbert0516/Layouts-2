package com.dylan.remotepad.core.ui.input

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry

/** 實體手柄事件的接收端（由 ViewModel 實作）。 */
interface GamepadEventSink {
    /** @return 是否吃掉這個按鍵。 */
    fun onGamepadKey(deviceId: Int, keyCode: Int, down: Boolean): Boolean

    /** 交給呼叫端決定要讀哪些軸。 */
    fun onGamepadMotion(deviceId: Int, event: MotionEvent): Boolean
}

/**
 * 可聚焦的空 View：實體手柄的 KeyEvent 與搖桿 MotionEvent 都送到目前聚焦的 View，
 * 所以只要它拿著焦點就能在頁面內攔截，不必改 Activity。
 */
private class GamepadCaptureView(context: Context, private val sink: GamepadEventSink) : View(context) {

    /** 不是手柄來的按鍵（TV 遙控器）；null 代表照舊交給系統。 */
    var onOtherKey: ((KeyEvent) -> Boolean)? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // 手柄沒吃掉的按鍵才輪到 onOtherKey：TV 遙控器的來源也帶方向鍵位元，會先被當成手柄問一次，
    // 由 sink 自己決定不收（見 GamepadDeviceRegistry.isFullController）。onOtherKey 為 null 時
    // 與以前完全相同：手柄吃掉就 true，其餘一律交給系統。
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (GamepadDeviceRegistry.isGamepadKey(event) && event.repeatCount == 0 &&
            sink.onGamepadKey(event.deviceId, keyCode, true)
        ) {
            return true
        }
        return onOtherKey?.invoke(event) == true || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (GamepadDeviceRegistry.isGamepadKey(event) && sink.onGamepadKey(event.deviceId, keyCode, false)) {
            return true
        }
        return onOtherKey?.invoke(event) == true || super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!GamepadDeviceRegistry.isGamepadMotion(event)) return super.onGenericMotionEvent(event)
        return sink.onGamepadMotion(event.deviceId, event) || super.onGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) requestFocus()
    }
}

/**
 * 放在沉浸頁任一處（1dp 大小），進入組合時取得焦點。
 *
 * 抽屜、快捷面板、對話框裡的開關與輸入框都會把焦點搶走，關掉之後沒人還回來，
 * 實體手柄就從此沒反應（實機回報）。[focusKey] 變化時重新要一次焦點，
 * 呼叫端把「面板開關、對話框開關」這類狀態丟進來即可。
 *
 * @param onOtherKey 不是手柄來的按鍵（按下與放開各呼叫一次）。TV 串流頁用它接遙控器的確認鍵與
 *   Menu 鍵：焦點在這個 View 上時，那些按鍵不會經過 Compose 的 key modifier。回 true 代表吃掉。
 *   手機頁不帶，行為與以前完全相同。
 */
@Composable
fun GamepadCapture(
    sink: GamepadEventSink,
    modifier: Modifier = Modifier,
    focusKey: Any? = null,
    onOtherKey: ((KeyEvent) -> Boolean)? = null,
) {
    // 必須是狀態：普通區域變數每次重組都會變回 null，LaunchedEffect 永遠拿不到 View。
    var view by remember { mutableStateOf<GamepadCaptureView?>(null) }
    // View 活得比單次組合久，回呼走最新的那一份，免得抓到舊畫面的狀態
    val latestOtherKey by rememberUpdatedState(onOtherKey)
    AndroidView(
        modifier = modifier.size(1.dp),
        factory = { context ->
            GamepadCaptureView(context, sink).also { created ->
                if (onOtherKey != null) created.onOtherKey = { event -> latestOtherKey?.invoke(event) == true }
                view = created
            }
        },
        update = { it.requestFocus() },
    )
    LaunchedEffect(sink, focusKey) { view?.requestFocus() }
}
