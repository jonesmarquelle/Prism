package com.prism.music.playback

import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.SavedAlbum
import com.prism.music.data.SavedPlaylist
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.PlaylistItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reddit (1.8.8): "My library isn't showing up on Android Auto like it does in the app." The car's Library now has the
 * app's Albums and Artists, the YouTube playlists saved on the phone without an account, leaves out playlists hidden
 * from Library, and is told to read itself again when the library changes after it was opened.
 */
@RunWith(RobolectricTestRunner::class)
class AutoLibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()

    @Test fun libraryHasAlbumsArtistsAndSavedPlaylistsButNotHiddenOnes() {
        val c = app.container
        c.prismLibrary.saveAlbum(SavedAlbum("MPREsaved", "Saved album", "Album • Someone", savedAt = 1))
        c.library.albums.value = listOf(AlbumItem("MPREaccount", "Account album", "Album • Other", null))
        c.library.artists.value = listOf(ArtistItem("UCartist", "An artist", "Artist", null))
        c.prismLibrary.savePlaylist(SavedPlaylist("PLsavedHere", "Saved playlist", "Someone", savedAt = 1))
        c.library.playlists.value = listOf(PlaylistItem("VLPLsecret", "Secret", "", null), PlaylistItem("VLPLshown", "Shown", "", null))
        c.library.setHidden("VLPLsecret", true)
        val tree = MediaTree(c)

        val library = runBlocking { tree.children(MediaTree.LIBRARY) }.map { it.mediaId }
        assertTrue(library.toString(), MediaTree.ALBUMS in library && MediaTree.ARTISTS in library)
        assertTrue("saved on the phone, signed out: $library", "pl:PLsavedHere" in library)
        assertTrue(library.toString(), "pl:VLPLshown" in library)
        assertFalse("hidden from Library: $library", "pl:VLPLsecret" in library)

        val albums = runBlocking { tree.children(MediaTree.ALBUMS) }
        assertEquals(listOf("al:MPREsaved", "al:MPREaccount"), albums.map { it.mediaId })
        assertTrue(albums.all { it.mediaMetadata.isBrowsable == true })
        assertEquals(listOf("ar:UCartist"), runBlocking { tree.children(MediaTree.ARTISTS) }.map { it.mediaId })
    }

    @Test fun aChangeToTheLibraryTellsTheCar() {
        val c = app.container
        val tree = MediaTree(c)
        val told = CopyOnWriteArrayList<Pair<String, Int>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            tree.watchLibrary(scope, settle = 10) { id, n -> told += id to n }
            Thread.sleep(1_000)
            assertEquals("the lists as they were: nothing to tell", emptyList<Pair<String, Int>>(), told.toList())

            c.library.albums.value = listOf(AlbumItem("MPREnew", "New album", "Album", null))
            waitFor { told.any { it.first == MediaTree.ALBUMS } }
            assertEquals(MediaTree.ALBUMS to 1, told.first { it.first == MediaTree.ALBUMS })
            assertFalse("only the albums changed: $told", told.any { it.first == MediaTree.LIBRARY })

            c.library.playlists.value = listOf(PlaylistItem("VLPLlate", "Late", "", null))
            waitFor { told.any { it.first == MediaTree.LIBRARY } }

            // The same list again is no change.
            val before = told.size
            c.library.albums.value = listOf(AlbumItem("MPREnew", "New album", "Album", null))
            Thread.sleep(300)
            assertEquals(before, told.size)
        } finally {
            scope.cancel()
        }
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!what()) {
            check(System.currentTimeMillis() < end) { "not told in time" }
            Thread.sleep(20)
        }
    }
}
