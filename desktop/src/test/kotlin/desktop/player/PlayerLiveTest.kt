package desktop.player

import desktop.test.TestSettings
import android.content.Context
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.stream.StreamResolver
import desktop.net.StreamHttp
import desktop.test.LiveNetwork
import kotlinx.coroutines.runBlocking
import net.sourceforge.jaad.aac.Decoder as Jaad
import net.sourceforge.jaad.aac.Receiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category

/**
 * Real songs through the whole desktop player: Prism's resolver (or NewPipe for AAC 140), Prism's stream interceptor,
 * the reader, decoder, engine and Java's sound output on the default device, at volume 0 (silence leaves the PC).
 * Proven by frames written, the position, and decoded samples that are music at a sane level.
 */
@Category(LiveNetwork::class)
class PlayerLiveTest {
    private val net = StreamHttp()
    private val settings = TestSettings.fresh()
    private val inner = InnerTube(net.http, { settings.current })
    private val resolver = StreamResolver(Context(), net.http, settings, inner).also { net.resolver = it }

    private fun firstSong(q: String): Song = runBlocking { YouTubeMusic(inner).search(q, SearchFilter.SONGS).items.filterIsInstance<SongItem>().first().song }

    /** Keeps the last track opened, to look at its decoder. */
    private class Keep(private val inner: TrackOpener) : TrackOpener {
        @Volatile var last: Track? = null
        override fun open(song: Song, startMs: Long, key: Long) = inner.open(song, startMs, key).also { last = it }
        override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)
    }

    private fun await(what: String, timeoutMs: Long, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError("timed out: $what"); Thread.sleep(20) }
    }

    /** 20 s of [song] with a seek to 60 s after 8 s; returns what it measured. */
    private fun play20s(opener: TrackOpener, song: Song, codec: String) {
        val keep = Keep(opener)
        val player = DesktopPlayer(keep, JavaSoundOutput(), initialVolume = 0f)
        var peak = 0f; var sumSq = 0.0; var n = 0L
        player.engine.taps += SoundTap { d, frames, _ -> for (i in 0 until frames * 2) { val x = d[i]; peak = maxOf(peak, kotlin.math.abs(x)); sumSq += x * x }; n += frames * 2 }
        try {
            val t0 = System.nanoTime()
            player.playQueue(listOf(song))
            await("8 s played", 30_000) { player.positionNow() >= 8000 }
            val firstSoundMs = player.stats().timeToFirstSoundMs
            player.seekTo(60_000)
            await("the seek", 10_000) { player.positionNow() in 60_000..70_000 }
            await("20 s of sound", 30_000) { player.engine.framesRendered >= 20 * 48000 }
            val st = player.state.value
            val stats = player.stats()
            val d = keep.last!!.decoder
            val trim = when (d) {
                is Mp4AacDecoder -> "priming ${d.priming} frames cut, edit list ${if (d.exactEnd) "gives the end" else "absent"}"
                is WebmOpusDecoder -> "pre-skip ${d.delay}, DiscardPadding ${if (d.sawDiscardPadding) "seen" else "not seen yet"}"
                else -> ""
            }
            println("$codec ${song.id}: ${st.format}; first sound ${firstSoundMs?.toInt()} ms, seek ${stats.lastSeekMs?.toInt()} ms, " +
                "position ${player.positionNow()} ms, frames ${stats.framesRendered}, underruns ${stats.underruns}, " +
                "peak $peak rms ${"%.3f".format(Math.sqrt(sumSq / n))}, $trim; total ${(System.nanoTime() - t0) / 1_000_000} ms")
            player.log.forEach { println("  log: $it") }
            assertTrue(st.format!!.contains(codec))
            assertNull(st.error)
            assertTrue(st.playing)
            assertEquals(1, st.queue.size)
            assertTrue("position ${player.positionNow()}", player.positionNow() in 66_000..80_000)
            // Music at a sane level: not silence, not the 32768-times-too-loud of a wrong scale.
            assertTrue("rms", Math.sqrt(sumSq / n) in 0.01..0.7)
            assertTrue("peak $peak", peak in 0.05f..1.5f)
        } finally { player.close() }
    }

    @Test fun playsARealOpusSongWithASeek() {
        val song = firstSong("Daft Punk Get Lucky")
        play20s(StreamTrackOpener(resolver, net.streamHttp), song, "opus")
    }

    @Test fun playsARealAacSongWithASeek() {
        val song = firstSong("Daft Punk Get Lucky")
        play20s(NewPipeOpener(net.streamHttp, 140), song, "aac")
    }

    /**
     * Gapless on real streams depends on the file saying where its sound ends: decodes a whole real song as fast as it
     * comes (no output) and reports whether YouTube's WebM gives DiscardPadding, and its length against what it states.
     */
    @Test fun aRealOpusSongsEndIsKnown() {
        val song = firstSong("Daft Punk Get Lucky")
        val t = StreamTrackOpener(resolver, net.streamHttp).open(song, 0, 1)
        try {
            val d = t.decoder as WebmOpusDecoder
            var frames = 0L
            while (true) { val c = d.read() ?: break; frames += c.frames }
            println("whole ${song.id}: $frames frames (${frames / 48.0} ms), stated ${d.durationFrames} (${d.durationUs / 1000} ms), DiscardPadding ${if (d.sawDiscardPadding) "given" else "not given"}")
            assertEquals(d.durationFrames.toDouble(), frames.toDouble(), 0.03 * 48000)
        } finally { t.close() }
    }

    /**
     * HE-AAC (itag 139, SBR over a 22.05 kHz core): the rate the decoder reports at open (JAAD's, from the file's header,
     * before any frame) must be the rate every frame comes out at. YouTube says SBR in the header (explicit, AOT 5), so
     * it is; were it only found in the frames (implicit), the header would give the core rate and the song would play at
     * half speed. JAAD drops some frames of these streams ("stream overrun" in its SBR parsing; the frames around them
     * decode, so the sample boundaries are right): those are counted and printed, not failed on (Prism picks Opus over
     * 139 whenever a song has it).
     */
    @Test fun aRealHeAacSongPlaysAtItsTrueRate() {
        val song = firstSong("Daft Punk Get Lucky")
        val t = NewPipeOpener(net.streamHttp, 139).open(song, 0, 1)
        try {
            val d = t.decoder as Mp4AacDecoder
            var expect = -1L; var frames = 0L; var overlaps = 0; var dropped = 0
            while (frames < 10L * d.sampleRate) {
                val c = d.read() ?: break
                if (expect >= 0 && c.startFrame < expect) overlaps++
                if (expect >= 0 && c.startFrame > expect) dropped++
                expect = c.startFrame + c.frames; frames += c.frames
            }
            // The frames' own rate, from JAAD itself, on the same stream from its start.
            val rates = HashSet<Int>()
            val dmx = Mp4Demuxer(HttpSource(net.streamHttp, object : LinkSource {
                val l = NewPipeOpener.linkFor(song.id, 139)
                override fun current() = l
                override fun refresh(code: Int) = l
            }))
            val jaad = Jaad.create(dmx.asc)
            val atOpen = jaad.config.outputFrequency.frequency
            dmx.start()
            repeat(100) { val (_, data) = dmx.nextSample() ?: return@repeat; jaad.decodeFrame(data, Receiver { _, _, r -> rates += r }) }
            println("itag 139 ${song.id}: header ${dmx.asc.take(4).joinToString(" ") { "%02x".format(it) }}, rate at open $atOpen, frames' rates $rates; " +
                "decoder ${d.sampleRate} Hz, overlapping chunks $overlaps, frames JAAD dropped $dropped in 10 s, length ${d.durationUs / 1000} ms")
            assertEquals("the rate at open is the frames' rate", setOf(atOpen), rates)
            assertEquals(44100, d.sampleRate)
            assertEquals("chunks overlapping (a wrong rate)", 0, overlaps)
            assertEquals(369_626.0, d.durationUs / 1000.0, 100.0)
        } finally { t.close() }
    }
}
