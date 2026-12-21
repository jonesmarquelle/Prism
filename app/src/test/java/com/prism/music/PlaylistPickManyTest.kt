package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.looks.UndoNote
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.components.PlaylistPicker
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Collections

/**
 * L5 (1.8.8.5, #430): "Add to playlist" puts a song in several playlists at once. Each row has a tick box; with some
 * ticked, one button adds to all of them, and one Undo takes it back out of every one. A tap on a row with nothing
 * ticked still adds at once, as before.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi", application = android.app.Application::class)
class PlaylistPickManyTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made

    @org.junit.After fun close() = made.closeAfterTest()

    private val song = Song(id = "dQw4w9WgXcQ", title = "A song")

    private fun has(list: String) = container.prismLibrary.list(list)!!.songs.any { it.id == song.id }

    private fun show() {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) { PlaylistPicker(song) {} }
            }
        }
        compose.waitForIdle()
    }

    @Test fun tickThreeAllThreeGetTheSongAndOneUndoTakesItBack() {
        val lists = listOf("Road trip", "Running", "Late night", "Not this one").map { container.prismLibrary.create(it) }
        val notes = Collections.synchronizedList(mutableListOf<UndoNote>())
        container.scope.launch(Dispatchers.Unconfined) { container.looks.notes.collect { notes += it } }
        show()
        lists.take(3).forEach { compose.onNodeWithTag("tick:$it", useUnmergedTree = true).performClick() }
        compose.waitForIdle()
        // Ticking adds nothing yet.
        assertFalse(lists.any(::has))
        compose.onNodeWithTag("addToTicked", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { idle(); lists.take(3).all(::has) }
        compose.waitUntil(5_000) { idle(); notes.isNotEmpty() }
        assertFalse("the one not ticked doesn't", has(lists[3]))
        assertEquals("one Undo for all three", 1, notes.size)
        assertEquals("Added to 3 playlists", notes[0].label)
        notes[0].undo!!.invoke()
        compose.waitUntil(5_000) { idle(); lists.none(::has) }
    }

    /** Runs what's waiting on the main thread (the adds are launched there once the sheet has closed). */
    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test fun aTapWithNothingTickedStillAddsAtOnce() {
        val list = container.prismLibrary.create("Road trip")
        show()
        compose.onNodeWithTag("pick:$list", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { has(list) }
    }

    /** I187 (#430): tapping a playlist that already has the song removes it and offers an Undo bar to put it back. */
    @Test fun tappingATickedPlaylistRemovesTheSongAndUndoPutsItBack() {
        val before = listOf(Song(id = "aaaaaaaaaaa", title = "First"), song, Song(id = "ccccccccccc", title = "Third"))
        val list = container.prismLibrary.create("Road trip", before)
        assertTrue(has(list))
        val notes = Collections.synchronizedList(mutableListOf<UndoNote>())
        container.scope.launch(Dispatchers.Unconfined) { container.looks.notes.collect { notes += it } }
        show()
        // Wait for the ✓ mark ("inPlaylist") to load from PrismLibrary.
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("inPlaylist:$list"), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("pick:$list", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { idle(); !has(list) }
        compose.waitUntil(5_000) { idle(); notes.isNotEmpty() }
        assertEquals("Removed from Road trip", notes[0].label)
        notes[0].undo!!.invoke()
        compose.waitUntil(5_000) { idle(); has(list) }
        // Back in its old place, not at the end.
        assertEquals(before.map { it.id }, container.prismLibrary.list(list)!!.songs.map { it.id })
    }

    /** I187: after a song is taken out of a YouTube Music playlist, its kept copy no longer gives the playlist a ✓. */
    @Test fun aRemovedSongNoLongerTicksAYouTubeMusicPlaylist() {
        val contents = mapOf("VLPL1" to listOf("x", "y"), "PL2" to listOf("x"))
        com.prism.music.data.PlaylistMembership.forget()
        assertEquals(mapOf("VLPL1" to 1, "PL2" to 1), com.prism.music.data.PlaylistMembership.counts(listOf("x"), contents))
        com.prism.music.data.PlaylistMembership.noteRemoved("PL1", listOf("x"))
        assertEquals(mapOf("PL2" to 1), com.prism.music.data.PlaylistMembership.counts(listOf("x"), contents))
        com.prism.music.data.PlaylistMembership.noteAdded("PL1", listOf("x")) // Undo
        assertEquals(mapOf("VLPL1" to 1, "PL2" to 1), com.prism.music.data.PlaylistMembership.counts(listOf("x"), contents))
        com.prism.music.data.PlaylistMembership.forget()
    }
}
