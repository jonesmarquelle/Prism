package com.prism.music

import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.Lrc
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.lyrics.LyricsSyncSession
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsPrefs
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.defaultLyricsOrder
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.8.9 (S1) "Sync it yourself": line-by-line tapping, undo, global nudge, single-line adjustment,
 * valid LRC output, and per-song user-synced lyrics winning first in [LyricsRepository].
 */
class LyricsSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------ Pure session state & LRC

    @Test fun tappingLinesAtKnownTimestampsProducesExactLrc() {
        val start = LyricsSyncSession.fromPlainText("First line\nSecond line\nThird line")
        assertEquals(3, start.total)
        assertEquals(0, start.cursor)
        assertFalse(start.canUndo)
        assertFalse(start.canSave)

        val done = start
            .tap(1_250L)
            .tap(4_500L)
            .tap(65_400L)

        assertTrue(done.isComplete)
        assertEquals(3, done.stampedCount)
        assertTrue(done.canSave)

        val lrc = done.toLrc()
        assertEquals(
            "[00:01.25]First line\n[00:04.50]Second line\n[01:05.40]Third line",
            lrc,
        )
        assertTrue(Lrc.isLrc(lrc))
        val parsed = Lrc.parse(lrc).filter { !it.isGap }
        assertEquals(listOf(1_250L, 4_500L, 65_400L), parsed.map { it.timeMs })
        assertEquals(listOf("First line", "Second line", "Third line"), parsed.map { it.text })
    }

    @Test fun undoRevertsLastLine() {
        val tapped = LyricsSyncSession.fromPlainText("Alpha\nBeta\nGamma")
            .tap(1_000L)
            .tap(3_200L)
            .tap(5_800L)
        assertTrue(tapped.isComplete)

        val undone = tapped.undo()
        assertFalse(undone.isComplete)
        assertEquals(2, undone.cursor)
        assertEquals(1_000L, undone.lines[0].timeMs)
        assertEquals(3_200L, undone.lines[1].timeMs)
        assertNull(undone.lines[2].timeMs)

        // Re-tapping stamps the reverted line with the new timestamp.
        val retapped = undone.tap(6_100L)
        assertTrue(retapped.isComplete)
        assertEquals(6_100L, retapped.lines[2].timeMs)

        // Undoing all the way to 0 and once more is safe.
        val zero = retapped.undo().undo().undo().undo()
        assertEquals(0, zero.cursor)
        assertFalse(zero.canUndo)
        assertTrue(zero.lines.all { it.timeMs == null })
    }

    @Test fun globalNudgeShiftsAllTimestampsClampedAtZero() {
        val partial = LyricsSyncSession.fromPlainText("One\nTwo\nThree\nFour")
            .tap(200L)
            .tap(1_500L)
            .tap(5_000L)

        // Earlier by 250 ms: first line clamps at 0, others shift by -250 ms, unstamped stays null.
        val earlier = partial.nudgeAll(-250L)
        assertEquals(listOf(0L, 1_250L, 4_750L, null), earlier.lines.map { it.timeMs })

        // Later by 500 ms: every stamped line shifts +500 ms; the untimed trailing line carries on at the taps' pace
        // ((5,250 - 500) / 2 = 2,375 ms a line), not on the last tapped line's time.
        val later = earlier.nudgeAll(500L)
        assertEquals(listOf(500L, 1_750L, 5_250L, null), later.lines.map { it.timeMs })
        assertEquals("[00:00.50]One\n[00:01.75]Two\n[00:05.25]Three\n[00:07.63]Four", later.toLrc())
    }

    @Test fun singleLineAdjustmentUpdatesOnlyThatLine() {
        val session = LyricsSyncSession.fromPlainText("Line A\nLine B\nLine C")
            .tap(1_000L)
            .tap(3_000L)
            .tap(6_000L)

        val nudged = session.nudgeLine(1, -250L)
        assertEquals(listOf(1_000L, 2_750L, 6_000L), nudged.lines.map { it.timeMs })

        val restamped = nudged.setLineTime(2, 5_430L)
        assertEquals(listOf(1_000L, 2_750L, 5_430L), restamped.lines.map { it.timeMs })

        // Clamped >= 0.
        val clamped = restamped.nudgeLine(0, -5_000L)
        assertEquals(listOf(0L, 2_750L, 5_430L), clamped.lines.map { it.timeMs })
    }

    @Test fun fromLinesSkipsSectionHeadersAndGaps() {
        val source = listOf(
            LyricLine(-1, "[Verse 1]"),
            LyricLine(-1, "Hello world"),
            LyricLine(-1, "", isGap = true),
            LyricLine(-1, "[Chorus]"),
            LyricLine(-1, "Sing along"),
        )
        val session = LyricsSyncSession.fromLines(source, keepTimings = false)
        assertEquals(listOf("Hello world", "Sing along"), session.lines.map { it.text })
        assertEquals(0, session.cursor)

        val syncedSource = listOf(
            LyricLine(0, "", 2_000, isGap = true),
            LyricLine(2_000, "First"),
            LyricLine(5_000, "Second"),
        )
        val kept = LyricsSyncSession.fromLines(syncedSource, keepTimings = true)
        assertEquals(listOf(2_000L, 5_000L), kept.lines.map { it.timeMs })
        assertTrue(kept.isComplete)
    }

    // ------------------------------------------------------------ Lyrics resolution

    private val later = 2_000_000_000_000L
    private val song = Song("syncSong1", "Test Track", listOf(ArtistRef("Test Artist")), durationSec = 180)
    private val localSong = Song("local:9988", "Local Track", listOf(ArtistRef("Local Artist")), durationSec = 120)

    private fun fakeDao(initial: List<LyricsEntity> = emptyList()): LyricsDao {
        val map = LinkedHashMap<String, LyricsEntity>().apply {
            initial.forEach { put("${it.songId}|${it.source}", it) }
        }
        return object : LyricsDao {
            override suspend fun get(songId: String, source: String) = map["$songId|$source"]
            override suspend fun put(e: LyricsEntity) { map["${e.songId}|${e.source}"] = e }
            override suspend fun clearMisses() { map.entries.removeIf { it.value.content.isEmpty() } }
            override suspend fun allFor(songId: String) = map.values.filter { it.songId == songId && it.content.isNotEmpty() }
        }
    }

    @Test fun savedUserSyncedLyricsArePickedFirst() = runBlocking {
        val calls = AtomicInteger(0)
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"trackName":"Test Track","artistName":"Test Artist","duration":180,"syncedLyrics":"[00:01.00]Online line"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }).build()

        // Competing cached karaoke (Apple TTML) and LRCLIB rows already exist for this song.
        val appleTtml = """<tt itunes:timing="Word"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Online </span><span begin="00:02.000" end="00:03.000">karaoke</span></p></div></body></tt>"""
        val lrclibLrc = "[00:01.00]Online synced line"
        val dao = fakeDao(
            listOf(
                LyricsEntity(song.id, LyricsSource.APPLE.name, true, appleTtml, later),
                LyricsEntity(song.id, LyricsSource.LRCLIB.name, true, lrclibLrc, later),
            ),
        )
        val settings = AppSettings(preferSynced = true, lyrics = LyricsPrefs(order = listOf(LyricsSource.APPLE, LyricsSource.LRCLIB)))
        val store = UserLyricsStore(tmp.newFolder("user_lyrics"))
        val repo = LyricsRepository(http, dao, YouTubeMusic(InnerTube(http, { settings })), { settings }).apply {
            userLyrics = store
        }

        // Before saving user sync, Apple karaoke wins.
        assertEquals(LyricsSource.APPLE, repo.auto(song)?.source)

        // Save user-synced lyrics from a tapping session.
        val userLrc = LyricsSyncSession.fromPlainText("My first line\nMy second line")
            .tap(2_000L)
            .tap(5_500L)
            .toLrc()
        val saved = repo.saveUserLyrics(song, userLrc)
        assertNotNull(saved)
        assertEquals(LyricsSource.USER, saved!!.source)
        assertTrue(saved.synced)

        // Next load picks the user-synced copy first, with zero network calls.
        calls.set(0)
        val loaded = repo.auto(song)
        assertNotNull(loaded)
        assertEquals(LyricsSource.USER, loaded!!.source)
        assertEquals(listOf(2_000L, 5_500L), loaded.lines.filter { !it.isGap }.map { it.timeMs })
        assertEquals(listOf("My first line", "My second line"), loaded.lines.filter { !it.isGap }.map { it.text })
        assertEquals(0, calls.get())

        // Offline / savedOnly and download also pick the user-synced copy first.
        assertEquals(LyricsSource.USER, repo.savedOnly(song)?.source)
        assertEquals(LyricsSource.USER, repo.download(song)?.source)

        // Local song IDs (containing ':') also save and load cleanly.
        val localLrc = LyricsSyncSession.fromPlainText("Local line").tap(1_500L).toLrc()
        assertNotNull(repo.saveUserLyrics(localSong, localLrc))
        assertEquals(LyricsSource.USER, repo.auto(localSong)?.source)

        // Deleting user sync restores normal source resolution.
        repo.deleteUserLyrics(song)
        assertFalse(repo.hasUserLyrics(song))
        assertEquals(LyricsSource.APPLE, repo.auto(song)?.source)
    }

    @Test fun userSourceIsNeverInGlobalLyricsOrder() {
        val settings = AppSettings()
        assertFalse(LyricsSource.USER in defaultLyricsOrder)
        assertFalse(LyricsSource.USER in settings.lyricsSources)
        assertFalse(settings.lyricsSourceOn(LyricsSource.USER))
    }

    @Test fun corruptSyncedJsonIsMovedToBadFileOnPut() {
        val dir = tmp.newFolder("corrupt_user_lyrics")
        val corruptBytes = "{not valid json at all".toByteArray(Charsets.UTF_8)
        java.io.File(dir, UserLyricsStore.FILE_NAME).writeBytes(corruptBytes)

        val store = UserLyricsStore(dir)
        store.put("songNew", "[00:01.00]Fresh line")

        val bad = java.io.File(dir, "${UserLyricsStore.FILE_NAME}.bad")
        assertTrue("Corrupt synced.json must be preserved in synced.json.bad", bad.isFile)
        assertTrue("synced.json.bad must keep the original bytes", bad.readBytes().contentEquals(corruptBytes))
        assertEquals("[00:01.00]Fresh line", store.get("songNew"))
    }

    @Test fun saveUserLyricsReturnsNullWhenPersistThrowsIoException() = runBlocking {
        // Pointing UserLyricsStore at a regular file forces persistLocked to fail with IOException.
        val blockedDir = tmp.newFile("blocked_user_lyrics")
        val store = UserLyricsStore(blockedDir)
        val settings = AppSettings()
        val http = OkHttpClient()
        val repo = LyricsRepository(http, fakeDao(), YouTubeMusic(InnerTube(http, { settings })), { settings }).apply {
            userLyrics = store
        }

        val saved = repo.saveUserLyrics(song, "[00:01.00]Line one")
        assertNull("saveUserLyrics must return null instead of throwing on IOException", saved)
    }

    @Test fun partialTapsToLrcKeepsAllLinesInOrderWithNonDecreasingTimes() {
        val session = LyricsSyncSession.fromPlainText("Intro\nVerse 1\nVerse 2\nVerse 3\nChorus\nOutro")
            .setLineTime(1, 2_000L)
            .setLineTime(4, 8_000L)

        val lrc = session.toLrc()
        val parsed = Lrc.parse(lrc).filter { !it.isGap }
        assertEquals(
            listOf("Intro", "Verse 1", "Verse 2", "Verse 3", "Chorus", "Outro"),
            parsed.map { it.text },
        )
        val times = parsed.map { it.timeMs }
        // Before the first tap and after the last, the lines carry on at the taps' pace (2,000 ms a line).
        assertEquals(listOf(0L, 2_000L, 4_000L, 6_000L, 8_000L, 10_000L), times)
        for (i in 1 until times.size) {
            assertTrue("Times must be non-decreasing: $times", times[i] >= times[i - 1])
        }
    }

    /**
     * 1.8.9.5 (found by the L2 check on the A16): a sync saved with one line tapped stamped every line at that line's
     * time (77 lines at 1:12), so neither the player nor the floating bubble could follow it. The other lines now carry
     * on a line every 4 s from the tapped one, earlier lines clamped at 0.
     */
    @Test fun oneTapSpreadsTheOtherLinesInsteadOfStampingThemAllAtOnce() {
        val session = LyricsSyncSession.fromPlainText("line one\nline two\nline three\nline four\nline five")
            .setLineTime(2, 72_440L)
        val times = Lrc.parse(session.toLrc()).filter { !it.isGap }.map { it.timeMs }
        assertEquals(listOf(64_440L, 68_440L, 72_440L, 76_440L, 80_440L), times)
        assertEquals(5, times.distinct().size)
        // Near the start, the earlier lines stop at 0 rather than going negative.
        val early = LyricsSyncSession.fromPlainText("line one\nline two\nline three").setLineTime(2, 3_000L)
        assertEquals(listOf(0L, 0L, 3_000L), Lrc.parse(early.toLrc()).filter { !it.isGap }.map { it.timeMs })
    }

    /** Two taps across a long instrumental: the lines after them go on at most 10 s a line, so none runs off LRC's clock. */
    @Test fun thePaceAfterTheTapsIsCapped() {
        val text = (1..400).joinToString("\n") { "line $it" }
        val session = LyricsSyncSession.fromPlainText(text).setLineTime(0, 1_000L).setLineTime(1, 181_000L)
        val times = Lrc.parse(session.toLrc()).filter { !it.isGap }.map { it.timeMs }
        assertEquals(400, times.size)
        assertEquals(181_000L + 10_000L, times[2])
        assertEquals(181_000L + 398 * 10_000L, times.last())
        // Out of order taps (a line re-stamped earlier) still give every line a time, never a negative one.
        val odd = LyricsSyncSession.fromPlainText("line one\nline two\nline three").setLineTime(0, 9_000L).setLineTime(1, 2_000L)
        assertTrue(Lrc.parse(odd.toLrc()).filter { !it.isGap }.all { it.timeMs >= 0 })
    }
}
