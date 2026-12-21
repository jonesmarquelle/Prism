package com.prism.music

import android.os.SystemClock
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.PlaybackServices
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * #510 (Motorola g04, Android 14): changing the speed or pitch while a song plays made it stop, sit as if loading, and no
 * other song would play until Prism was force-stopped. Two songs written here (no network) play through Prism's own
 * player and service; while the first plays, the speed and pitch are changed in the reporter's pattern (maximum speed,
 * minimum pitch, then a few quick milder changes). The song must keep moving, the player must not keep changing its
 * speed on its own, and after a skip the next song must start and move too.
 *
 * Two kinds of file: 16-bit (the sound goes through Prism's effects and Media3's speed changer) and 32-bit float. A float
 * file stands for a phone whose decoder hands over float samples, which lossless mode (on for a new install) asks for:
 * Media3 then sends the sound past every effect, its speed changer too.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class SpeedWhilePlayingTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val dir get() = java.io.File(Fixture.context.filesDir, "speed-test")
    private var listener: AnalyticsListener? = null

    @After fun cleanUp() {
        runCatching {
            instrumentation.runOnMainSync {
                Fixture.container.player.setMusicSpeed(1f)
                Fixture.container.player.setMusicPitch(0)
                Fixture.container.player.stop()
                listener?.let { PlaybackServices.playerForTest?.removeAnalyticsListener(it) }
            }
        }
        dir.deleteRecursively()
        Fixture.container.settings.setAutoplay(true)
    }

    /** [seconds] of a [hz] sine, 44.1 kHz stereo, as a 16-bit or 32-bit float WAV. */
    private fun wav(file: java.io.File, seconds: Int, hz: Double, float: Boolean) {
        val frames = RATE * seconds
        val sample = if (float) 4 else 2
        val bytes = frames * 2 * sample
        val b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        b.putInt(16).putShort((if (float) 3 else 1).toShort()).putShort(2.toShort()).putInt(RATE).putInt(RATE * 2 * sample)
            .putShort((2 * sample).toShort()).putShort((8 * sample).toShort())
        b.put("data".toByteArray()).putInt(bytes)
        for (i in 0 until frames) {
            val v = 0.3 * sin(2 * PI * hz * i / RATE)
            if (float) b.putFloat(v.toFloat()).putFloat(v.toFloat()) else (v * 32767).toInt().toShort().let { b.putShort(it).putShort(it) }
        }
        file.writeBytes(b.array())
    }

    /**
     * [seconds] of a [hz] sine, 44.1 kHz stereo, encoded to AAC by the phone's own encoder into an .m4a: played back
     * through the phone's own decoder, as a stream is (lossless mode asks that decoder for float samples).
     */
    private fun aac(file: java.io.File, seconds: Int, hz: Double) {
        val mime = android.media.MediaFormat.MIMETYPE_AUDIO_AAC
        val format = android.media.MediaFormat.createAudioFormat(mime, RATE, 2).apply {
            setInteger(android.media.MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(android.media.MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = android.media.MediaCodec.createEncoderByType(mime)
        codec.configure(format, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = android.media.MediaMuxer(file.path, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val total = RATE * seconds
        var frame = 0
        var inputDone = false
        val info = android.media.MediaCodec.BufferInfo()
        try {
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!.order(ByteOrder.LITTLE_ENDIAN)
                        buf.clear()
                        val n = minOf(buf.remaining() / 4, total - frame)
                        for (k in 0 until n) {
                            val v = (0.3 * 32767 * sin(2 * PI * hz * (frame + k) / RATE)).toInt().toShort()
                            buf.putShort(v).putShort(v)
                        }
                        val pts = frame * 1_000_000L / RATE
                        frame += n
                        inputDone = frame >= total
                        codec.queueInputBuffer(i, 0, n * 4, pts, if (inputDone) android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (o >= 0) {
                    val ob = codec.getOutputBuffer(o)!!
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && track >= 0) {
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        muxer.writeSampleData(track, ob, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.stop(); codec.release()
            runCatching { muxer.stop() }; muxer.release()
        }
    }

    private fun <T> waitFor(ms: Long, what: () -> T?): T? {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) { what()?.let { return it }; Thread.sleep(50) }
        return null
    }

    @Test fun sixteenBitSongKeepsPlaying() = run(Kind.PCM16)

    @Test fun floatSongKeepsPlaying() = run(Kind.FLOAT)

    @Test fun decodedSongKeepsPlaying() = run(Kind.AAC)

    private enum class Kind(val label: String, val ext: String) { PCM16("16-bit", "wav"), FLOAT("float", "wav"), AAC("AAC", "m4a") }

    private fun run(kind: Kind) {
        Fixture.ready()
        val c = Fixture.container
        // Nothing else that steers the speed or stops the song: no crossfade or skip-blend, no Autoplay, no pause when
        // muted (the test phone is muted) or face down. Lossless stays as a new install has it (on).
        c.settings.setMix(false)
        c.settings.setAutoplay(false)
        c.settings.setPauseOnMute(false)
        c.settings.setFaceDownPause(false)
        runBlocking {
            withTimeout(10_000) {
                while (c.settings.current.let { it.mix.on || it.autoplay || it.behavior.pauseOnMute || it.behavior.faceDownPause }) delay(20)
            }
        }
        dir.mkdirs()
        val album = AlbumRef("Speed test album", "tstspeedalbum")
        fun song(n: Int, hz: Double) = java.io.File(dir, "speed-$n.${kind.ext}").also {
            if (kind == Kind.AAC) aac(it, SONG_SECONDS, hz) else wav(it, SONG_SECONDS, hz, kind == Kind.FLOAT)
        }.let { f ->
            Song(
                id = Song.LOCAL_PREFIX + android.net.Uri.fromFile(f), title = "Speed ${kind.label} $n",
                artists = listOf(ArtistRef("Test Artist", null)), album = album, durationSec = SONG_SECONDS,
            )
        }
        val one = song(1, 440.0)
        val two = song(2, 660.0)
        Fixture.launch()
        val exo = waitFor(20_000) { PlaybackServices.playerForTest } ?: error("Prism's playback service didn't start")

        // How often the player's speed changed, and to what (a speed the sound can't take bounced back and forth for ever).
        val changes = AtomicInteger()
        val seen = CopyOnWriteArrayList<PlaybackParameters>()
        val problems = CopyOnWriteArrayList<String>()
        val tracks = CopyOnWriteArrayList<Int>()
        val l = object : AnalyticsListener {
            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
                tracks += audioTrackConfig.encoding
            }
            override fun onPlaybackParametersChanged(eventTime: AnalyticsListener.EventTime, playbackParameters: PlaybackParameters) {
                changes.incrementAndGet()
                if (seen.size < 40) seen += playbackParameters
            }
            override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) { problems += "sink: $audioSinkError" }
            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: androidx.media3.common.PlaybackException) { problems += "player: ${error.errorCodeName}" }
        }
        listener = l
        instrumentation.runOnMainSync { exo.addAnalyticsListener(l) }

        instrumentation.runOnMainSync { c.player.playQueue(listOf(one, two), 0, QueueSource(QueueKind.ALBUM, album.title, originId = album.id)) }
        repeat(3) { if (c.player.repeatMode.value != androidx.media3.common.Player.REPEAT_MODE_OFF) { instrumentation.runOnMainSync { c.player.cycleRepeat() }; Thread.sleep(700) } }
        fun position(): Long { var at = 0L; instrumentation.runOnMainSync { at = c.player.position }; return at }
        fun state(): String { var s = ""; instrumentation.runOnMainSync { s = "state ${exo.playbackState}, playWhenReady ${exo.playWhenReady}, playing ${exo.isPlaying}, ${exo.playbackParameters}, at ${exo.currentPosition} ms" }; return s }
        assertTrue("the first song plays", waitFor(20_000) { (c.player.currentSong.value?.id == one.id && position() > 1_500).takeIf { it } } == true)

        // The reporter's pattern, while it plays: maximum speed, minimum pitch, then quick milder changes.
        val pattern = listOf<() -> Unit>(
            { c.player.setMusicSpeed(2f) }, { c.player.setMusicPitch(-12) },
            { c.player.setMusicSpeed(1.25f) }, { c.player.setMusicPitch(-3) }, { c.player.setMusicSpeed(1.5f) },
            { c.player.setMusicSpeed(0.75f) }, { c.player.setMusicPitch(2) }, { c.player.setMusicSpeed(2f) },
        )
        for ((i, step) in pattern.withIndex()) {
            instrumentation.runOnMainSync(step)
            Thread.sleep(if (i < 2) 1_200L else 250L)
        }
        Thread.sleep(1_000)
        val changesAfterPattern = changes.get()
        // The song moves on (at 2x, about two seconds of song a second), and the player settles on one speed.
        val from = position()
        Thread.sleep(3_000)
        val moved = position() - from
        val changesWhileSettled = changes.get() - changesAfterPattern
        val afterPattern = state()

        // The next song starts, and moves too.
        instrumentation.runOnMainSync { c.player.next() }
        val nextStarted = waitFor(15_000) { (c.player.currentSong.value?.id == two.id && position() > 1_500).takeIf { it } } == true
        val afterSkip = state()
        instrumentation.runOnMainSync { c.player.setPlaying(false) }

        android.util.Log.i(
            "SpeedWhilePlaying",
            "${kind.label}: output tracks' encodings $tracks (2 = 16-bit, 4 = float); moved $moved ms in 3 s after the changes; speed changes ${changes.get()} in all, $changesWhileSettled while " +
                "it should have been settled; first ones $seen; after the changes: $afterPattern; next song started: $nextStarted " +
                "($afterSkip); problems $problems",
        )
        assertTrue("no errors: $problems", problems.isEmpty())
        assertTrue("the song kept moving after the changes ($moved ms in 3 s; $afterPattern)", moved >= 2_000)
        assertTrue("the player settled on one speed ($changesWhileSettled changes in 3 s; first ones $seen)", changesWhileSettled <= 2)
        assertTrue("the next song started after a skip ($afterSkip)", nextStarted)
    }

    private companion object {
        const val RATE = 44_100
        const val SONG_SECONDS = 40
    }
}
