package com.prism.music

import com.prism.music.data.LibraryRepository
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.download.SmartDownloadWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I278 (Reddit, a TV): the TV downloaded songs by itself (100+ in a day) and filled its storage, with no switch on the
 * TV to stop it. "Download liked songs automatically" is on by default and the TV's settings don't show it, and Smart
 * Downloads can come over from a phone's backup. On a TV neither downloads anything by itself; a phone is as before.
 */
class TvNoAutoDownloadsTest {
    private fun songs(vararg ids: String) = ids.map { Song(it, it, listOf(ArtistRef("A"))) }

    @Test fun aPhoneDownloadsTheNewLikesASyncFinds() {
        val got = LibraryRepository.likesToDownload(on = true, isTv = false, before = setOf("old1"), remote = songs("new1", "old1", "new2"))
        assertEquals(listOf("new1", "new2"), got.map { it.id })
    }

    @Test fun aTvDownloadsNoLikesByItself() {
        assertEquals(emptyList<Song>(), LibraryRepository.likesToDownload(on = true, isTv = true, before = setOf("old1"), remote = songs("new1", "old1", "new2")))
    }

    @Test fun theFirstSyncAndTheSwitchOffDownloadNothingAsBefore() {
        assertEquals(emptyList<Song>(), LibraryRepository.likesToDownload(on = true, isTv = false, before = emptySet(), remote = songs("new1")))
        assertEquals(emptyList<Song>(), LibraryRepository.likesToDownload(on = false, isTv = false, before = setOf("old1"), remote = songs("new1")))
    }

    // Release check (Fri 11 Dec): the heart pressed in the TV player still downloaded the song, outside the sync path.
    @Test fun aLikeMadeOnATvDownloadsNothing() {
        assertFalse(LibraryRepository.downloadsOnLike(liked = true, on = true, isTv = true))
        assertTrue(LibraryRepository.downloadsOnLike(liked = true, on = true, isTv = false))
        assertFalse(LibraryRepository.downloadsOnLike(liked = false, on = true, isTv = false))
        assertFalse(LibraryRepository.downloadsOnLike(liked = true, on = false, isTv = false))
    }

    @Test fun smartDownloadsRunOnlyOnAPhone() {
        assertTrue(SmartDownloadWorker.runs(smartDownloads = true, isTv = false))
        assertFalse(SmartDownloadWorker.runs(smartDownloads = true, isTv = true))
        assertFalse(SmartDownloadWorker.runs(smartDownloads = false, isTv = false))
    }
}
