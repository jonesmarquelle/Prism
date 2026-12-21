package desktop.video

import android.content.Context
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.SongItem
import com.prism.music.data.stream.StreamResolver
import desktop.net.StreamHttp
import desktop.test.LiveNetwork
import desktop.test.TestSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category
import java.io.File

/**
 * B28 on the real network: a song's music video found the phone's way, its picture read through Prism's ranged
 * reader and decoded (pictures only, no sound device), and how far it runs from the song measured.
 */
@Category(LiveNetwork::class)
class MusicVideoLiveTest {
    @Test
    fun aRealSongsVideoPlaysOnItsClock() = runBlocking {
        val net = StreamHttp()
        val settings = TestSettings.fresh()
        val inner = InnerTube(net.http, { settings.current })
        val resolver = StreamResolver(Context(), net.http, settings, inner).also { net.resolver = it }
        val ytm = YouTubeMusic(inner)
        val song = ytm.search("Rick Astley Never Gonna Give You Up", SearchFilter.SONGS).items
            .filterIsInstance<SongItem>().map { it.song }.first { !it.isVideo }
        val dir = File(System.getProperty("prism.data") ?: "build/test-data", "video-live-${System.nanoTime()}")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val videos = MusicVideos(ytm, { resolver }, net.streamHttp, net.http, dir, scope, { settings.current })
        val videoId = videos.videoOf(song)
        assertNotNull("${song.title} has a video", videoId)
        println("music video: ${song.id} -> $videoId")

        val t0 = System.nanoTime()
        VideoStream(videos.source(videoId!!), startMs = 30_000).use { v ->
            var frames = 0
            var first: Long? = null
            val until = System.currentTimeMillis() + 30_000
            while (frames < 60 && System.currentTimeMillis() < until) {
                v.failure?.let { throw AssertionError("decoder failed", it) }
                val f = v.take(0) ?: run { Thread.sleep(5); null } ?: continue
                if (first == null) first = (System.nanoTime() - t0) / 1_000_000
                frames++
                v.recycle(f)
            }
            println("video: ${v.info}, first picture after $first ms, $frames frames")
            assertTrue("pictures decoded: $frames", frames >= 60)
        }

        val t1 = System.nanoTime()
        val lag = videos.sync.lagMs(song.id, videoId)
        println("lag: $lag ms, measured in ${(System.nanoTime() - t1) / 1_000_000} ms (${videos.sync.last})")
        assertTrue("measured (a match or a clear no-match): ${videos.sync.last}", videos.sync.last?.startsWith("sync ${song.id} ->") == true)
    }
}
