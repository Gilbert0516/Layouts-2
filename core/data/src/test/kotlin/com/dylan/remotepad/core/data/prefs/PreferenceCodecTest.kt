package com.dylan.remotepad.core.data.prefs

import com.dylan.remotepad.core.data.db.LayoutOrientation
import kotlin.test.Test
import kotlin.test.assertEquals

class PreferenceCodecTest {

    @Test
    fun `enum round trip keeps the value`() {
        StreamResolution.entries.forEach { value ->
            assertEquals(
                value,
                PreferenceCodec.decode(
                    PreferenceCodec.encode(value),
                    StreamResolution.entries.toTypedArray(),
                    StreamResolution.P720,
                ),
            )
        }
        StreamFps.entries.forEach { value ->
            assertEquals(
                value,
                PreferenceCodec.decode(
                    PreferenceCodec.encode(value),
                    StreamFps.entries.toTypedArray(),
                    StreamFps.FPS30,
                ),
            )
        }
        StreamCodec.entries.forEach { value ->
            assertEquals(
                value,
                PreferenceCodec.decode(
                    PreferenceCodec.encode(value),
                    StreamCodec.entries.toTypedArray(),
                    StreamCodec.H264,
                ),
            )
        }
        VideoScaling.entries.forEach { value ->
            assertEquals(
                value,
                PreferenceCodec.decode(
                    PreferenceCodec.encode(value),
                    VideoScaling.entries.toTypedArray(),
                    VideoScaling.FIT,
                ),
            )
        }
        RemoteConnectMode.entries.forEach { value ->
            assertEquals(
                value,
                PreferenceCodec.decode(
                    PreferenceCodec.encode(value),
                    RemoteConnectMode.entries.toTypedArray(),
                    RemoteConnectMode.PSN_AUTO,
                ),
            )
        }
        AppMode.entries.forEach { value ->
            assertEquals(
                value,
                PreferenceCodec.decode(
                    PreferenceCodec.encode(value),
                    AppMode.entries.toTypedArray(),
                    AppMode.CONTROLLER,
                ),
            )
        }
    }

    @Test
    fun `unknown or missing enum value falls back to the default`() {
        assertEquals(
            StreamResolution.P720,
            PreferenceCodec.decode("4k", StreamResolution.entries.toTypedArray(), StreamResolution.P720),
        )
        assertEquals(
            StreamFps.FPS30,
            PreferenceCodec.decode(null, StreamFps.entries.toTypedArray(), StreamFps.FPS30),
        )
        assertEquals(
            StreamCodec.H264,
            PreferenceCodec.decode("", StreamCodec.entries.toTypedArray(), StreamCodec.H264),
        )
        assertEquals(
            VideoScaling.FIT,
            PreferenceCodec.decode("ZOOM", VideoScaling.entries.toTypedArray(), VideoScaling.FIT),
        )
        assertEquals(
            RemoteConnectMode.PSN_AUTO,
            PreferenceCodec.decode(
                "relay",
                RemoteConnectMode.entries.toTypedArray(),
                RemoteConnectMode.PSN_AUTO,
            ),
        )
    }

    @Test
    fun `enum decoding is case sensitive and does not guess`() {
        assertEquals(
            StreamCodec.H264,
            PreferenceCodec.decode("HEVC", StreamCodec.entries.toTypedArray(), StreamCodec.H264),
        )
    }

    @Test
    fun `bitrate round trip`() {
        assertEquals(BitrateMode.Auto, PreferenceCodec.decodeBitrate(PreferenceCodec.encodeBitrate(BitrateMode.Auto)))

        val manual = BitrateMode.Manual(15_000)
        assertEquals(manual, PreferenceCodec.decodeBitrate(PreferenceCodec.encodeBitrate(manual)))
    }

    @Test
    fun `bitrate falls back to auto on garbage and clamps to the allowed range`() {
        assertEquals(BitrateMode.Auto, PreferenceCodec.decodeBitrate(null))
        assertEquals(BitrateMode.Auto, PreferenceCodec.decodeBitrate("15000"))
        assertEquals(BitrateMode.Auto, PreferenceCodec.decodeBitrate("manual:abc"))
        assertEquals(BitrateMode.Manual(BitrateMode.MIN_KBPS), PreferenceCodec.decodeBitrate("manual:1"))
        assertEquals(BitrateMode.Manual(BitrateMode.MAX_KBPS), PreferenceCodec.decodeBitrate("manual:999999"))
    }

    @Test
    fun `decoder round trip`() {
        assertEquals(
            DecoderSelection.Auto,
            PreferenceCodec.decodeDecoder(PreferenceCodec.encodeDecoder(DecoderSelection.Auto)),
        )

        val named = DecoderSelection.Named("c2.android.avc.decoder")
        assertEquals(named, PreferenceCodec.decodeDecoder(PreferenceCodec.encodeDecoder(named)))
    }

    @Test
    fun `decoder falls back to auto on garbage`() {
        assertEquals(DecoderSelection.Auto, PreferenceCodec.decodeDecoder(null))
        assertEquals(DecoderSelection.Auto, PreferenceCodec.decodeDecoder("c2.android.avc.decoder"))
        assertEquals(DecoderSelection.Auto, PreferenceCodec.decodeDecoder("name:"))
        assertEquals(DecoderSelection.Auto, PreferenceCodec.decodeDecoder("name:   "))
    }

    @Test
    fun `layout orientation falls back to the default`() {
        LayoutOrientation.entries.forEach { value ->
            assertEquals(value, LayoutOrientation.fromKey(value.storageKey))
        }
        assertEquals(LayoutOrientation.DEFAULT, LayoutOrientation.fromKey(null))
        assertEquals(LayoutOrientation.DEFAULT, LayoutOrientation.fromKey("SQUARE"))
    }

    @Test
    fun `stream defaults are the free profile`() {
        val default = StreamSettings.DEFAULT

        assertEquals(StreamResolution.P720, default.resolution)
        assertEquals(StreamFps.FPS30, default.fps)
        assertEquals(StreamCodec.H264, default.codec)
        assertEquals(BitrateMode.Auto, default.bitrate)
        assertEquals(VideoScaling.FIT, default.scaling)
        assertEquals("720p30", ProCachePreferences.DEFAULT_FREE_STREAM_MAX_PROFILE)
        assertEquals("hud", UiPreferences.LEGACY_DEFAULT_THEME)
        assertEquals("sunset", UiPreferences.NEW_INSTALL_DEFAULT_THEME)
    }
}
