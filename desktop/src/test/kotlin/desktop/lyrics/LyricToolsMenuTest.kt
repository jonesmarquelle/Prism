package desktop.lyrics

import com.prism.music.AppContainer
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.MenuAction
import com.prism.music.ui.player.LyricsState
import desktop.lyrics.ui.LyricToolsState
import desktop.lyrics.ui.lyricToolActions
import desktop.ui.lyrics.PlayerLyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The lyric tools in the player's ⋯ menu (B32) and saving as the song's own lyrics: the phone's repository keeps them
 * in `user_lyrics/synced.json` and reads them first next time. Offline (the container's lyrics never reach the
 * network); made-up lines only.
 */
class LyricToolsMenuTest {
    @get:Rule val tmp = TemporaryFolder()

    private val song = Song("menu-song", "Made-up Song", listOf(ArtistRef("Made-up Artist")), durationSec = 180)
    private val madeUp = listOf(LyricLine(-1, "A made-up line"), LyricLine(-1, "Another made-up line"))

    private fun setup(): Triple<LyricTools, LyricsState, PlayerLyrics> {
        val store = UserLyricsStore(File(tmp.root, UserLyricsStore.DIR))
        val repo = AppContainer().lyrics.also { it.userLyrics = store }
        val tools = LyricTools(userLyrics = store, publish = { _, _ -> LrclibPublisher.Result.Published })
        val state = LyricsState(repo, song, CoroutineScope(SupervisorJob())).apply {
            lyrics = Lyrics(LyricsSource.GENIUS, false, madeUp); source = LyricsSource.GENIUS; loading = false
        }
        val holder = PlayerLyrics(song).also { it.state = state }
        return Triple(tools, state, holder)
    }

    @Test fun syncAndReportShowWithLyricsAndOpenTheEditor() {
        val (tools, _, holder) = setup()
        val st = LyricToolsState()
        val actions = lyricToolActions(st, tools, song, holder, 180_000)
        assertEquals(setOf(MenuAction.SYNC_LYRICS, MenuAction.REPORT_WRONG_LYRICS), actions.keys)
        actions.getValue(MenuAction.REPORT_WRONG_LYRICS)()
        assertEquals(true, st.sync?.adjust)
        actions.getValue(MenuAction.SYNC_LYRICS)()
        assertEquals(song, st.sync?.song)
        assertEquals(false, st.sync?.adjust)
        // None without the tools, a song, or lyrics.
        assertTrue(lyricToolActions(st, null, song, holder).isEmpty())
        assertTrue(lyricToolActions(st, tools, null, holder).isEmpty())
        assertTrue(lyricToolActions(st, tools, song, PlayerLyrics(song)).isEmpty())
    }

    @Test fun savingKeepsThemAsTheSongsOwnAndOffersLrclib() = runBlocking {
        val (tools, state, holder) = setup()
        val lrc = "[00:01.00]A made-up line\n[00:03.50]Another made-up line"
        assertTrue(state.saveUserSynced(lrc))
        assertEquals(LyricsSource.USER, state.source)
        assertEquals(lrc, tools.userLyrics!!.get(song.id))
        assertTrue(File(tmp.root, "user_lyrics/synced.json").isFile)

        val st = LyricToolsState()
        val actions = lyricToolActions(st, tools, song, holder, 181_000)
        assertTrue(MenuAction.SHARE_LYRICS_LRCLIB in actions)
        actions.getValue(MenuAction.SHARE_LYRICS_LRCLIB)()
        assertNotNull(st.lrclib)
        val payload = st.lrclib!!
        assertEquals(181, payload.duration)
        assertEquals(lrc, payload.syncedLyrics)

        // The next look-up (a new start: a fresh store on the same folder) finds them first.
        val again = AppContainer().lyrics.also { it.userLyrics = UserLyricsStore(File(tmp.root, UserLyricsStore.DIR)) }
        val found = again.auto(song)
        assertEquals(LyricsSource.USER, found?.source)
        assertEquals(listOf(1_000L, 3_500L), found?.lines?.filter { !it.isGap }?.map { it.timeMs })
    }
}
