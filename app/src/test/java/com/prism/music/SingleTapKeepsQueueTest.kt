package com.prism.music

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.TapSong
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * I91 (1.8.9): single-song taps across Home, Artist/Browse, Library/History/LibrarySearch, Explore/Moods/Collection,
 * Recognized history and TV Search all use `playTappedSingle`, so "Tapping a song: plays it now, keeps your queue"
 * works consistently everywhere.
 */
@RunWith(RobolectricTestRunner::class)
class SingleTapKeepsQueueTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private fun songs(vararg ids: String) = ids.map { Song(it, "Song $it") }
    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest")

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    private fun comingFromNow(): List<String> {
        val t = player.currentTimeline
        val out = ArrayList<String>()
        var i = player.currentMediaItemIndex
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += player.getMediaItemAt(i).mediaId
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return out
    }

    private fun uiFile(rel: String): File {
        val direct = File("src/main/java/com/prism/music/ui/$rel")
        return if (direct.exists()) direct else File("app/src/main/java/com/prism/music/ui/$rel")
    }

    private fun assertNoBarePlaySingle(rel: String) {
        val f = uiFile(rel)
        assertTrue("expected source file ${f.path}", f.exists())
        val bare = f.readLines().withIndex().filter { (_, line) -> Regex("\\bplaySingle\\(").containsMatchIn(line) }
        assertTrue("$rel still calls playSingle(: ${bare.map { "${it.index + 1}: ${it.value.trim()}" }}", bare.isEmpty())
    }

    private fun assertScreenKindKeepsQueue(songId: String, vararg files: String) {
        files.forEach(::assertNoBarePlaySingle)
        c.settings.setTapSong(TapSong.KEEPS_THE_QUEUE)
        settled { it.behavior.tapSong == TapSong.KEEPS_THE_QUEUE }
        c.player.playQueue(songs("p0", "p1", "p2"), 0, playlist)
        c.player.playTappedSingle(Song(songId, "Tapped $songId"))
        assertEquals(listOf(songId, "p1", "p2"), comingFromNow())
        assertEquals(QueueKind.PLAYLIST, c.queue.source.value.kind)
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { it.behavior.tapSong == TapSong.PLAYS_THE_LIST }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    @Test fun homeCardsAndTilesKeepTheQueue() = assertScreenKindKeepsQueue("homeSong", "screens/HomeScreen.kt")

    @Test fun artistAndBrowseSongsKeepTheQueue() = assertScreenKindKeepsQueue("artistSong", "screens/ArtistScreen.kt")

    @Test fun libraryHistoryAndSearchKeepTheQueue() = assertScreenKindKeepsQueue("libSong", "screens/LibraryScreen.kt", "screens/LibrarySearchScreen.kt")

    @Test fun exploreMoodsAndCollectionKeepTheQueue() = assertScreenKindKeepsQueue("exploreSong", "screens/ExploreScreen.kt", "screens/MoodsScreen.kt", "screens/CollectionScreen.kt")

    @Test fun recognizedHistoryRowsKeepTheQueue() = assertScreenKindKeepsQueue("recSong", "screens/RecognizeScreens.kt")

    @Test fun tvSearchSongsKeepTheQueue() = assertScreenKindKeepsQueue("tvSong", "tv/TvBrowsePages.kt")
}
