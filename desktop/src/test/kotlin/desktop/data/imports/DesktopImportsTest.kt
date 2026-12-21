package desktop.data.imports

import android.content.FilePrefs
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.imports.FileKind
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.imports.MatchStatus
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.data.imports.ImportFixtures.at
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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

/** Bring your history on this computer's database: storing, repeat imports, Prism's own plays, matching, removing. */
class DesktopImportsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private lateinit var prefsFile: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var search: suspend (String) -> List<Song> = ImportFixtures.search
    private var now = at("2025-06-01T00:00:00Z")

    /** Matching runs when the test says ([autoMatch] off), except where the test is about it starting by itself. */
    private fun imports(autoMatch: Boolean = false) =
        DesktopImports(db, FilePrefs(prefsFile), { q -> search(q) }, scope, pause = {}, now = { now }, autoMatch = autoMatch)

    @Before fun open() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        prefsFile = File(tmp.root, "prefs/imports.json")
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun plays(origin: String) = db.read { it.imports().indexRows(origin) }
    private fun status(key: String) = db.read { it.imports().match(key) }?.let { MatchStatus.of(it.status) }
    private fun key(title: String, artist: String) = com.prism.music.data.imports.ImportKeys.songKey(title, artist)

    @Test fun aSpotifyDownloadIsCountedThenBroughtOnce() = runBlocking {
        val i = imports()
        val files = listOf(ImportFixtures.spotifyExtended(tmp.root))
        val p = i.preview(ImportSource.SPOTIFY, files)
        assertEquals(4, p.plays)
        assertEquals(2, p.songs)
        assertEquals(at("2025-03-01T10:03:20Z"), p.firstAt)
        assertEquals(setOf(FileKind.SPOTIFY_EXTENDED), p.kinds)
        assertFalse(p.isRepeat)

        val stats = i.bring(ImportSource.SPOTIFY, files, p)!!
        assertEquals(4, stats.stored)
        assertEquals(2, stats.newSongs)
        assertEquals(4, plays("spotify").size)
        // Both songs wait for matching, with what the download says of their length.
        val paper = db.read { it.imports().match(key("Paper Lanterns", "The Velvet Orchard")) }!!
        assertEquals(MatchStatus.PENDING.name, paper.status)
        assertEquals(200_000L, paper.durationMs)
        // The import is remembered under the phone's keys; the first one turns "shape your mixes" on.
        val prefs = FilePrefs(prefsFile)
        assertEquals(now.toString(), prefs.getString("last_import_spotify", null))
        assertTrue(prefs.getBoolean("teach", false))
        assertEquals(now, i.lastImports.value[ImportSource.SPOTIFY])

        // The same download again: nothing new in it, and nothing stored twice.
        val again = imports().preview(ImportSource.SPOTIFY, files)
        assertTrue(again.isRepeat)
        assertEquals(0, again.newPlays)
        val twice = imports().bring(ImportSource.SPOTIFY, files, again)!!
        assertEquals(0, twice.stored)
        assertEquals(4, twice.alreadyThere)
        assertEquals(4, plays("spotify").size)
    }

    @Test fun theExtendedHistoryTakesTheAccountDatasPlaceForTheSamePlay() = runBlocking {
        val i = imports()
        val account = listOf(ImportFixtures.spotifyAccountTwin(tmp.root))
        i.bring(ImportSource.SPOTIFY, account, i.preview(ImportSource.SPOTIFY, account))
        val before = plays("spotify").single()
        assertTrue(before.plain)

        val extended = listOf(ImportFixtures.spotifyExtended(tmp.root))
        val p = i.preview(ImportSource.SPOTIFY, extended)
        // The account data's play (to the minute) is the extended one's first: it isn't new.
        assertEquals(3, p.newPlays)
        val stats = i.bring(ImportSource.SPOTIFY, extended, p)!!
        assertEquals(1, stats.upgraded)
        assertEquals(3, stats.stored)
        val rows = plays("spotify")
        assertEquals(4, rows.size)
        // The same row, now with the extended play's time to the second and its Spotify id.
        val upgraded = rows.single { it.id == before.id }
        assertEquals(at("2025-03-01T10:03:20Z"), upgraded.timestamp)
        assertFalse(upgraded.plain)
    }

    @Test fun aTakeoutPlayThatWasPrismsOwnIsLeftOut() = runBlocking {
        // Prism played "Slow River" itself (and reported it to YouTube's history): it ended three minutes in.
        db.write {
            it.songs().upsert(ImportFixtures.song("madeUpId004", "Slow River", "Lumen Fields", 180).toEntity())
            it.plays().insert(PlayEventEntity(songId = "madeUpId004", timestamp = at("2025-04-02T12:03:00Z"), playedMs = 180_000))
        }
        val i = imports()
        val files = listOf(ImportFixtures.takeout(tmp.root))
        val p = i.preview(ImportSource.TAKEOUT, files)
        assertEquals(2, p.plays)
        assertEquals(1, p.newPlays)
        assertEquals(4, p.entries)
        val stats = i.bring(ImportSource.TAKEOUT, files, p)!!
        assertEquals(1, stats.prismsOwn)
        assertEquals(1, stats.stored)
        assertEquals(listOf(key("Lantern Song", "Lumen Fields")), plays("takeout").map { it.songKey })
    }

    @Test fun matchingFindsSureSongsAndLeavesTheRestForALook() = runBlocking {
        val i = imports()
        val files = listOf(ImportFixtures.spotifyExtended(tmp.root))
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))
        // The account data brought on its own afterwards (beside an extended history it would be passed over).
        val account = listOf(ImportFixtures.spotifyAccount(tmp.root))
        i.bring(ImportSource.SPOTIFY, account, i.preview(ImportSource.SPOTIFY, account))
        assertTrue(i.matchSome(Long.MAX_VALUE) { false })

        val paper = key("Paper Lanterns", "The Velvet Orchard")
        val copper = key("Copper Rain", "Mira Holt")
        val glass = key("Glass Harbor", "Mira Holt")
        assertEquals(MatchStatus.SURE, status(paper))
        assertEquals(MatchStatus.REVIEW, status(copper))
        // Not found: tried again in a week.
        assertEquals(MatchStatus.NONE, status(glass))
        // A sure song's plays count as it at once, and the song is known here.
        assertEquals("ytPaper0001", db.read { it.imports().match(paper) }!!.matchedId)
        assertEquals(2, db.read { it.imports().summaries() }.single().matched)
        assertNotNull(db.read { it.songs().get("ytPaper0001") })
        assertEquals(1, i.review.first().size)
        assertEquals(1, i.reviewWithCandidates.first())
        val candidates = i.candidatesFor(copper)
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.all { it.id.startsWith("ytCopper") })

        // The listener picks one: it's the song now.
        i.fix(copper, candidates.last())
        assertEquals(MatchStatus.FIXED, status(copper))
        assertEquals(candidates.last().id, db.read { it.imports().match(copper) }!!.matchedId)
        assertEquals(0, i.review.first().size)

        // A week on, the song not found is looked for again (and still isn't there).
        now += DesktopImports.WEEK_MS + 1
        var asked = 0
        search = { q -> asked++; ImportFixtures.search(q) }
        assertTrue(i.matchSome(Long.MAX_VALUE) { false })
        assertTrue(asked > 0)
        assertEquals(MatchStatus.NONE, status(glass))
    }

    @Test fun takeTheBestForAllPicksEachFirstCandidate() = runBlocking {
        val i = imports()
        val files = listOf(ImportFixtures.spotifyExtended(tmp.root))
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))
        i.matchSome(Long.MAX_VALUE) { false }
        val copper = key("Copper Rain", "Mira Holt")
        val best = i.candidatesFor(copper).first()
        assertEquals(1, i.takeBestForAll())
        assertEquals(MatchStatus.FIXED, status(copper))
        assertEquals(best.id, db.read { it.imports().match(copper) }!!.matchedId)
    }

    @Test fun aPickInNeedsALookDoesntWaitForMatchingToFinish() = runBlocking {
        val i = imports()
        val files = listOf(ImportFixtures.spotifyExtended(tmp.root))
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))
        i.matchSome(Long.MAX_VALUE) { false }
        val account = listOf(ImportFixtures.spotifyAccount(tmp.root))
        i.bring(ImportSource.SPOTIFY, account, i.preview(ImportSource.SPOTIFY, account))
        // A matching run that hangs on its search (a slow network) while the listener picks.
        val stuck = kotlinx.coroutines.CompletableDeferred<Unit>()
        search = { stuck.await(); emptyList() }
        val run = scope.launch { i.matchSome(Long.MAX_VALUE) { false } }
        while (i.matching.value == null) kotlinx.coroutines.delay(10)
        val copper = key("Copper Rain", "Mira Holt")
        kotlinx.coroutines.withTimeout(10_000) { i.fix(copper, i.candidatesFor(copper).first()) }
        assertEquals(MatchStatus.FIXED, status(copper))
        stuck.complete(Unit)
        run.join()
    }

    @Test fun whenYouTubeDoesntAnswerMatchingStopsAndKeepsTheSongsWaiting() = runBlocking {
        search = { throw java.io.IOException("offline") }
        val i = imports()
        val files = listOf(ImportFixtures.spotifyExtended(tmp.root), ImportFixtures.spotifyAccount(tmp.root))
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))
        assertFalse(i.matchSome(Long.MAX_VALUE) { false })
        assertEquals(MatchStatus.PENDING, status(key("Paper Lanterns", "The Velvet Orchard")))
        assertNull(i.matching.value)
    }

    @Test fun removingASourceTakesItsPlaysAndKeepsTheListenersPicks() = runBlocking {
        val i = imports()
        val spotify = listOf(ImportFixtures.spotifyExtended(tmp.root))
        i.bring(ImportSource.SPOTIFY, spotify, i.preview(ImportSource.SPOTIFY, spotify))
        val takeout = listOf(ImportFixtures.takeout(tmp.root))
        i.bring(ImportSource.TAKEOUT, takeout, i.preview(ImportSource.TAKEOUT, takeout))
        i.matchSome(Long.MAX_VALUE) { false }
        val copper = key("Copper Rain", "Mira Holt")
        i.fix(copper, i.candidatesFor(copper)[0])

        FilePrefs(prefsFile).edit().putBoolean("count_spotify", true).apply()
        i.remove(ImportSource.SPOTIFY)
        assertTrue(plays("spotify").isEmpty())
        // Takeout's plays stay; Spotify's songs go, but the one the listener picked stays for a later import.
        assertEquals(2, plays("takeout").size)
        assertNull(status(key("Paper Lanterns", "The Velvet Orchard")))
        assertEquals(MatchStatus.FIXED, status(copper))
        assertEquals(MatchStatus.SURE, status(key("Lantern Song", "Lumen Fields")))
        val prefs = FilePrefs(prefsFile)
        assertNull(prefs.getString("last_import_spotify", null))
        assertNull(prefs.getString("count_spotify", null))
        assertNull(i.lastImports.value[ImportSource.SPOTIFY])
        assertNotNull(i.lastImports.value[ImportSource.TAKEOUT])
    }

    @Test fun matchingStartsByItselfAfterAnImport() = runBlocking {
        val i = imports(autoMatch = true)
        val files = listOf(ImportFixtures.takeout(tmp.root))
        i.bring(ImportSource.TAKEOUT, files, i.preview(ImportSource.TAKEOUT, files))
        // The background job: Takeout names each video, so both are sure.
        val deadline = System.currentTimeMillis() + 20_000
        while (status(key("Slow River", "Lumen Fields")) != MatchStatus.SURE && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals(MatchStatus.SURE, status(key("Lantern Song", "Lumen Fields")))
        assertEquals(MatchStatus.SURE, status(key("Slow River", "Lumen Fields")))
        assertEquals(2, db.read { it.imports().summaries() }.single().matched)
    }
}
