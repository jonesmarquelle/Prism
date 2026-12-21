package desktop.offline

import com.prism.music.data.OfflineLibrary
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import desktop.data.EmptyMusicSource
import desktop.data.MusicSource
import desktop.player.Track
import desktop.player.TrackOpener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The network check (desktop/offline review, finding 6): it looks less often while offline, a burst of failures makes
 * one look, and a song, a page or a download that failed for want of a network asks it to look. No network: the check's
 * probe is made up.
 */
class NetworkCheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() = scope.cancel()

    @Test fun offlineItLooksLessAndLessOften() {
        val looks = AtomicInteger()
        val net = DesktopNetwork(scope, probe = { looks.incrementAndGet(); false }, offlineEveryMs = 100, offlineMaxMs = 800)
        net.start()
        Thread.sleep(2_500)
        net.close()
        // 100, 200, 400, 800, 800 ms apart: about 6 looks in 2.5 s (every 100 ms would be 25).
        assertTrue("looked ${looks.get()} times", looks.get() in 4..8)
    }

    @Test fun aBurstOfFailuresIsOneLook() {
        val looks = AtomicInteger()
        val net = DesktopNetwork(scope, probe = { looks.incrementAndGet(); true }, onlineEveryMs = 60_000, minGapMs = 2_000)
        net.start()
        Thread.sleep(300)
        assertEquals(1, looks.get())
        // Songs failing one after another for a second (a whole queue without a network).
        repeat(50) { net.failed(UnknownHostException("music.youtube.com")); Thread.sleep(20) }
        Thread.sleep(1_500)
        assertEquals("one look for the whole burst", 2, looks.get())
        // Something failing for another reason isn't the network's.
        net.failed(IllegalStateException("a bug"))
        Thread.sleep(2_500)
        assertEquals(2, looks.get())
        net.close()
    }

    private val song = Song("ytMadeUpNet", "Made-up Song", listOf(ArtistRef("Nobody Real", null)), durationSec = 180)

    @Test fun aSongAPageAndADownloadThatFailForWantOfANetworkSaySo() {
        val told = CopyOnWriteArrayList<Throwable>()
        // A song that won't stream.
        val stream = object : TrackOpener {
            override fun open(song: Song, startMs: Long, key: Long): Track = throw UnknownHostException("rr1.googlevideo.com")
        }
        runCatching { OfflineTrackOpener(stream, { null }, failed = { told += it }).open(song, 0, 1) }
        assertEquals(1, told.size)
        // A page that won't open.
        val youtube = object : MusicSource by EmptyMusicSource {
            override suspend fun playlist(id: String): CollectionPage = throw UnknownHostException("music.youtube.com")
        }
        val pages = OfflineMusicSource(youtube, OfflineLibrary(android.content.Context(tmp.root)), { emptyList() }, { true }, failed = { told += it })
        runBlocking { runCatching { pages.playlist("PLmadeUp") } }
        assertEquals(2, told.size)
        // A download that can't reach YouTube.
        val data = tmp.newFolder("data")
        val downloads = DesktopDownloads(
            data, FileFetcher(OkHttpClient(), { _, _ -> throw UnknownHostException("music.youtube.com") }), scope,
            failed = { told += it },
        )
        downloads.download(song)
        val end = System.currentTimeMillis() + 10_000
        while (told.size < 3 && System.currentTimeMillis() < end) Thread.sleep(50)
        downloads.close()
        assertEquals(3, told.size)
        assertTrue(told.all { DesktopNetwork.noNetwork(it) })
    }
}
