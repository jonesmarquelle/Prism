package desktop.offline

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.RangeServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * B22's queue and file store, against a local server that serves ranges as googlevideo does: whole files, a part left
 * by a crash going on from its last byte, a finished file the list never heard of, refusals and fresh links, failures
 * in words, and nothing half-written ever under a finished name. No network.
 */
class DownloadQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var data: File
    private lateinit var bytes: ByteArray
    private lateinit var server: RangeServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val links = AtomicInteger(0)
    private var itag = 251
    private val opened = ArrayList<DesktopDownloads>()

    private val song = Song("dlSong01", "Made-up Song", listOf(ArtistRef("Nobody Real", null)), durationSec = 200)

    @Before fun setUp() {
        data = tmp.newFolder("data")
        bytes = Random(7).nextBytes(3_500_000)
        val served = tmp.newFile("served.webm").apply { writeBytes(bytes) }
        server = RangeServer(mapOf("a" to served))
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        server.close()
        scope.cancel()
    }

    private fun source() = SongSource { _, refused ->
        val v = links.incrementAndGet()
        if (refused > 0) assertTrue(refused == 403 || refused >= 500)
        RemoteAudio(server.url("a", v), bytes.size.toLong(), "audio/webm; codecs=\"opus\"", itag, 160)
    }

    private fun downloads(fetcher: FileFetcher = FileFetcher(OkHttpClient(), source(), retryPausesMs = listOf(10, 10, 10))) =
        DesktopDownloads(data, fetcher, scope).also { opened += it }

    private fun finished(d: DesktopDownloads): File = File(d.index[song.id]!!.file!!)

    @Test fun aSongComesDownWholeAndStaysAcrossRestarts() {
        val d = downloads()
        d.download(song)
        assertTrue(d.awaitIdle())
        val info = d.downloads.value[song.id]!!
        assertEquals(DownloadState.DONE, info.state)
        val f = finished(d)
        assertEquals("dlSong01.webm", f.name)
        assertArrayEquals(bytes, f.readBytes())
        assertFalse("no part left", File(f.path + ".prism.part").exists())
        // Fetched in bounded ranges, never one open-ended request.
        assertTrue(server.requests.all { it.end - it.start + 1 <= (1L shl 20) })
        d.close()
        val again = downloads()
        assertEquals(DownloadState.DONE, again.downloads.value[song.id]!!.state)
        assertEquals(f, again.fileOf(song.id))
    }

    @Test fun aPartLeftByACrashGoesOnFromItsLastByte() {
        val folder = File(data, "downloads").apply { mkdirs() }
        val target = File(folder, "dlSong01.webm")
        File(target.path + ".prism.part").writeBytes(bytes.copyOf(1_500_000))
        DownloadIndex(File(data, "downloads.json")).put(
            DownloadEntry(song.id, song, DownloadState.DOWNLOADING, file = target.path, itag = 251, length = bytes.size.toLong()),
        )
        val d = downloads()
        assertTrue(d.awaitIdle())
        assertEquals(DownloadState.DONE, d.downloads.value[song.id]!!.state)
        assertEquals("the first range starts where the part ended", 1_500_000L, server.requests.first().start)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun aPartFromAnotherFormatStartsOver() {
        val folder = File(data, "downloads").apply { mkdirs() }
        val target = File(folder, "dlSong01.webm")
        File(target.path + ".prism.part").writeBytes(ByteArray(900_000) { 1 })
        DownloadIndex(File(data, "downloads.json")).put(
            DownloadEntry(song.id, song, DownloadState.DOWNLOADING, file = target.path, itag = 140, length = bytes.size.toLong()),
        )
        val d = downloads()
        assertTrue(d.awaitIdle())
        assertEquals(0L, server.requests.first().start)
        assertArrayEquals(bytes, finished(d).readBytes())
    }

    @Test fun aFinishedFileTheListDidntHearOfCountsWhenWhole() {
        val folder = File(data, "downloads").apply { mkdirs() }
        val target = File(folder, "dlSong01.webm").apply { writeBytes(bytes) }
        DownloadIndex(File(data, "downloads.json")).put(
            DownloadEntry(song.id, song, DownloadState.DOWNLOADING, file = target.path, itag = 251, length = bytes.size.toLong()),
        )
        val d = downloads()
        assertTrue(d.awaitIdle())
        assertEquals(DownloadState.DONE, d.downloads.value[song.id]!!.state)
        assertTrue("nothing fetched", server.requests.isEmpty())
    }

    @Test fun aShortFileUnderAFinishedNameIsNeverTrusted() {
        val folder = File(data, "downloads").apply { mkdirs() }
        val target = File(folder, "dlSong01.webm").apply { writeBytes(bytes.copyOf(1000)) }
        DownloadIndex(File(data, "downloads.json")).put(
            DownloadEntry(song.id, song, DownloadState.QUEUED, file = target.path, itag = 251, length = bytes.size.toLong()),
        )
        val d = downloads()
        assertTrue(d.awaitIdle())
        assertArrayEquals(bytes, finished(d).readBytes())
    }

    @Test fun aFinishedDownloadWhoseFileIsGoneIsDroppedAndStrayPartsGo() {
        val folder = File(data, "downloads").apply { mkdirs() }
        val stray = File(folder, "other.webm.prism.part").apply { writeBytes(ByteArray(10)) }
        DownloadIndex(File(data, "downloads.json")).put(
            DownloadEntry(song.id, song, DownloadState.DONE, file = File(folder, "dlSong01.webm").path, length = 5, bytes = 5),
        )
        val d = downloads()
        assertNull(d.downloads.value[song.id])
        assertFalse(stray.exists())
    }

    @Test fun aRefusedLinkIsLookedUpAgainAndReadingGoesOnFromTheSameByte() {
        // The first link is turned away past the first range; the fresh one (v=2) serves the rest.
        server.answer = { _, v, start -> if (v == "1" && start > 0) 403 else null }
        val d = downloads()
        d.download(song)
        assertTrue(d.awaitIdle())
        assertEquals(DownloadState.DONE, d.downloads.value[song.id]!!.state)
        val refused = server.requests.first { it.code == 403 }
        assertTrue(server.requests.any { it.version == "2" && it.start == refused.start && it.code == 206 })
        assertArrayEquals(bytes, finished(d).readBytes())
    }

    @Test fun aDroppedConnectionIsTriedAgainFromWhatArrived() {
        server.cutAfter = 300_000
        val d = downloads()
        d.download(song)
        assertTrue(d.awaitIdle())
        assertArrayEquals(bytes, finished(d).readBytes())
    }

    @Test fun aSongYouTubeNoLongerHasFailsWithWordsAndCanBeTriedAgain() {
        server.answer = { _, _, _ -> 404 }
        val d = downloads()
        d.download(song)
        assertTrue(d.awaitIdle())
        val info = d.downloads.value[song.id]!!
        assertEquals(DownloadState.FAILED, info.state)
        assertNotNull(info.failure)
        assertTrue(info.failure!!.contains("404"))
        server.answer = { _, _, _ -> null }
        d.retryFailed()
        assertTrue(d.awaitIdle())
        assertEquals(DownloadState.DONE, d.downloads.value[song.id]!!.state)
    }

    @Test fun deletingTakesTheFileAndItsPlaceInTheList() {
        val d = downloads()
        d.download(song)
        assertTrue(d.awaitIdle())
        val f = finished(d)
        d.remove(song.id)
        assertFalse(f.exists())
        assertNull(d.downloads.value[song.id])
        assertNull(DownloadIndex(File(data, "downloads.json"))[song.id])
    }

    @Test fun deletingWhileItComesDownLeavesNothingBehind() {
        server.answer = { _, _, start -> if (start > 0) { Thread.sleep(150); null } else null }
        val d = downloads()
        d.download(song)
        Thread.sleep(100)
        d.remove(song.id)
        assertTrue(d.awaitIdle())
        val folder = File(data, "downloads")
        assertTrue("files left: ${folder.list()?.toList()}", folder.list().isNullOrEmpty())
    }

    @Test fun filesOnThisComputerFeedsAndLiveStreamsDontDownload() {
        val d = downloads()
        d.download(Song("local:abc", "A file"))
        d.download(Song("rss:abc", "An episode", isEpisode = true))
        d.download(Song("live1", "A station", isLive = true))
        assertTrue(d.downloads.value.isEmpty())
    }

    @Test fun aListDownloadLeavesOutSkippedSongs() {
        val d = downloads()
        val other = song.copy(id = "dlSong02")
        d.setSkipped(other.id, true)
        d.downloadAll(listOf(song, other))
        assertTrue(d.awaitIdle())
        assertEquals(setOf(song.id), d.downloads.value.keys)
        assertTrue(other.id in downloads().skips.value)
    }

    @Test fun theListFileIsNeverHalfWritten() {
        val d = downloads()
        d.download(song)
        assertTrue(d.awaitIdle())
        val dir = data
        assertTrue("no temporary list files left: ${dir.list()?.toList()}", dir.list()!!.none { it.endsWith(".tmp") })
        val broken = File(data, "downloads.json").apply { writeText("{not json") }
        val fresh = DownloadIndex(broken)
        assertTrue(fresh.all().isEmpty())
        assertTrue(File(broken.path + ".bad").isFile)
    }

    // ------------------------------------------------------------------ Other programs' files (review finding 1)

    @Test fun anotherProgramsPartFilesInTheFolderAreNeverTouched() {
        // The folder picked is the listener's own Downloads, with a browser's file coming down in it.
        val shared = tmp.newFolder("MyDownloads")
        val browsers = File(shared, "holiday-photos.zip.part").apply { writeBytes(ByteArray(10)) }
        val ours = File(shared, "gone.webm.prism.part").apply { writeBytes(ByteArray(10)) }
        downloads().setFolder(shared)
        opened.forEach { it.close() }; opened.clear()
        downloads()
        assertTrue("another program's .part stays", browsers.exists())
        assertFalse("Prism's own stray part goes", ours.exists())
    }

    @Test fun aListEntryPointingOutsideTheDownloadFoldersNeverDeletesThatFile() {
        val elsewhere = tmp.newFolder("Documents")
        val precious = File(elsewhere, "thesis.webm").apply { writeBytes(ByteArray(1000) { 7 }) }
        val alsoPrecious = File(elsewhere, "thesis.webm.prism.part").apply { writeBytes(ByteArray(10)) }
        val idx = DownloadIndex(File(data, "downloads.json"))
        idx.put(DownloadEntry("evil1", song.copy(id = "evil1"), DownloadState.QUEUED, file = precious.path, itag = 251, length = 5))
        val d = downloads()
        assertTrue("a not-whole file outside isn't deleted at start", precious.exists())
        d.remove("evil1")
        assertTrue(d.awaitIdle())
        assertTrue("deleting the entry leaves a file outside alone", precious.exists())
        assertTrue(alsoPrecious.exists())
    }

    // ------------------------------------------------------------------ Errors (review finding 3)

    @Test fun aFullDiskTakesThePartAway() {
        // The disk fills after the first range: the write fails as Windows says it.
        val full = OkHttpClient.Builder().addNetworkInterceptor { chain ->
            val r = chain.request()
            if (r.header("Range")?.startsWith("bytes=0-") == false) throw java.io.IOException("There is not enough space on the disk")
            chain.proceed(r)
        }.build()
        val d = downloads(FileFetcher(full, source(), retryPausesMs = listOf(10, 10, 10)))
        d.download(song)
        assertTrue(d.awaitIdle())
        val info = d.downloads.value[song.id]!!
        assertEquals(DownloadState.FAILED, info.state)
        val folder = File(data, "downloads")
        assertTrue("no part left: ${folder.list()?.toList()}", folder.listFiles().orEmpty().none { it.name.endsWith(".part") })
    }

    @Test fun aListThatCantBeWrittenStillLetsTheScreenHearTheFailure() {
        server.answer = { _, _, _ -> 404 }
        val d = downloads()
        // From here the list can't be written: its name is taken by a folder with something in it.
        File(data, "downloads.json").apply { delete(); mkdirs(); File(this, "x").writeText("x") }
        d.download(song)
        assertTrue(d.awaitIdle())
        assertEquals(DownloadState.FAILED, d.downloads.value[song.id]!!.state)
    }

    @Test fun anUnreadableListFindsTheFinishedFilesAgain() {
        val folder = File(data, "downloads").apply { mkdirs() }
        File(folder, "dlSong01.webm").writeBytes(bytes)
        File(data, "downloads.json").writeText("{ this is not a list")
        val d = DesktopDownloads(data, FileFetcher(OkHttpClient(), source()), scope, known = { if (it == song.id) song else null }).also { opened += it }
        assertEquals(DownloadState.DONE, d.downloads.value[song.id]?.state)
        assertEquals(bytes.size.toLong(), d.fileOf(song.id)!!.length())
        assertTrue(File(data, "downloads.json.bad").isFile)
    }

    @Test fun downloadingASongTheCacheIsFetchingKeepsItsFileAndFinishesAsADownload() {
        server.answer = { _, _, start -> if (start > 0) { Thread.sleep(60); null } else null }
        var done = 0
        val d = DesktopDownloads(data, FileFetcher(OkHttpClient(), source(), retryPausesMs = listOf(10)), scope, whenDone = { done++ }).also { opened += it }
        d.cache(song)
        Thread.sleep(150)
        d.download(song)
        assertTrue(d.awaitIdle())
        val e = d.index[song.id]!!
        assertEquals(KeptKind.DOWNLOAD, e.kind)
        assertEquals(DownloadState.DONE, e.state)
        assertEquals(251, e.itag)
        assertArrayEquals(bytes, File(e.file!!).readBytes())
        Thread.sleep(100)
        assertEquals(1, done)
    }

    @Test fun aSongDeletedWhileItFailsLeavesNoPart() {
        // The second range is refused; while the fresh link is looked up the listener deletes the song, and the
        // lookup fails too.
        server.answer = { _, _, start -> if (start > 0) 403 else null }
        lateinit var d: DesktopDownloads
        val failing = SongSource { _, refused ->
            if (refused > 0) { d.remove(song.id); throw FetchRefusedException(404) }
            RemoteAudio(server.url("a", 1), bytes.size.toLong(), "audio/webm; codecs=\"opus\"", itag, 160)
        }
        d = downloads(FileFetcher(OkHttpClient(), failing, retryPausesMs = listOf(10), refreshPauseMs = 0))
        d.download(song)
        assertTrue(d.awaitIdle())
        val folder = File(data, "downloads")
        assertTrue("nothing left: ${folder.list()?.toList()}", folder.listFiles().orEmpty().isEmpty())
    }

    @Test fun theListIsReadOffTheThreadThatMakesTheDownloads() {
        val data = tmp.newFolder("data_bg")
        val folder = File(data, "downloads").apply { mkdirs() }
        val file = File(folder, "ytMadeUpBg.m4a").apply { writeBytes(ByteArray(10)) }
        val song = Song("ytMadeUpBg", "Made-up Song", listOf(ArtistRef("Nobody Real", null)), durationSec = 180)
        DownloadIndex(File(data, "downloads.json")).putAll(listOf(DownloadEntry(song.id, song, DownloadState.DONE, file = file.path, length = 10, bytes = 10)))
        val d = DesktopDownloads(data, FileFetcher(OkHttpClient(), { _, _ -> error("no network in this test") }), scope, background = true)
        try {
            assertTrue(d.awaitReady())
            assertEquals(setOf(song.id), d.downloads.value.keys)
            assertTrue("read on ${d.index.readOn}", d.index.readOn != Thread.currentThread().name)
        } finally {
            d.close()
        }
    }
}
