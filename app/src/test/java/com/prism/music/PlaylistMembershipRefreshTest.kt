package com.prism.music

import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.PlaylistMembership
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Release check D3 (1.8.9.5): a song taken out of a YouTube Music playlist from this phone stays "taken out" only until the
 * playlist's kept copy is read afresh. Put back from the site or another device, it counts again (it used to show
 * unticked until Prism restarted).
 */
@RunWith(RobolectricTestRunner::class)
class PlaylistMembershipRefreshTest {
    @Before fun clean() = PlaylistMembership.forget()
    @After fun after() = PlaylistMembership.forget()

    @Test fun aFreshReadDropsWhatWasTakenOutHere() {
        val contents = mapOf("VLPL1" to listOf("a", "b"))
        PlaylistMembership.noteRemoved("PL1", listOf("a"))
        assertEquals("the kept copy may still list it: not counted", mapOf("VLPL1" to 1), PlaylistMembership.counts(listOf("a", "b"), contents))
        PlaylistMembership.refreshed("VLPL1")
        assertEquals("the fresh copy lists it again: counted", mapOf("VLPL1" to 2), PlaylistMembership.counts(listOf("a", "b"), contents))
    }

    @Test fun otherPlaylistsKeepTheirTakenOutSongs() {
        val contents = mapOf("VLPL1" to listOf("a"), "VLPL2" to listOf("a"))
        PlaylistMembership.noteRemoved("PL1", listOf("a"))
        PlaylistMembership.noteRemoved("PL2", listOf("a"))
        PlaylistMembership.refreshed("PL1")
        assertEquals(mapOf("VLPL1" to 1), PlaylistMembership.counts(listOf("a"), contents))
    }

    @Test fun keepingAFreshPageOfAPlaylistIsAFreshRead() {
        val c = ApplicationProvider.getApplicationContext<PrismApp>().container
        val songs = listOf(Song("a", "A"), Song("b", "B"))
        PlaylistMembership.noteRemoved("PL1", listOf("a"))
        c.offline.savePage("VLPL1", CollectionPage("PL1", CollectionKind.PLAYLIST, "Mine", "2 songs", thumbnail = null, songs = songs))
        assertEquals(
            mapOf("VLPL1" to 1),
            PlaylistMembership.counts(listOf("a"), PlaylistMembership.known(listOf(playlist("VLPL1")), emptyMap()) { id -> c.offline.page(id)?.songs?.map { it.id } }),
        )
    }

    private fun playlist(id: String) = com.prism.music.data.model.PlaylistItem(id = id, title = "Mine", subtitle = "", thumbnail = null)
}
