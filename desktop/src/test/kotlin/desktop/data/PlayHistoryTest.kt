package desktop.data

import com.prism.music.data.HistoryPause
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.BehaviorPrefs
import desktop.player.PlayerState
import desktop.player.RepeatMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Plays are kept as the phone keeps them (HistoryRules.kt, PlaybackService.flushPlayTime), from the player's state. */
class PlayHistoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val a = Song(id = "songA", title = "Made-up A", artists = listOf(ArtistRef("Band A", "UCa")), durationSec = 200)
    private val b = Song(id = "songB", title = "Made-up B", artists = listOf(ArtistRef("Band B", "UCb")), durationSec = 180)
    private val queue = listOf(a, b)

    private var clock = 0L
    private var wall = 1_700_000_000_000L
    private var prefs = BehaviorPrefs()
    private lateinit var file: File
    private lateinit var db: DesktopDatabase
    private lateinit var history: PlayHistory

    private fun open() {
        file = File(tmp.root, "prism.db")
        db = DesktopDatabase.open(file)
        history = PlayHistory(db, { prefs }, elapsedMs = { clock }, now = { wall })
    }

    @After fun closeAll() {
        if (::history.isInitialized) history.close()
        if (::db.isInitialized) db.close()
    }

    private fun state(index: Int, playing: Boolean = true, positionMs: Long = 0, buffering: Boolean = false, q: List<Song> = queue,
                      repeat: RepeatMode = RepeatMode.OFF, key: Long = 0, skipping: Boolean = false) =
        PlayerState(queue = q, index = index, playing = playing, buffering = buffering, positionMs = positionMs,
            durationMs = q.getOrNull(index)?.let { it.durationSec * 1000L } ?: 0, repeat = repeat, playKey = key, skipping = skipping)

    /** [ms] of listening go by. */
    private fun pass(ms: Long) { clock += ms; wall += ms }

    private fun plays() = runBlocking { db.db.plays().eventsSince(0) }.sortedBy { it.timestamp }

    @Test
    fun aSongHeardLongEnoughIsKeptWhenTheNextStarts() {
        open()
        history.onState(state(0))
        pass(15_000)
        history.onState(state(1))
        history.awaitWrites()
        val p = plays().single()
        assertEquals("songA", p.songId)
        assertEquals(15_000L, p.playedMs)
        assertEquals(wall, p.timestamp)
        assertEquals(null, p.source)
        assertEquals(false, p.excluded)
        // Its song row is there for History's join, and it was played.
        val row = runBlocking { db.db.songs().get("songA") }!!
        assertEquals("Band A", row.primaryArtist)
        assertTrue(row.lastPlayed > 0)
    }

    @Test
    fun aSkipUnderTheThresholdIsNotAPlay() {
        open()
        history.onState(state(0))
        pass(9_999)
        history.onState(state(1))
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
        // Recently played still knows it started, as on the phone.
        assertTrue(runBlocking { db.db.songs().get("songA") }!!.lastPlayed > 0)
    }

    @Test
    fun onlyTimeHeardCounts() {
        open()
        history.onState(state(0, playing = true, buffering = true))
        pass(20_000) // waiting for data
        history.onState(state(0, playing = true))
        pass(6_000)
        history.onState(state(0, playing = false, positionMs = 6_000))
        pass(60_000) // paused
        history.onState(state(0, playing = true, positionMs = 6_000))
        pass(5_000)
        history.onState(state(1))
        history.awaitWrites()
        assertEquals(11_000L, plays().single().playedMs)
    }

    @Test
    fun thePlayCountSettingAndPausingHistoryAreFollowed() {
        open()
        prefs = BehaviorPrefs(playCountSeconds = 30)
        history.onState(state(0)); pass(20_000); history.onState(state(1)) // under 30 s
        pass(31_000)
        prefs = BehaviorPrefs(historyPausedUntil = HistoryPause.FOREVER)
        history.onState(state(0)) // B heard 31 s, but history is paused now
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
        prefs = BehaviorPrefs(playCountSeconds = 0)
        pass(1)
        history.onState(state(1)) // A heard 1 ms counts with "any time"
        history.awaitWrites()
        assertEquals(listOf("songA"), plays().map { it.songId })
    }

    @Test
    fun theSongStillOnIsKeptAtClose() {
        open()
        history.onState(state(1))
        pass(42_000)
        history.close()
        assertEquals(listOf("songB" to 42_000L), plays().map { it.songId to it.playedMs })
    }

    @Test
    fun playsSurviveReopeningTheDatabase() {
        open()
        history.onState(state(0)); pass(30_000); history.onState(state(1)); pass(12_000)
        history.close()
        db.close()
        db = DesktopDatabase.open(file)
        history = PlayHistory(db, { prefs }, elapsedMs = { clock }, now = { wall })
        assertEquals(listOf("songA" to 30_000L, "songB" to 12_000L), plays().map { it.songId to it.playedMs })
        val historyRows = runBlocking { db.db.plays().historyFlow(10, 0).first() }
        assertEquals(listOf("Made-up B", "Made-up A"), historyRows.map { it.song.title })
    }

    /** Each time Repeat one comes round is a new listen (the player's play key), as on the phone. */
    @Test
    fun repeatOneCountsEachTimeRound() {
        open()
        history.onState(state(0, repeat = RepeatMode.ONE, key = 1))
        pass(199_000)
        history.onState(state(0, positionMs = 199_000, repeat = RepeatMode.ONE, key = 1))
        pass(1_000)
        history.onState(state(0, positionMs = 200, repeat = RepeatMode.ONE, key = 2)) // round again
        pass(50_000)
        history.onState(state(1, key = 3))
        history.awaitWrites()
        assertEquals(listOf(200_000L, 50_000L), plays().map { it.playedMs })
    }

    /**
     * States can be skipped (the flow keeps only the latest): a round of Repeat one is still seen when the state at the
     * song's end never arrives, because the key moved on.
     */
    @Test
    fun aRoundIsSeenEvenWhenItsEndWasNeverSeen() {
        open()
        history.onState(state(0, positionMs = 120_000, repeat = RepeatMode.ONE, key = 1))
        pass(80_000)
        history.onState(state(0, positionMs = 60_000, repeat = RepeatMode.ONE, key = 2))
        pass(10_000)
        history.close()
        assertEquals(listOf(80_000L, 10_000L), plays().map { it.playedMs })
    }

    /** The same song picked again (a new key) is a new play; the same key is the same listen, whatever the position does. */
    @Test
    fun thePlayKeyDecidesWhatIsANewListen() {
        open()
        history.onState(state(0, key = 5)); pass(12_000)
        history.onState(state(0, positionMs = 199_000, key = 5)); pass(500)
        history.onState(state(0, positionMs = 0, key = 5)); pass(12_000) // Previous back to the start: the same listen
        history.onState(state(0, positionMs = 0, key = 6)); pass(11_000)  // picked again
        history.close()
        assertEquals(listOf(24_500L, 11_000L), plays().map { it.playedMs })
    }

    /** A song that won't play, waiting to be skipped, isn't heard. */
    @Test
    fun aFailedSongWaitingToBeSkippedIsNotHeard() {
        open()
        history.onState(state(0, key = 1)); pass(8_000)
        history.onState(state(0, positionMs = 8_000, key = 1, skipping = true)); pass(5_000)
        history.onState(state(1, key = 2))
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
    }

    /** A play is one transaction: its song row and its play both, or (if anything fails) neither. */
    @Test
    fun eachWriteIsOneTransaction() {
        open()
        try {
            db.write { d ->
                d.songs().upsert(com.prism.music.data.db.SongEntity("half", "Made-up half", "X", null, null, null, 10, null))
                error("the disk went away")
            }
        } catch (_: IllegalStateException) {
        }
        assertEquals(null, runBlocking { db.db.songs().get("half") })
    }

    /** Writes during a phone library's swap wait for it and land in the new database: none is dropped. */
    @Test
    fun aPlayDuringASwapWaitsAndLandsInTheNewDatabase() {
        open()
        val prepared = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val swapping = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        db.onStep = { if (it == ReplaceStep.KEPT) { swapping.countDown(); release.await() } }
        val swap = Thread { db.replaceWith(prepared, File(tmp.root, "kept")) }.apply { start() }
        swapping.await()
        history.onState(state(0)); pass(15_000); history.onState(state(1))
        Thread.sleep(300) // the play is waiting on the swap
        release.countDown()
        swap.join(20_000)
        history.awaitWrites()
        assertEquals(listOf("base", "songA"), plays().map { it.songId })
    }

    /** Taking a song out before the one playing moves it up the queue; it's still the same listen. */
    @Test
    fun theQueueChangingAroundTheSongIsNotANewPlay() {
        open()
        val c = Song(id = "songC", title = "Made-up C", artists = emptyList(), durationSec = 100)
        history.onState(state(1, q = listOf(c, a, b)))
        pass(20_000)
        history.onState(state(0, positionMs = 20_000, q = listOf(a, b)))
        pass(20_000)
        history.onState(state(1, q = listOf(a, b)))
        history.awaitWrites()
        assertEquals(listOf("songA" to 40_000L), plays().map { it.songId to it.playedMs })
    }

    /** Scrubbing back to the start from near the end is the same listen, as on the phone (only a new song starts a play). */
    @Test
    fun scrubbingBackFromTheEndIsNotANewPlay() {
        open()
        history.onState(state(0)); pass(15_000)
        history.onState(state(0, positionMs = 198_500)); pass(1_000)
        history.onState(state(0, positionMs = 1_000)); pass(5_000)
        history.onState(state(1))
        history.awaitWrites()
        assertEquals(listOf("songA" to 21_000L), plays().map { it.songId to it.playedMs })
    }

    /** A song of three seconds or less is one play, not one for every state the player sends. */
    @Test
    fun aVeryShortSongIsOnePlay() {
        open()
        prefs = BehaviorPrefs(playCountSeconds = 0)
        val tiny = Song(id = "tiny", title = "Made-up jingle", artists = emptyList(), durationSec = 3)
        val q = listOf(tiny, a)
        for (pos in 0L until 3_000L step 200) { history.onState(state(0, positionMs = pos, q = q)); pass(200) }
        history.onState(state(1, q = q))
        history.awaitWrites()
        assertEquals(listOf("tiny" to 3_000L), plays().map { it.songId to it.playedMs })
    }

    @Test
    fun podcastEpisodesAreNeverCounted() {
        open()
        val ep = Song(id = "ep1", title = "Made-up episode", artists = emptyList(), durationSec = 3000, isEpisode = true)
        history.onState(state(0, q = listOf(ep, a)))
        pass(600_000)
        history.onState(state(1, q = listOf(ep, a)))
        history.awaitWrites()
        assertEquals(emptyList<Any>(), plays())
    }
}
