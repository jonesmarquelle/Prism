package desktop.offline

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.RangeServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * B23: playlists kept downloaded (the phone's KeptPlaylists): new songs come down by themselves, a song you deleted
 * isn't fetched back, downloading it again takes that back, and a list is read at most hourly. Made-up songs; a local
 * server; no network.
 */
class KeptPlaylistsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var server: RangeServer
    private lateinit var downloads: DesktopDownloads
    private val keptSet = HashSet<String>()
    private var list: List<Song> = emptyList()
    private var reads = 0
    private var clock = 1_000_000_000L

    private fun song(id: String) = Song(id, "Made-up $id", listOf(ArtistRef("Nobody Real", null)), durationSec = 100)

    @Before fun setUp() {
        val bytes = Random(5).nextBytes(200_000)
        server = RangeServer(mapOf("a" to tmp.newFile("s.webm").apply { writeBytes(bytes) }))
        val source = SongSource { _, _ -> RemoteAudio(server.url("a", 1), bytes.size.toLong(), "audio/webm", 251, 160) }
        downloads = DesktopDownloads(tmp.newFolder("data"), FileFetcher(OkHttpClient(), source, retryPausesMs = listOf(10)), scope)
    }

    @After fun tearDown() {
        downloads.close()
        server.close()
        scope.cancel()
    }

    private fun kept() = KeptPlaylists(
        reads = android.content.FilePrefs(File(tmp.root, "kept.json")),
        kept = { keptSet.toSet() },
        setKept = { key, keep -> if (keep) keptSet += key else keptSet -= key },
        downloads = downloads,
        readList = { reads++; list to true },
        mayFetch = { true },
        now = { clock },
    )

    private fun done() = downloads.downloads.value.filterValues { it.state == DownloadState.DONE }.keys

    @Test fun newSongsComeDownAndDeletedOnesStayGone() = runBlocking {
        val k = kept()
        k.set("VLPLmade", true)
        assertTrue(k.isKept("PLmade"))
        list = listOf(song("k1"), song("k2"))
        k.sync("PLmade", force = true)
        assertTrue(downloads.awaitIdle())
        assertEquals(setOf("k1", "k2"), done())
        // You delete k1; the list gains k3: k3 comes down, k1 doesn't come back.
        downloads.remove("k1")
        list = listOf(song("k1"), song("k2"), song("k3"))
        k.sync("PLmade", force = true)
        assertTrue(downloads.awaitIdle())
        assertEquals(setOf("k2", "k3"), done())
        // Downloading k1 again yourself takes the deletion back: it stays from then on.
        downloads.download(song("k1"))
        assertTrue(downloads.awaitIdle())
        downloads.remove("k2")
        downloads.download(song("k2"))
        assertTrue(downloads.awaitIdle())
        k.sync("PLmade", force = true)
        assertTrue(downloads.awaitIdle())
        assertEquals(setOf("k1", "k2", "k3"), done())
    }

    @Test fun aKeptListIsReadAtMostHourly() = runBlocking {
        val k = kept()
        k.set("PLhourly", true)
        list = listOf(song("h1"))
        k.syncAll()
        k.syncAll()
        assertEquals(1, reads)
        clock += 61 * 60_000L
        k.syncAll()
        assertEquals(2, reads)
        assertTrue(downloads.awaitIdle())
    }

    @Test fun stoppingKeepingLeavesTheDownloadsAsTheyAre() = runBlocking {
        val k = kept()
        k.set("PLstop", true)
        list = listOf(song("s1"))
        k.sync("PLstop", force = true)
        assertTrue(downloads.awaitIdle())
        k.set("PLstop", false)
        list = listOf(song("s1"), song("s2"))
        k.syncAll()
        assertTrue(downloads.awaitIdle())
        assertEquals(setOf("s1"), done())
    }
}
