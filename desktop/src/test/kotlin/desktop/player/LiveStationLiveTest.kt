package desktop.player

import android.content.Context
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.stream.StreamResolver
import desktop.net.StreamHttp
import desktop.test.LiveNetwork
import desktop.test.TestSettings
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category

/**
 * B43 on the real network: a 24/7 station's playlist from Prism's resolver, read through FFmpeg for a few seconds
 * (decoded only, nothing reaches a sound device).
 */
@Category(LiveNetwork::class)
class LiveStationLiveTest {
    @Test
    fun aRealStationGivesSound() {
        val net = StreamHttp()
        val settings = TestSettings.fresh()
        val inner = InnerTube(net.http, { settings.current })
        val resolver = StreamResolver(Context(), net.http, settings, inner).also { net.resolver = it }
        // A station on air now: YouTube's search with its Live filter, as Prism's own search finds them.
        val stations = kotlinx.coroutines.runBlocking {
            com.prism.music.data.innertube.YouTubeMusic(inner).search("lofi radio", com.prism.music.data.innertube.SearchFilter.LIVE).items
        }.filterIsInstance<com.prism.music.data.model.SongItem>().map { it.song }
        assertTrue("a station on air", stations.isNotEmpty() && stations.all { it.isLive })
        val master = resolver.liveManifest(stations.first().id)
        val url = LiveHls.soundUrl(net.http, master)
        assertTrue("the AAC-LC rendition (itag 234), not the master", url != master && url.contains("/itag/234/"))
        val t0 = System.nanoTime()
        FfmpegAudioDecoder(url).use { d ->
            var frames = 0L; var sumSq = 0.0; var firstMs: Long? = null
            while (frames < 5L * d.sampleRate) {
                val c = d.read() ?: break
                if (firstMs == null) firstMs = (System.nanoTime() - t0) / 1_000_000
                frames += c.frames
                for (i in 0 until c.frames * 2) sumSq += c.data[i] * c.data[i]
            }
            val rms = Math.sqrt(sumSq / (frames * 2).coerceAtLeast(1))
            println("live station: ${LiveTrackOpener.formatOf(d)}, first sound decoded after $firstMs ms, $frames frames, rms $rms")
            assertTrue("5 s decoded", frames >= 5L * d.sampleRate)
            assertTrue("sound, not silence: $rms", rms > 0.001)
        }
    }
}
