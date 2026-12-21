package com.prism.music

import android.content.Context
import com.prism.music.data.SongVersions
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #393 (1.8.8.5): "Play a different version" has a filter at the top: typed words narrow the versions listed, and
 * when none fits, YouTube is searched for the words. Whatever is picked from either is kept as any pick is, across a
 * restart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VersionsFilterTest {
    private fun song(id: String, title: String, artist: String, album: String? = null, video: Boolean = false) =
        Song(id = id, title = title, artists = listOf(ArtistRef(artist, null)), album = album?.let { AlbumRef(it) }, durationSec = 200, isVideo = video)

    private val own = song("own00000001", "Hallelujah", "Leonard Cohen", "Various Positions")
    private val versions = listOf(
        song("v1", "Hallelujah", "Jeff Buckley", "Grace"),
        song("v2", "Hallelujah", "Pentatonix", "A Pentatonix Christmas"),
        song("v3", "Hallelujah (Live)", "Jeff Buckley", "Live at Sin-é"),
        song("v4", "Hallelujah", "Leonard Cohen", video = true),
    )

    @Test fun typedWordsNarrowTheList() {
        assertEquals("blank: all of them", versions, SongVersions.matching(versions, "  "))
        assertEquals(listOf("v1", "v3"), SongVersions.matching(versions, "buckley").map { it.id })
        // Every word must fit, in any of title, artist, album; case and accents aside.
        assertEquals(listOf("v3"), SongVersions.matching(versions, "Buckley LIVE").map { it.id })
        assertEquals(listOf("v3"), SongVersions.matching(versions, "sin-e").map { it.id })
        assertEquals(listOf("v2"), SongVersions.matching(versions, "christmas").map { it.id })
        assertEquals(listOf("v4"), SongVersions.matching(versions, "cohen video").map { it.id })
        assertTrue("nothing fits", SongVersions.matching(versions, "kd lang").isEmpty())
    }

    @Test fun aSearchOffersAnythingFoundButTheSongItself() {
        val found = listOf(
            own, song("k1", "Hallelujah (Live at the Juno Awards)", "k.d. lang"), song("k1", "Hallelujah (Live at the Juno Awards)", "k.d. lang"),
            song("k2", "Hallelujah", "k.d. lang").copy(isLive = true), song("k3", "Hallelujah", "k.d. lang", "Hymns of the 49th Parallel"),
        )
        // A different title is fine here: the listener typed what they wanted.
        assertEquals(listOf("k1", "k3"), SongVersions.searched(own, found).map { it.id })
    }

    @Test fun aSearchedPickIsKeptAcrossARestart() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("versions-test", Context.MODE_PRIVATE)
        val pick = SongVersions.searched(own, listOf(song("k3", "Hallelujah", "k.d. lang", "Hymns of the 49th Parallel"))).single()
        SongVersions(prefs).set(own.id, SongVersions.Pick(pick.id, "k.d. lang", pick))
        // A new start reads the picks again from the phone.
        val again = SongVersions(prefs)
        assertEquals("k3", again.of(own.id))
        assertEquals("k.d. lang", again.shown(own).artistText)
    }
}
