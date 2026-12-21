package com.dylan.remotepad.core.live.chat

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天朗讀（docs/28 §5.4）：系統 [TextToSpeech]，做法照副駕駛的 `SpeechOutput`（docs/23/06 §4）：
 *
 * - 第一次要唸才建引擎（非同步初始化）；直播結束 [shutdown] 放掉，沒開朗讀的人不綁 TTS 服務。
 * - 走媒體音量（`USAGE_MEDIA`＋`CONTENT_TYPE_SPEECH`），**不搶 AudioFocus**：遊戲聲在原生 Oboe 層，
 *   搶了也壓不到它，反而會讓音樂 app 以為我們要獨佔而暫停。
 * - 聲音從手機輸出（建議戴耳機），不進直播：直播的聲音只有遊戲分路與麥克風。主播沒戴耳機時麥克風會收到，
 *   這是物理上的事，面板的朗讀開關旁邊要提醒（UI 那一批）。
 * - 一次唸一則，唸完才拿下一則（[ReadAloudQueue] 決定丟哪些），不用 TTS 自己的 QUEUE_ADD：
 *   那個佇列丟不掉舊的。
 *
 * 唸的內容不進 log。
 */
@Singleton
internal class ChatSpeaker @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var speaking = false
    private val queue = ReadAloudQueue()

    fun speak(line: String) {
        var needInit = false
        val next: String?
        synchronized(lock) {
            queue.offer(line)
            if (tts == null) {
                needInit = true
                next = null
            } else {
                next = if (ready && !speaking) queue.poll() else null
                if (next != null) speaking = true
            }
        }
        if (needInit) prepare()
        next?.let(::utter)
    }

    /** 清掉還沒唸的，並打斷正在唸的（關朗讀、封鎖某人時）。 */
    fun stop() {
        val engine = synchronized(lock) {
            queue.clear()
            speaking = false
            tts
        }
        engine?.let { runCatching { it.stop() } }
    }

    fun shutdown() {
        val engine = synchronized(lock) {
            val current = tts
            tts = null
            ready = false
            speaking = false
            queue.clear()
            current
        }
        engine?.let {
            runCatching { it.stop() }
            runCatching { it.shutdown() }
        }
    }

    private fun prepare() {
        synchronized(lock) {
            if (tts != null) return
            ready = false
            var created: TextToSpeech? = null
            created = TextToSpeech(context.applicationContext) { status -> onInit(created, status) }
            tts = created
        }
    }

    private fun onInit(engine: TextToSpeech?, status: Int) {
        val next: String?
        synchronized(lock) {
            if (engine == null || engine !== tts) return
            if (status != TextToSpeech.SUCCESS) {
                Log.i(TAG, "tts init failed: $status")
                ready = false
                queue.clear()
                return
            }
            val result = runCatching { engine.setLanguage(Locale.getDefault()) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            ready = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
            if (!ready) {
                // 語言不支援：整個靜默，佇列不留（不然之後每一則都堆在這裡）
                Log.i(TAG, "tts language unavailable: $result")
                queue.clear()
                return
            }
            runCatching {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
            }
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = onUtteranceFinished()

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = onUtteranceFinished()
                    override fun onError(utteranceId: String?, errorCode: Int) = onUtteranceFinished()

                    // stop() 打斷時（API 23+）也算唸完
                    override fun onStop(utteranceId: String?, interrupted: Boolean) = onUtteranceFinished()
                },
            )
            next = if (!speaking) queue.poll() else null
            if (next != null) speaking = true
        }
        next?.let(::utter)
    }

    private fun onUtteranceFinished() {
        val next = synchronized(lock) {
            speaking = false
            if (!ready || tts == null) return
            queue.poll()?.also { speaking = true }
        }
        next?.let(::utter)
    }

    private fun utter(line: String) {
        val engine = synchronized(lock) { tts } ?: return
        val ok = runCatching { engine.speak(line, TextToSpeech.QUEUE_ADD, null, UTTERANCE_ID) }.getOrDefault(TextToSpeech.ERROR)
        if (ok != TextToSpeech.SUCCESS) {
            // 送不進去就當作唸完，不然 speaking 卡在 true 之後一則都不會唸
            onUtteranceFinished()
        }
    }

    private companion object {
        const val TAG = "LiveChatSpeech"
        const val UTTERANCE_ID = "live_chat"
    }
}
