package desktop.data.imports

import android.content.FilePrefs
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.imports.ImportSource
import desktop.data.DesktopDatabase
import desktop.data.imports.ImportFixtures.at
import desktop.replay.DatabaseReplay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/**
 * Last.fm's scrobbles brought in through the connected account (the phone's bringLastFm on this computer), and "Count
 * history from" (the phone's `count_<source>` switches) reaching Replay's numbers through the `counted_plays` view.
 */
class LastFmAndCountedTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private lateinit var prefsFile: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = at("2025-06-01T00:00:00Z")

    /** What Last.fm was asked: (page, per page, from). */
    private val asked = ArrayList<Triple<Int, Int, Long?>>()
    private var user: String? = "made_up_listener"

    /** Two scrobbles and what's playing now (not one), on one page. */
    private val page = """{"recenttracks":{"track":[
        {"artist":{"#text":"Mira Holt"},"name":"Glass Harbor","album":{"#text":"Weathervane"},"@attr":{"nowplaying":"true"}},
        {"artist":{"#text":"Mira Holt"},"name":"Glass Harbor","album":{"#text":"Weathervane"},"date":{"uts":"1740000000"}},
        {"artist":{"#text":"The Velvet Orchard"},"name":"Paper Lanterns","date":{"uts":"1739999700"}}],
        "@attr":{"page":"1","totalPages":"1","total":"2"}}}"""

    private fun imports(lastFm: Boolean = true) = DesktopImports(
        db, FilePrefs(prefsFile), ImportFixtures.search, scope, pause = {}, now = { now }, autoMatch = false,
        lastFm = if (lastFm) DesktopImports.LastFmAccount({ user }) { p, per, from -> asked += Triple(p, per, from); page } else null,
    ).also { it.lastFmPause = 0 }

    @Before fun open() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        prefsFile = File(tmp.root, "prefs/imports.json")
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    @Test fun lastFmIsLookedAtThenBroughtAndAgainOnlyWhatIsNew() = runBlocking {
        val i = imports()
        val look = i.previewLastFm()
        assertNull(look.error)
        val peek = look.peek!!
        assertEquals(2, peek.total)
        assertNull(peek.since)

        val stats = i.bringLastFm()!!
        assertEquals(2, stats.stored)
        assertEquals(2, db.read { it.imports().indexRows(ImportSource.LASTFM.key) }.size)
        assertNotNull(i.lastImports.value[ImportSource.LASTFM])
        // Everything was asked the first time (no "from")...
        assertTrue(asked.all { it.third == null })
        asked.clear()
        // ...and the next time only what came since the newest scrobble here, which isn't stored twice.
        val again = i.bringLastFm()!!
        assertEquals(1740000000L, asked.first().third)
        assertEquals(0, again.stored)
        assertEquals(2, db.read { it.imports().indexRows(ImportSource.LASTFM.key) }.size)
    }

    @Test fun cancellingLastFmMidImportLeavesItUnfinishedSoOlderPagesAreNotSkipped() = runBlocking {
        // Enough plays on page 1 (HistoryImporter.BATCH = 2,000) to flush a batch to SQLite before page 2 is cancelled.
        val page1Tracks = (0 until 2_000).joinToString(",") { idx ->
            """{"artist":{"#text":"Mira Holt"},"name":"Glass Harbor $idx","date":{"uts":"${1740000000L - idx * 200L}"}}"""
        }
        val page1 = """{"recenttracks":{"track":[$page1Tracks],"@attr":{"page":"1","totalPages":"2","total":"2001"}}}"""
        val page2 = """{"recenttracks":{"track":[
            {"artist":{"#text":"The Velvet Orchard"},"name":"Paper Lanterns","date":{"uts":"1739000000"}}],
            "@attr":{"page":"2","totalPages":"2","total":"2001"}}}"""
        var cancelOnPage2 = true
        val calls = ArrayList<Pair<Int, Long?>>()
        var job: kotlinx.coroutines.Job? = null
        val i = DesktopImports(
            db, FilePrefs(prefsFile), ImportFixtures.search, scope, pause = {}, now = { now }, autoMatch = false,
            lastFm = DesktopImports.LastFmAccount({ user }) { p, _, from ->
                calls += p to from
                if (p == 2 && cancelOnPage2) {
                    job?.cancel()
                    throw kotlinx.coroutines.CancellationException("cancelled")
                }
                if (p == 1) page1 else page2
            },
        ).also { it.lastFmPause = 1 }

        job = launch { i.bringLastFm() }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(db.read { it.imports().indexRows(ImportSource.LASTFM.key) }.isNotEmpty())

        // Next run must NOT pass from=1740000000 (which would permanently miss page 2's older scrobble).
        calls.clear()
        cancelOnPage2 = false
        val stats = i.bringLastFm()!!
        assertTrue("expected full re-read with from=null, got $calls", calls.all { it.second == null })
        assertTrue(stats.stored >= 1)
        assertEquals(2_001, db.read { it.imports().indexRows(ImportSource.LASTFM.key) }.size)
    }

    @Test fun withoutAConnectedAccountLastFmSaysSoAndBringsNothing() = runBlocking {
        user = null
        val i = imports()
        assertNull(i.previewLastFm().peek)
        assertNotNull(i.previewLastFm().error)
        assertNull(i.bringLastFm())
        assertTrue(asked.isEmpty())
        // A build without Prism's Last.fm key: not offered at all.
        assertNull(imports(lastFm = false).lastFm)
    }

    @Test fun countHistoryFromIsKeptUnderThePhonesKeysAndGoesWithTheSource() = runBlocking {
        val i = imports()
        assertTrue(i.counted.value.isEmpty())
        i.setCounted(ImportSource.SPOTIFY, true)
        assertEquals(setOf(ImportSource.SPOTIFY), i.counted.value)
        assertTrue(FilePrefs(prefsFile).getBoolean("count_spotify", false))
        // A new start reads it back.
        assertEquals(setOf(ImportSource.SPOTIFY), imports().counted.value)
        i.remove(ImportSource.SPOTIFY)
        assertTrue(i.counted.value.isEmpty())
        assertFalse(FilePrefs(prefsFile).getBoolean("count_spotify", false))
    }

    @Test fun replayCountsABroughtHistoryOnlyWhileItsSwitchIsOn() = runBlocking {
        // One play in Prism, and a Spotify download's plays (their lengths are real, so they count before matching).
        db.write { it.plays().insert(PlayEventEntity(songId = "s1", timestamp = at("2025-04-01T09:00:00Z"), playedMs = 180_000)) }
        val i = imports()
        val files = listOf(ImportFixtures.spotifyExtended(tmp.root))
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))!!
        val from = 0L
        val to = Long.MAX_VALUE / 2

        val prismOnly = DatabaseReplay(db) { i.counted.value }
        assertTrue(prismOnly.sources.isEmpty())
        assertEquals(1, prismOnly.count(from, to))

        i.setCounted(ImportSource.SPOTIFY, true)
        // The same Replay, asked again: the switch is read at each question.
        assertEquals(listOf(ImportSource.SPOTIFY), prismOnly.sources)
        val counted = prismOnly.count(from, to)
        // The download's four music plays (each over ten seconds; its podcast episode isn't music).
        assertEquals(1 + 4, counted)
        assertTrue(prismOnly.totalMs(from, to) > 180_000)
        // The listening clock's SQL runs on the view too.
        assertEquals(counted, prismOnly.byHour(from, to).sumOf { it.plays })
    }
}
