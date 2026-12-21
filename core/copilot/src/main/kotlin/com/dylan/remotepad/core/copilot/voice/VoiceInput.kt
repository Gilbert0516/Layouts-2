package com.dylan.remotepad.core.copilot.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 語音辨識（docs/23/06 §3.7「辨識」）：包系統 [SpeechRecognizer]，按住說話、放開送出。
 *
 * - [available] 為 false（沒裝語音服務的機型，大陸 ROM 常見）時呼叫端不顯示麥克風，只留文字入口。
 * - API 31+ 且裝置有離線辨識時用 `createOnDeviceSpeechRecognizer`；否則一般辨識並帶
 *   `EXTRA_PREFER_OFFLINE`。離線辨識回「語言不支援」時，這個行程之後都改走一般辨識，
 *   手還按著就當場換一個重來。
 * - `SpeechRecognizer` 的方法只能在主執行緒呼叫：所有公開方法都會切到主執行緒，[Listener] 也在主執行緒回呼。
 * - 每次 [start] 是一段會話；一段會話的 [Listener.onEnd] 保證剛好一次（結果、錯誤、[cancel]、
 *   被下一次 [start] 頂掉都算），呼叫端靠它把主機麥克風接回去。
 * - 辨識器建一次重複用，[shutdown] 才 destroy；出過硬錯誤（非「沒聽到」）就丟掉重建。
 */
@Singleton
class VoiceInput @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    interface Listener {
        /** 辨識到一半的文字（可能被後面的修正）。 */
        fun onPartial(text: String)

        /** 最終結果；一定非空白。 */
        fun onResult(text: String)

        /** 辨識失敗；[isSilence] 為 true 的碼代表「沒聽到」，不是錯誤。 */
        fun onError(code: Int)

        /** 這段會話結束（在 [onResult]／[onError] 之後，或被取消時單獨呼叫）。 */
        fun onEnd()
    }

    /** 系統有沒有可用的辨識服務。查一次就記住：串流中途裝語音服務的情況不處理。 */
    val available: Boolean by lazy {
        runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }

    private val main = Handler(Looper.getMainLooper())

    // 以下欄位只在主執行緒讀寫
    private var recognizer: SpeechRecognizer? = null
    private var onDevice = false

    /** 離線辨識說過不支援目前語言：這個行程之後都走一般辨識。 */
    private var onDeviceUnsupported = false
    private var active: Session? = null

    /** 開始一段辨識；前一段還沒結束就先取消（它的 [Listener.onEnd] 照樣會收到）。 */
    fun start(listener: Listener) = onMain {
        active?.let { previous ->
            active = null
            runCatching { recognizer?.cancel() }
            previous.listener.onEnd()
        }
        val session = Session(listener)
        active = session
        begin(session)
    }

    /** 放開：停止收音、等最終結果。服務遲遲不回時 [STOP_WATCHDOG_MS] 後當成沒聽到收掉。 */
    fun stop() = onMain {
        val session = active ?: return@onMain
        if (session.stopRequested) return@onMain
        session.stopRequested = true
        runCatching { recognizer?.stopListening() }
        main.postDelayed({
            if (active === session) {
                Log.i(TAG, "no final result after stop, giving up")
                runCatching { recognizer?.cancel() }
                finish(session) { it.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }
            }
        }, STOP_WATCHDOG_MS)
    }

    /** 丟掉這一段，不要結果。只回 [Listener.onEnd]。 */
    fun cancel() = onMain {
        val session = active ?: return@onMain
        active = null
        runCatching { recognizer?.cancel() }
        session.listener.onEnd()
    }

    /** 放掉辨識器（離開串流頁）。之後再 [start] 會重新建。 */
    fun shutdown() = onMain {
        val session = active
        active = null
        destroyRecognizer()
        session?.listener?.onEnd()
    }

    private fun begin(session: Session) {
        val engine = recognizer ?: createRecognizer()?.also { recognizer = it }
        if (engine == null) {
            finish(session) { it.onError(SpeechRecognizer.ERROR_CLIENT) }
            return
        }
        try {
            engine.setRecognitionListener(session)
            engine.startListening(recognizeIntent())
        } catch (e: RuntimeException) {
            Log.w(TAG, "startListening failed", e)
            destroyRecognizer()
            finish(session) { it.onError(SpeechRecognizer.ERROR_CLIENT) }
        }
    }

    private fun createRecognizer(): SpeechRecognizer? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !onDeviceUnsupported &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            onDevice = true
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            onDevice = false
            SpeechRecognizer.createSpeechRecognizer(context)
        }
    }.onFailure { Log.w(TAG, "create recognizer failed", it) }.getOrNull()

    private fun recognizeIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (!onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    }

    private fun destroyRecognizer() {
        val engine = recognizer ?: return
        recognizer = null
        runCatching { engine.cancel() }
        runCatching { engine.destroy() }
    }

    private fun finish(session: Session, deliver: (Listener) -> Unit) {
        if (active !== session) return
        active = null
        deliver(session.listener)
        session.listener.onEnd()
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private inner class Session(val listener: Listener) : RecognitionListener {
        var stopRequested = false

        override fun onPartialResults(partialResults: Bundle?) {
            if (active !== this) return
            val text = firstResult(partialResults) ?: return
            listener.onPartial(text)
        }

        override fun onResults(results: Bundle?) {
            if (active !== this) return
            val text = firstResult(results)
            if (text == null) {
                finish(this) { it.onError(SpeechRecognizer.ERROR_NO_MATCH) }
            } else {
                finish(this) { it.onResult(text) }
            }
        }

        override fun onError(error: Int) {
            if (active !== this) return
            if (onDevice && isLanguageError(error) && !onDeviceUnsupported) {
                Log.i(TAG, "on-device recognizer lacks ${Locale.getDefault().toLanguageTag()}, falling back")
                onDeviceUnsupported = true
                // 在它自己的回呼裡 destroy 不保險：換一個新的，舊的下一輪再放
                val stale = recognizer
                recognizer = null
                main.post {
                    runCatching { stale?.destroy() }
                }
                if (!stopRequested) {
                    begin(this)
                    return
                }
            } else if (!isSilence(error)) {
                Log.i(TAG, "recognizer error $error")
                val stale = recognizer
                recognizer = null
                main.post { runCatching { stale?.destroy() } }
            }
            finish(this) { it.onError(error) }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        private const val TAG = "CopilotVoice"
        private const val STOP_WATCHDOG_MS = 6_000L

        // API 31 才有的常數，寫成數字免得低版本 lint 抱怨
        private const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        private const val ERROR_LANGUAGE_UNAVAILABLE = 13

        /** 「沒聽到」：沒有聲音或聽不出字。提問列留著讓人打字，不當錯誤報。 */
        fun isSilence(code: Int): Boolean =
            code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

        /** 沒有麥克風權限（使用者在辨識途中到系統設定關掉）。 */
        fun isPermissionError(code: Int): Boolean = code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS

        private fun isLanguageError(code: Int): Boolean =
            code == ERROR_LANGUAGE_NOT_SUPPORTED || code == ERROR_LANGUAGE_UNAVAILABLE

        private fun firstResult(bundle: Bundle?): String? =
            bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
    }
}
