package desktop.library

import com.prism.music.data.SmartField
import com.prism.music.data.SmartMatch
import com.prism.music.data.SmartRule
import com.prism.music.data.SmartRules
import com.prism.music.data.SmartSort
import com.prism.music.data.TagStore
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongTraitsEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.openHelper
import com.prism.music.data.runInTransaction
import desktop.data.DesktopDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Smart playlists and tags (B11): the phone's rules and tag store, run on the desktop's database. */
class OwnLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: DesktopDatabase
    private lateinit var own: OwnLibrary
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun song(id: String, artist: String = "Made-up Band", liked: Boolean = false) =
        Song(id = id, title = "Made-up $id", artists = listOf(ArtistRef(artist, null)), durationSec = 200)

    @Before fun open() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        own = OwnLibrary(tmp.root, db)
    }

    @After fun close() = db.close()

    private fun put(s: Song, liked: Boolean = false, plays: List<Long> = emptyList(), bpm: Double? = null, camelot: String? = null, energy: Float? = null) = runBlocking {
        db.write { r ->
            r.songs().upsert(s.toEntity().copy(liked = liked, likedAt = if (liked) now - 10 * day else 0))
            plays.forEach { r.plays().insert(PlayEventEntity(songId = s.id, timestamp = it, playedMs = 60_000)) }
            if (bpm != null || camelot != null || energy != null) r.traits().put(SongTraitsEntity(s.id, bpm, true, null, camelot, null, energy, true, now))
        }
    }

    private fun ids(rules: SmartRules) = runBlocking { own.run(rules, now).songs.map { it.id } }

    @Test fun tempoKeyAndEnergyRulesReadTheStoredMeasurements() {
        put(song("fast"), liked = true, plays = listOf(now - day), bpm = 128.0, camelot = "8A", energy = 0.8f)
        put(song("slow"), liked = true, plays = listOf(now - day), bpm = 90.0, camelot = "5B", energy = 0.2f)
        put(song("unmeasured"), liked = true, plays = listOf(now - day))

        assertEquals(listOf("fast"), ids(SmartRules(listOf(SmartRule(SmartField.BPM, min = 120.0)))))
        assertEquals(listOf("slow"), ids(SmartRules(listOf(SmartRule(SmartField.KEY, text = "5b")))))
        // Goes with 9A: 8A is one step round the wheel.
        assertEquals(listOf("fast"), ids(SmartRules(listOf(SmartRule(SmartField.GOES_WITH, text = "9A")))))
        assertEquals(listOf("slow"), ids(SmartRules(listOf(SmartRule(SmartField.ENERGY, max = 0.5)))))
        // How many of the listener's songs the Sound rules can't see yet.
        assertEquals(1, runBlocking { own.run(SmartRules(listOf(SmartRule(SmartField.BPM, min = 1.0))), now).unmeasured })
        assertEquals(0, runBlocking { own.run(SmartRules(listOf(SmartRule(SmartField.LIKED))), now).unmeasured })
    }

    @Test fun libraryAndListeningRulesFollowThePhone() {
        put(song("liked-often", artist = "Made-up Duo"), liked = true, plays = listOf(now - day, now - 2 * day, now - 3 * day))
        put(song("played-long-ago"), plays = listOf(now - 200 * day, now - 201 * day, now - 202 * day))
        put(song("liked-never-played"), liked = true)

        assertEquals(setOf("liked-often", "liked-never-played"), ids(SmartRules(listOf(SmartRule(SmartField.LIKED)))).toSet())
        assertEquals(listOf("liked-never-played"), ids(SmartRules(listOf(SmartRule(SmartField.NEVER_PLAYED)))))
        assertEquals(listOf("liked-often"), ids(SmartRules(listOf(SmartRule(SmartField.ARTIST, text = "duo")))))
        // The phone's "Not played in a while": played 3+ times, not in the last 90 days.
        val notLately = SmartRules(listOf(SmartRule(SmartField.LAST_PLAYED, not = true, min = 90.0), SmartRule(SmartField.PLAYS, min = 3.0)))
        assertEquals(listOf("played-long-ago"), ids(notLately))
        // Any of: the union; sorted by most played; cut to the limit.
        val any = SmartRules(listOf(SmartRule(SmartField.NEVER_PLAYED), SmartRule(SmartField.PLAYS, min = 3.0)), SmartMatch.ANY, SmartSort.MOST_PLAYED, limit = 2)
        assertEquals(2, ids(any).size)
        // Downloads and the phone's own files aren't on the desktop: those rules find nothing (and "isn't" finds all).
        assertEquals(emptyList<String>(), ids(SmartRules(listOf(SmartRule(SmartField.DOWNLOADED)))))
        assertEquals(3, ids(SmartRules(listOf(SmartRule(SmartField.ON_PHONE, not = true)))).size)
    }

    @Test fun tagsAreThePhonesAndSmartRulesFindThem() = runBlocking {
        val a = song("a"); val b = song("b")
        assertEquals(2, own.tag("  rainy   day ", listOf(a, b)))
        // The name a tag goes under: an existing one that differs only in case.
        assertEquals(0, own.tag("RAINY DAY", listOf(a)))
        val summaries = own.tags.first()
        assertEquals(listOf("rainy day"), summaries.map { it.tag })
        assertEquals(2, summaries.single().songs)
        assertEquals(setOf("a", "b"), own.tagSongs("rainy day").first().map { it.id }.toSet())
        assertEquals(listOf("rainy day"), own.tagsOf("a").first())
        assertEquals(mapOf("rainy day" to 1), own.holds(listOf("a")))
        // Tagged songs count as the listener's: a Tag rule finds them though they were never played or liked.
        assertEquals(setOf("a", "b"), ids(SmartRules(listOf(SmartRule(SmartField.TAG, text = "Rainy Day")))).toSet())

        assertEquals("gym", own.renameTag("rainy day", "gym"))
        assertEquals(listOf("gym"), own.tags.first().map { it.tag })
        assertEquals(1, own.untag("gym", listOf("a")))
        own.deleteTag("gym")
        assertTrue(own.tags.first().isEmpty())
    }

    @Test fun podcastEpisodesFromFeedsAreNeverTagged() = runBlocking {
        val episode = Song(id = Song.RSS_PREFIX + "abc:def", title = "Made-up episode", isEpisode = true)
        assertEquals(0, own.tag("later", listOf(episode)))
    }

    @Test fun aSmartPlaylistIsKeptInThePhonesFileAndRemembersWhatItFound() = runBlocking {
        put(song("x"), liked = true)
        val rules = SmartRules(listOf(SmartRule(SmartField.LIKED)))
        val id = own.createSmart("  ", rules)
        assertTrue(id.startsWith("prism:"))
        assertEquals(listOf("x"), own.open(id, now)!!.songs.map { it.id })
        // Kept for what plays it unopened, in the phone's file and format.
        assertEquals(listOf("x"), own.playlists.list(id)!!.songs.map { it.id })
        assertTrue(File(tmp.root, "library/prism.json").readText().contains("\"smart\""))
        // Another run over the same folder reads it back.
        val again = OwnLibrary(tmp.root, db)
        assertEquals(rules, again.playlists.list(id)!!.smart)
        own.delete(id)
        assertNull(own.open(id, now))
    }

    @Test fun traitsOfASongAreThereForGoesWithWhatsPlaying() = runBlocking {
        put(song("m"), bpm = 100.0, camelot = "3A")
        assertEquals("3A", own.traits("m")!!.camelot)
        assertNull(own.traits("nothing"))
    }

    @Test fun withoutADatabaseNothingIsFoundAndNothingBreaks() = runBlocking {
        val none = OwnLibrary.none(tmp.newFolder("none"))
        assertEquals(0, none.run(SmartRules(listOf(SmartRule(SmartField.LIKED)))).songs.size)
        assertEquals(0, none.tag("x", listOf(song("q"))))
        assertTrue(none.tags.first().isEmpty())
    }

    /** The stand-ins under the phone's raw SQL: a temporary table made in a transaction is seen by its queries. */
    @Test fun rawSqlRunsInOneTransactionOnOneConnection() {
        val r = db.db
        val n = r.runInTransaction {
            val sql = r.openHelper.writableDatabase
            sql.execSQL("CREATE TEMP TABLE IF NOT EXISTS t_check (id TEXT PRIMARY KEY, n INTEGER)")
            sql.execSQL("DELETE FROM t_check")
            sql.execSQL("INSERT INTO t_check (id, n) VALUES (?, ?), (?, ?)", arrayOf<Any>("a", 1, "b", 2L))
            sql.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT SUM(n) AS s, MAX(id) AS m FROM t_check WHERE n >= ?", arrayOf(1))).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("b", c.getString(c.getColumnIndexOrThrow("m")))
                c.getInt(0)
            }
        }
        assertEquals(3, n)
        // A failing block writes nothing.
        runCatching { r.runInTransaction { r.openHelper.writableDatabase.execSQL("CREATE TABLE t_gone (x)"); error("stop") } }
        val tables = r.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE name = 't_gone'").use { it.count }
        assertEquals(0, tables)
    }

    /** The phone's TagStore.readFrom: tags read straight from a database file nothing has open (a restore). */
    @Test fun tagsReadFromAClosedDatabaseFile() {
        runBlocking { own.tag("road trip", listOf(song("r"))) }
        db.close()
        val read = TagStore.readFrom(File(tmp.root, "prism.db"))!!
        assertEquals(listOf("road trip"), read.tags.map { it.tag })
        assertEquals("r", read.tags.single().songs.single().song.id)
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
    }
}
