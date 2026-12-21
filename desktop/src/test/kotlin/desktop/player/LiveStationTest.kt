package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.stream.LiveStreamException
import desktop.video.TestMedia as VideoMedia
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * B43: live stations play their HLS playlist through FFmpeg. The playlist here is a 440 Hz tone made at test time and
 * served on 127.0.0.1 (no network); the whole player plays it at volume 0 into a paced stand-in output.
 */
class LiveStationTest {
    private val servers = ArrayList<AutoCloseable>()
    private val players = ArrayList<DesktopPlayer>()
    @After fun close() { players.forEach { it.close() }; servers.forEach { it.close() } }

    private fun toneUrl(): String {
        val s = VideoMedia.serve(VideoMedia.hlsTone.parentFile).also { servers += it }
        return s.url("index.m3u8")
    }

    /** Zero crossings per second over the left side of [data] (stereo), halved: the tone's frequency. */
    private fun frequency(data: FloatArray, frames: Int, rate: Int): Double {
        var crossings = 0
        for (i in 1 until frames) if ((data[2 * (i - 1)] < 0) != (data[2 * i] < 0)) crossings++
        return crossings / 2.0 / (frames.toDouble() / rate)
    }

    @Test
    fun decodesAnHlsStationsSound() {
        FfmpegAudioDecoder(toneUrl()).use { d ->
            assertEquals(48000, d.sampleRate)
            assertEquals(2, d.channels)
            assertEquals("aac", d.codec)
            val all = FloatArrayBuilder()
            var first: Long? = null
            while (true) {
                val c = d.read() ?: break
                if (first == null) first = c.startFrame
                all.add(c.data, c.frames * 2)
            }
            val pcm = all.toArray()
            val frames = pcm.size / 2
            assertEquals("counted from the start", 0L, first)
            assertTrue("about 6 s: $frames", frames in 280_000..300_000)
            val f = frequency(pcm.copyOfRange(48_000 * 2, 96_000 * 2), 48_000, 48_000)
            assertEquals("the tone", 440.0, f, 3.0)
        }
    }

    @Test
    fun aSongMarkedLiveOpensItsPlaylist() {
        val asked = CopyOnWriteArrayList<String>()
        val inner = object : TrackOpener {
            override fun open(song: Song, startMs: Long, key: Long): Track = error("a live song never reaches the file opener")
        }
        val url = toneUrl()
        val t = LiveTrackOpener(inner, { id -> asked += id; url }).open(Song("live1", "Station", isLive = true), 0, 7)
        try {
            assertEquals(listOf("live1"), asked)
            assertEquals(7L, t.key)
            assertTrue(t.format, t.format.startsWith("live aac") && t.format.endsWith("48 kHz"))
        } finally { t.close() }
    }

    @Test
    fun aSongFoundLiveAtPlayTimeOpensItsPlaylistToo() {
        val inner = object : TrackOpener {
            override fun open(song: Song, startMs: Long, key: Long): Track = throw LiveStreamException(song.id)
        }
        val url = toneUrl()
        val t = LiveTrackOpener(inner, { url }).open(Song("s1", "Not marked"), 0, 1)
        try { assertTrue(t.format.startsWith("live")) } finally { t.close() }
    }

    @Test
    fun otherSongsGoToTheFileOpenerAsBefore() {
        val files = mapOf("a" to TestMedia.sine("live_other", 48000, 0.0, 1.0, "opus"))
        val inner = PlayerTest.FileOpener(files)
        val t = LiveTrackOpener(inner, { error("not live") }).open(Song("a", "A"), 0, 1)
        try {
            assertEquals(listOf("a@0"), inner.opens)
            assertEquals("test opus", t.format)
        } finally { t.close() }
    }

    @Test
    fun thePlayerPlaysAStationAtVolumeZero() {
        val url = toneUrl()
        val inner = object : TrackOpener {
            override fun open(song: Song, startMs: Long, key: Long): Track = throw LiveStreamException(song.id)
        }
        val p = DesktopPlayer(LiveTrackOpener(inner, { url }), NullOutput(paced = true, speed = 4.0), initialVolume = 0f, tickMs = 50, watch = false)
            .also { players += it }
        val heard = FloatArrayBuilder()
        p.engine.taps += SoundTap { d, frames, _ -> synchronized(heard) { heard.add(d, frames * 2) } }
        p.playQueue(listOf(Song("station", "A station", isLive = true)))
        val until = System.currentTimeMillis() + 20_000
        while (p.positionNow() < 3_000 && System.currentTimeMillis() < until) Thread.sleep(20)
        val st = p.state.value
        assertNull(st.error)
        assertTrue("playing", st.playing)
        assertEquals(0f, st.volume)
        assertTrue(st.format ?: "no format", st.format?.startsWith("live aac") == true)
        assertTrue("position ${p.positionNow()}", p.positionNow() >= 3_000)
        // The tap hears the mix before the player's volume (0 here, into a silent stand-in output).
        val pcm = synchronized(heard) { heard.toArray() }
        assertTrue("sound went through", pcm.isNotEmpty())
    }

    @Test
    fun closingWhileTheDeckReadsIsSafe() {
        // A crash before: the deck's thread was inside read() when the player closed the decoder from another thread.
        val url = toneUrl()
        repeat(25) { n ->
            val d = FfmpegAudioDecoder(url)
            val reader = Thread { runCatching { while (d.read() != null) Unit } }.apply { isDaemon = true; start() }
            Thread.sleep((n % 5).toLong() * 3)
            d.close()
            reader.join(5_000)
            assertTrue("the read ended after close ($n)", !reader.isAlive)
            assertNull("nothing more after close", d.read())
        }
    }
}
