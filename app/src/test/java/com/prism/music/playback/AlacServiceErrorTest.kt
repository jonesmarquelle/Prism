package com.prism.music.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.nio.ByteBuffer

/** I85: [PlaybackService]'s own `onPlayerError` (not a copy of it) hands an ALAC decoder failure to Prism's decoder, and only that. */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class AlacServiceErrorTest {
    private val alac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_ALAC)
        .setInitializationData(listOf(ByteBuffer.allocate(24).putInt(4096).put(0).put(16).put(40).put(10).put(14)
            .put(2).putShort(255).putInt(0).putInt(0).putInt(44_100).array())).build()

    @Before fun fresh() { AlacFallback.resetForTest(); AlacFallback.platformLookup = { true } }
    private var controller: org.robolectric.android.controller.ServiceController<PlaybackService>? = null

    @After fun clean() {
        runCatching { controller?.destroy() }
        shadowOf(Looper.getMainLooper()).idle()
        AlacFallback.resetForTest(); PlaybackServices.running = null
    }

    private fun failure(code: Int) = ExoPlaybackException.createForRenderer(IllegalStateException("x"), "MediaCodecAudioRenderer", 1, alac, C.FORMAT_HANDLED, false, code)

    private fun serviceWithASong(): PlaybackService {
        controller = Robolectric.buildService(PlaybackService::class.java).create()
        val service = controller!!.get()
        shadowOf(Looper.getMainLooper()).idle()
        service.player.setMediaItem(MediaItem.Builder().setMediaId("local:alac-test").setUri("file:///nowhere.m4a").build())
        return service
    }

    @Test fun theServicesDecoderFailureTurnsPrismsDecoderOn() {
        val service = serviceWithASong()
        service.onPlayerError(failure(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertTrue(AlacFallback.active)
    }

    @Test fun theServicesDisconnectOrReclaimedCodecDoesNot() {
        val service = serviceWithASong()
        service.onPlayerError(failure(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED))
        service.onPlayerError(failure(PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED))
        assertFalse(AlacFallback.active)
    }
}
