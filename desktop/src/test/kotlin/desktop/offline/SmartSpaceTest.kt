package desktop.offline

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.RangeServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/**
 * B23: the song cache's eviction order and limit (the phone's SmartCacheEvictor), Smart Downloads' plan (the phone's
 * worker rules) and Load ahead against a local server. No network; made-up songs only.
 */
class SmartSpaceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val MB = 1_048_576L
    private val day = 86_400_000L

    private fun song(id: String, sec: Int = 200) = Song(id, "Made-up $id", listOf(ArtistRef("Nobody Real", null)), durationSec = sec)

    // ------------------------------------------------------------------ The cache's space

    @Test fun theLimitIsWhatThePicksLeaveButNeverUnderTheFloor() {
        val gb = 1L shl 30
        assertEquals(3 * gb, CacheRoom.limit(3 * gb, 5 * gb))
        // Picks filled almost everything: the floor (256 MB) still holds songs loaded ahead.
        assertEquals(256 * MB, CacheRoom.limit(10 * MB, 5 * gb))
        // A 512 MB space: the floor shrinks to its quarter so picks and cache keep within it.
        assertEquals(128 * MB, CacheRoom.limit(0, 512 * MB))
    }

    @Test fun theLongestUnplayedGoesFirstAndLikedSongsAreHeldThirtyDaysLonger() {
        val now = 100 * day
        val items = listOf(
            CacheRoom.Item("old", 100 * MB, now - 40 * day),
            CacheRoom.Item("likedOld", 100 * MB, now - 20 * day),
            CacheRoom.Item("mid", 100 * MB, now - 10 * day),
            CacheRoom.Item("new", 100 * MB, now - 1 * day),
        )
        // 400 MB held in a 256 MB room: two go. "likedOld" counts as played 10 days from now, so "mid" goes before it.
        val out = CacheRoom.toEvict(items, left = 0, total = 5L shl 30, liked = { it == "likedOld" })
        assertEquals(listOf("old", "mid"), out)
        // Without the like, it's plain least recently played.
        assertEquals(listOf("old", "likedOld"), CacheRoom.toEvict(items, 0, 5L shl 30, { false }))
    }

    @Test fun songsPlayingOrLoadingAheadAreNeverTakenOut() {
        val items = listOf(CacheRoom.Item("a", 200 * MB, 1), CacheRoom.Item("b", 200 * MB, 2), CacheRoom.Item("c", 200 * MB, 3))
        assertEquals(listOf("b", "c"), CacheRoom.toEvict(items, 0, 5L shl 30, { false }, keep = setOf("a")))
        assertEquals(emptyList<String>(), CacheRoom.toEvict(items, 1L shl 30, 5L shl 30, { false }))
    }

    // ------------------------------------------------------------------ Smart Downloads' plan

    @Test fun theBudgetIsThreeQuartersOfTheSpaceAndNeverMoreThanIsFree() {
        assertEquals((4 * 0.75 * (1L shl 30)).toLong(), SmartPlan.budget(4f, free = 100L shl 30, smartBytes = 0))
        assertEquals(500 * MB + 100 * MB, SmartPlan.budget(4f, free = 500 * MB, smartBytes = 100 * MB))
        assertEquals(0, SmartPlan.budget(4f, free = -5 * MB, smartBytes = 0))
        assertEquals(150 * MB, SmartPlan.slice(100 * MB))
        assertEquals(1_536 * MB, SmartPlan.slice(50L shl 30))
    }

    @Test fun aRunAddsTheBestFirstUpToASliceAndRotatesOutWhatFellAway() {
        val ranked = (1..100).map { song("s$it") }
        val states = mapOf("s1" to DownloadState.DONE, "gone1" to DownloadState.DONE, "gone2" to DownloadState.QUEUED, "s3" to DownloadState.QUEUED)
        val plan = SmartPlan.plan(
            ranked, sizeOf = { 10 * MB }, budget = 400 * MB, stateOf = { states[it] },
            smartIds = setOf("s1", "s3", "gone1", "gone2"), disliked = emptySet(), canAdd = true,
        )
        // 400 MB holds the 40 best; a slice (150 MB floor) adds 15 of those it doesn't have, best first.
        assertEquals(40, plan.target.size)
        assertEquals((2..16).map { "s$it" }, plan.toAdd.map { it.id })
        // A finished pick out of the target rotates out; a queued one out of it is cancelled; s3 was added again.
        assertEquals(setOf("gone1", "gone2"), plan.toRemove.toSet())
    }

    @Test fun withoutASliceDueNothingIsAddedAndQueuedPicksStay() {
        val ranked = (1..10).map { song("s$it") }
        val plan = SmartPlan.plan(ranked, { 10 * MB }, 400 * MB, { if (it == "s2") DownloadState.QUEUED else null }, setOf("s2"), emptySet(), canAdd = false)
        assertTrue(plan.toAdd.isEmpty())
        assertTrue(plan.toRemove.isEmpty())
    }

    @Test fun dislikedPicksGoAndAtMost25RotateOutARun() {
        val done = (1..40).map { "old$it" }.toSet()
        val plan = SmartPlan.plan(emptyList(), { MB }, 400 * MB, { if (it in done) DownloadState.DONE else null }, done + "bad", setOf("bad"), true)
        assertEquals(26, plan.toRemove.size)
        assertTrue("bad" in plan.toRemove)
    }

    @Test fun theLikelihoodPrefersSongsFinishedOftenAndLiked() {
        val now = System.currentTimeMillis()
        val a = song("a"); val b = song("b"); val c = song("c")
        fun play(id: String, ms: Long, ago: Long) = com.prism.music.data.db.PlayEventEntity(songId = id, timestamp = now - ago, playedMs = ms)
        val events = (1..6).map { play("a", 200_000, it * day) } + (1..6).map { play("b", 10_000, it * day) }
        val model = PlayLikelihood(events, mapOf("a" to a, "b" to b, "c" to c), liked = setOf("c"), now = now)
        assertTrue(model.score(a) > model.score(b))
        assertTrue(model.score(c) > PlayLikelihood(emptyList(), emptyMap(), emptySet(), now).score(c))
    }

    // ------------------------------------------------------------------ Load ahead

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var server: RangeServer
    private lateinit var bytes: ByteArray
    private var downloads: DesktopDownloads? = null

    @Before fun setUp() {
        bytes = Random(3).nextBytes(400_000)
        server = RangeServer(mapOf("a" to tmp.newFile("served.webm").apply { writeBytes(bytes) }))
    }

    @After fun tearDown() {
        downloads?.close()
        server.close()
        scope.cancel()
    }

    private fun store(): DesktopDownloads {
        val source = SongSource { _, _ -> RemoteAudio(server.url("a", 1), bytes.size.toLong(), "audio/webm", 251, 160) }
        return DesktopDownloads(tmp.newFolder("data"), FileFetcher(OkHttpClient(), source, retryPausesMs = listOf(10)), scope).also { downloads = it }
    }

    @Test fun theNextSongsComeIntoTheCacheAndPlayFromIt() {
        val d = store()
        var ahead = 3
        val cache = SongCache(d, { ahead }, { 5L shl 30 }, { emptySet() }, { true })
        val queue = (1..6).map { song("q$it") }
        cache.follow(queue[0], queue.drop(1))
        assertTrue(d.awaitIdle())
        assertEquals(setOf("q2", "q3", "q4"), d.cached.value)
        assertTrue(d.hasFile("q2"))
        // Cached songs aren't downloads: the Downloads page doesn't list them.
        assertTrue(d.downloads.value.isEmpty())
        // Nothing is loaded ahead with "the next song's start" picked.
        ahead = 0
        cache.follow(queue[4], queue.drop(5))
        assertTrue(d.awaitIdle())
        assertFalse(d.hasFile("q6"))
    }

    @Test fun theCacheKeepsToItsSpaceDroppingTheLeastRecentlyPlayed() {
        val d = store()
        // A 512 KB space with no picks: the room is 512 KB, and each made-up song is 400 KB.
        val cache = SongCache(d, { 2 }, { 512 * 1024L }, { emptySet() }, { true })
        val q = (1..4).map { song("c$it") }
        cache.follow(q[0], q.drop(1))
        assertTrue(d.awaitIdle())
        cache.trim()
        // c2 and c3 are coming up, so both stay even over the room.
        assertEquals(setOf("c2", "c3"), d.cached.value)
        // Nothing comes up now: the cache is brought within its room, the one loaded first going first.
        cache.follow(q[3], emptyList())
        assertTrue(d.awaitIdle())
        assertEquals(setOf("c3"), d.cached.value)
    }

    @Test fun aSongInTheCacheBecomesADownloadWithoutAnotherFetch() {
        val d = store()
        val cache = SongCache(d, { 1 }, { 5L shl 30 }, { emptySet() }, { true })
        cache.follow(song("x1"), listOf(song("x2")))
        assertTrue(d.awaitIdle())
        val before = server.requests.size
        d.download(song("x2"))
        assertTrue(d.awaitIdle())
        assertEquals(before, server.requests.size)
        assertEquals(DownloadState.DONE, d.downloads.value["x2"]!!.state)
        assertFalse("x2" in d.cached.value)
    }
}
