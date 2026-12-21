package com.prism.music

import com.prism.music.data.meta.PlaysAs
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I296 (1.8.9.6, #810): with "Open videos as songs" on, a music video tapped in search or Home resolves to its song (as
 * audio, no picture), also from a shuffled start, when YouTube has the song; off, nothing changes.
 */
class VideoAsSongTest {
    private val video = Song("vid", "Ric Flair Drip (Official Video)", listOf(ArtistRef("The Band")), null, 200, isVideo = true)
    private val song = Song("song", "Ric Flair Drip", listOf(ArtistRef("The Band")), null, 200)

    @Test fun offByDefault() = assertFalse(AppSettings().behavior.videoAsSong)

    @Test fun aTappedVideoIsSwappedForItsSongAndPlaysAsAudio() {
        // The song's found (YouTube's pairing or a search), kept, and the video no longer plays as itself.
        val found = runBlocking { PlaysAs(null, CoroutineScope(Job()), pickOf = { null }, now = { 1L }, io = Dispatchers.Unconfined, writeDelayMs = 0).songForVideo(video) { song } }
        assertEquals(song, found)
        assertFalse(PlayerConnection.playsAsItself(video, shuffle = false, everywhere = false, videoAsSong = true, onPhone = false, songKnown = false))
        assertTrue("no picture with the switch on", PlayerConnection.videoAudioOnly(showVideoSwitch = true, everywhere = false, shuffle = false, videoAsSong = true, noVideoOnData = false))
    }

    @Test fun withTheSwitchOffTheVideoShowsAsBefore() {
        assertFalse("its picture stays", PlayerConnection.videoAudioOnly(showVideoSwitch = true, everywhere = false, shuffle = false, videoAsSong = false, noVideoOnData = false))
    }

    @Test fun aShuffledStartSwapsOnlyWithTheSwitchOrSongsEverywhere() {
        assertTrue(PlayerConnection.playsAsItself(video, shuffle = true, everywhere = false, videoAsSong = false, onPhone = false, songKnown = false))
        assertFalse(PlayerConnection.playsAsItself(video, shuffle = true, everywhere = false, videoAsSong = true, onPhone = false, songKnown = false))
        assertFalse(PlayerConnection.playsAsItself(video, shuffle = true, everywhere = true, videoAsSong = false, onPhone = false, songKnown = false))
    }

    @Test fun songsLiveStreamsAndEpisodesStayAsTheyAre() {
        assertTrue(PlayerConnection.playsAsItself(song, false, false, true, false, false))
        assertTrue(PlayerConnection.playsAsItself(video.copy(isLive = true), false, false, true, false, false))
        assertTrue(PlayerConnection.playsAsItself(video.copy(isEpisode = true), false, false, true, false, false))
        // A video on the phone with no known song plays from its file.
        assertTrue(PlayerConnection.playsAsItself(video, false, false, true, onPhone = true, songKnown = false))
    }
}
