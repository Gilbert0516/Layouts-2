package com.dylan.remotepad.core.copilot.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 朗讀回答（docs/23/06 §3.7「朗讀」）：包系統 [TextToSpeech]。
 *
 * - 引擎在第一次 [prepare]／[speak] 時才建（非同步初始化）：AI 沒開的人進串流頁不該綁一個 TTS 服務。
 *   初始化完成前呼叫的 [speak] 只留最後一句，好了再唸。
 * - `setLanguage` 回 `LANG_MISSING_DATA`／`LANG_NOT_SUPPORTED` 時整個靜默（字幕條照常），不報錯。
 * - 走媒體音量（`USAGE_MEDIA`），**不搶 AudioFocus**：遊戲音在原生 Oboe 層，搶了也沒用，反而會讓
 *   其他 app 以為我們要獨佔。
 */
@Singleton
class SpeechOutput @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null

    /** 預先建好引擎，第一次唸的時候少等一點；重複呼叫無妨。 */
    fun prepare() {
        synchronized(lock) {
            if (tts != null) return
            ready = false
            var created: TextToSpeech? = null
            created = TextToSpeech(context.applicationContext) { status -> onInit(created, status) }
            tts = created
        }
    }

    private fun onInit(engine: TextToSpeech?, status: Int) {
        val toSpeak: String?
        synchronized(lock) {
            // 初始化回來之前已經 shutdown（或換了一個新引擎）：這個回呼作廢
            if (engine == null || engine !== tts) return
            if (status != TextToSpeech.SUCCESS) {
                Log.i(TAG, "tts init failed: $status")
                ready = false
                pending = null
                return
            }
            val result = runCatching { engine.setLanguage(Locale.getDefault()) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            ready = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
            if (!ready) Log.i(TAG, "tts language unavailable: $result")
            runCatching {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
            }
            toSpeak = if (ready) pending else null
            pending = null
        }
        toSpeak?.let(::speak)
    }

    /** 唸一句；會打斷正在唸的那句（QUEUE_FLUSH）。語言不支援時什麼都不做。 */
    fun speak(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        var needInit = false
        val engine = synchronized(lock) {
            val current = tts
            when {
                current == null -> {
                    pending = trimmed
                    needInit = true
                    null
                }
                // 初始化中（好了會唸 pending），或語言不支援（pending 永遠不會被唸，等於靜默）
                !ready -> {
                    pending = trimmed
                    null
                }
                else -> current
            }
        }
        if (needInit) {
            prepare()
            return
        }
        engine?.let { runCatching { it.speak(trimmed, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID) } }
    }

    fun stop() {
        synchronized(lock) {
            pending = null
            tts
        }?.let { runCatching { it.stop() } }
    }

    /** 放掉引擎（離開串流頁）。之後再 [speak] 會重新建。 */
    fun shutdown() {
        val engine = synchronized(lock) {
            val current = tts
            tts = null
            ready = false
            pending = null
            current
        }
        engine?.let {
            runCatching { it.stop() }
            runCatching { it.shutdown() }
        }
    }

    private companion object {
        const val TAG = "CopilotSpeech"
        const val UTTERANCE_ID = "copilot_answer"
    }
}
