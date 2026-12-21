package com.dylan.remotepad.core.live.audio

import com.dylan.remotepad.core.session.RemoteSession
import java.nio.ByteBuffer

/**
 * 把主機會話的遊戲聲分路（[RemoteSession.openAudioTap]）包成契約的 [PcmSource]（docs/28 §7.4 第 1 點）。
 *
 * [sampleRate]／[channels] 在主機送來音訊格式之前是 0，之後才有值，主機中途換格式時也會跟著變：
 * 混音端每次讀之前都會重看（[LiveAudioPipelineImpl] 就是這樣做的）。
 * [read] 會把 [ByteBuffer.position] 往後推。
 */
class SessionPcmSource(private val tap: RemoteSession.AudioTap) : PcmSource {

    override val sampleRate: Int get() = tap.sampleRate

    override val channels: Int get() = tap.channels

    override fun read(dst: ByteBuffer): Int = tap.read(dst)

    override fun close() = tap.close()

    companion object {
        /**
         * 給串流頁組 `LiveSessionHost.gameAudio` 用：開一條分路，開不起來（控制器模式、會話已關）回 null。
         * 同一個會話再開一次會讓前一條失效（見 [RemoteSession.openAudioTap]）。
         */
        fun open(session: RemoteSession): SessionPcmSource? = session.openAudioTap()?.let(::SessionPcmSource)
    }
}
