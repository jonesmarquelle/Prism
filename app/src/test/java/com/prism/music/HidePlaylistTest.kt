package com.prism.music

import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.LibraryRepository
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.PlaylistItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * L7 (1.8.8.5, Reddit): a playlist can be hidden from Library's Playlists without deleting it ("Hide from Library"), and
 * a "Hidden" chip brings it back. A sync lists every playlist again: the hidden one stays hidden.
 */
@RunWith(RobolectricTestRunner::class)
class HidePlaylistTest {
    private fun item(id: String) = PlaylistItem(id, id, "", null)

    @Test fun hiddenIsKeptThroughASync() {
        val app = ApplicationProvider.getApplicationContext<PrismApp>()
        val lib = app.container.library
        lib.fetchPlaylists = { listOf<BrowseItem>(item("VLPLsecret"), item("VLPLother")) }
        runBlocking { lib.reloadPlaylists() }
        lib.setHidden("VLPLsecret", true)

        // The sync lists it again.
        runBlocking { lib.reloadPlaylists() }
        assertEquals(setOf("PLsecret"), lib.hiddenPlaylists.value)
        assertEquals(listOf("VLPLother"), LibraryRepository.shownOf(lib.playlists.value, lib.hiddenPlaylists.value).map { it.id })
        // The Hidden chip shows only it.
        assertEquals(listOf("VLPLsecret"), LibraryRepository.shownOf(lib.playlists.value, lib.hiddenPlaylists.value, onlyHidden = true).map { it.id })

        // Kept on the phone: the next start still has it hidden.
        val again = LibraryRepository(app.container)
        assertEquals(setOf("PLsecret"), again.hiddenPlaylists.value)

        // Shown again.
        lib.setHidden("PLsecret", false)
        assertEquals(listOf("VLPLsecret", "VLPLother"), LibraryRepository.shownOf(lib.playlists.value, lib.hiddenPlaylists.value).map { it.id })
    }

    @Test fun nothingHiddenTheHiddenViewIsEmpty() {
        assertEquals(emptyList<BrowseItem>(), LibraryRepository.shownOf(listOf(item("PLa")), emptySet(), onlyHidden = true))
    }
}
