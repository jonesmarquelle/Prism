package com.prism.music

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.LyricsStamp
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsSource
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** I122 (#679): [LyricsRepository.savedLevels], what Downloads' lyric counts are made with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SavedLyricLevelsTest {
    private val songs = (1..60).map { Song("levels$it", "Song $it", emptyList(), durationSec = 200) }
    private val rows = songs.associate { s ->
        s.id to LyricsEntity(s.id, LyricsSource.LRCLIB.name, true, "[00:01.00]One\n[00:03.00]Two", 2_000_000_000_000L)
    }.toMutableMap()
    private var reads = 0
    private var readsOnMain = 0
    private var stampQueries = 0
    private var settings = AppSettings()

    /** A repository as a start of the app makes it: nothing in memory, only what was kept on the phone. */
    private fun repo(): LyricsRepository {
        val dao = object : LyricsDao {
            override suspend fun get(songId: String, source: String) = rows[songId]?.takeIf { it.source == source }
            override suspend fun put(e: LyricsEntity) { rows[e.songId] = e }
            override suspend fun clearMisses() {}
            override suspend fun allFor(songId: String): List<LyricsEntity> {
                reads++
                if (Looper.myLooper() == Looper.getMainLooper()) readsOnMain++
                return listOfNotNull(rows[songId])
            }
        }
        return LyricsRepository(OkHttpClient(), dao, YouTubeMusic(InnerTube(OkHttpClient(), { settings })), { settings }).apply {
            levelCache = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("lyrics_level_test", Context.MODE_PRIVATE).asStore()
            rowStamps = { stampQueries++; rows.values.map { LyricsStamp(it.songId, 1, it.fetchedAt) } }
        }
    }

    private fun levels(r: LyricsRepository, fresh: Boolean = false): Pair<Map<String, Int>, Int> = runBlocking {
        val seen = HashMap<String, Int>()
        var handed = 0
        val all = r.savedLevels(songs, fresh, pauseMs = 0) { seen += it; handed++ }
        assertEquals("everything returned was handed over", all, seen)
        all to handed
    }

    @Test fun readOncePerSongOffTheMainThreadAndHandedOverInBatches() {
        val (first, batches) = levels(repo())
        assertEquals(songs.associate { it.id to 2 }, first)
        assertEquals(60, reads)
        assertEquals(0, readsOnMain)
        assertEquals("three batches, not one hand-over a song", 3, batches)
        assertEquals(1, stampQueries)

        // The next start: one query for the whole list, no song's lyrics read, one hand-over.
        reads = 0
        val (again, once) = levels(repo())
        assertEquals(first, again)
        assertEquals(0, reads)
        assertEquals(1, once)
        assertEquals(2, stampQueries)
    }

    @Test fun readAgainOnlyWhenSomethingTheyGoByChanges() {
        levels(repo())

        // One song's lyrics saved again: only that one.
        val one = songs[7]
        rows[one.id] = rows.getValue(one.id).copy(content = "Plain words", fetchedAt = 2_000_000_000_001L)
        reads = 0
        assertEquals(1, levels(repo()).first[one.id])
        assertEquals(1, reads)

        // The sources changed in Settings: every song.
        settings = AppSettings(lyrics = settings.lyrics.copy(order = listOf(LyricsSource.GENIUS)))
        reads = 0
        assertEquals(0, levels(repo()).first[one.id])
        assertEquals(60, reads)

        // "Get missing lyrics" looks at everything afresh.
        reads = 0
        levels(repo(), fresh = true)
        assertEquals(60, reads)
    }
}
