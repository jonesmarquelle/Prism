package com.prism.music

import com.prism.music.data.PlaylistMembership
import com.prism.music.ui.components.makeYouTubePlaylist
import com.prism.music.ui.components.youTubeUndo
import com.prism.music.ui.screens.LibraryViews
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Four small bugs the 1.8.8.5 release check's code review found in Library's views and Add to playlist. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LibraryCheck1885Test {
    private val a = "aaaaaaaaaaa"
    private val b = "bbbbbbbbbbb"

    /** The ⋯ menu's "Rearrange playlists" follows the Rearrange chip: never in the Hidden, Folders or Downloaded views. */
    @Test fun rearrangeOnlyInTheFullList() {
        assertTrue(LibraryViews.mayRearrange(3, onlyHidden = false, onlyFolders = false, onlyDownloaded = false))
        assertFalse(LibraryViews.mayRearrange(3, onlyHidden = true, onlyFolders = false, onlyDownloaded = false))
        assertFalse("Folders view", LibraryViews.mayRearrange(3, onlyHidden = false, onlyFolders = true, onlyDownloaded = false))
        assertFalse("Downloaded view", LibraryViews.mayRearrange(3, onlyHidden = false, onlyFolders = false, onlyDownloaded = true))
        assertFalse("one playlist", LibraryViews.mayRearrange(1, onlyHidden = false, onlyFolders = false, onlyDownloaded = false))
    }

    /** The last hidden playlist shown again ends the Hidden view, so hiding one later doesn't jump into it. */
    @Test fun aViewEndsWhenItsLastItemGoes() {
        assertTrue(LibraryViews.emptied(before = 1, now = 0))
        assertFalse("still some", LibraryViews.emptied(before = 2, now = 1))
        assertFalse("not read yet, then read", LibraryViews.emptied(before = 0, now = 3))
        assertFalse("none all along", LibraryViews.emptied(before = 0, now = 0))
    }

    /** Undo of "Add to several playlists" also forgets this session's note, so Add to playlist no longer ticks them. */
    @Test fun undoForgetsWhatWentIn() = runBlocking {
        val yt = FakeYouTube { endpoint, _ ->
            when (endpoint) {
                "browse" -> 200 to PlaylistEditsTest.playlistPage(listOf(a, b))
                "browse/edit_playlist" -> 200 to """{"status":"STATUS_SUCCEEDED"}"""
                else -> 404 to "{}"
            }
        }
        PlaylistMembership.forget()
        try {
            // b was in it before; only a went in.
            PlaylistMembership.noteAdded("PLmine", listOf(a, b))
            var changed = false
            youTubeUndo(yt.ytm, "PLmine", listOf(a)) { changed = true }()
            assertTrue(changed)
            assertEquals("a was taken out on YouTube", 1, yt.sentTo("browse/edit_playlist").size)
            assertEquals(emptyMap<String, Int>(), PlaylistMembership.counts(listOf(a), mapOf("VLPLmine" to emptyList())))
            assertEquals(mapOf("VLPLmine" to 1), PlaylistMembership.counts(listOf(a, b), mapOf("VLPLmine" to emptyList())))
        } finally {
            PlaylistMembership.forget()
        }
    }

    /** A new playlist made from songs that aren't all YouTube videos says how many really went in. */
    @Test fun aNewPlaylistCountsOnlyTheVideosInIt() = runBlocking {
        val yt = FakeYouTube { endpoint, _ ->
            if (endpoint == "playlist/create") 200 to """{"playlistId":"PLnew"}""" else 404 to "{}"
        }
        // Twice the same video and a song from the phone's own files.
        val made = makeYouTubePlaylist(yt.ytm, "Road trip", listOf(a, b, a, "local:42"), "PRIVATE")
        assertEquals("PLnew" to 2, made)
    }
}
