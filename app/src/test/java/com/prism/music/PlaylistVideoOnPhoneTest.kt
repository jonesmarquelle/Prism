package com.prism.music

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.meta.PairSource
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * 1.8.9.5 check (battery run, 9 Dec): I238 started a music video "on the phone" as itself, skipping the 4 s song
 * lookup. A stream the player has fully cached counts as on the phone, so a playlist's music video that had played
 * once came back as the video (its own artists, not the song's) every later time, where 1.8.9 played its song.
 * A song already known for the video needs no network, so it still plays in the video's place; with none known, the
 * video on the phone starts at once as I238 meant.
 */
@RunWith(RobolectricTestRunner::class)
class PlaylistVideoOnPhoneTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest")
    private val video = Song("vid1", "A song (Official Video)", listOf(ArtistRef("One")), isVideo = true)
    private val song = Song("song1", "A song", listOf(ArtistRef("One"), ArtistRef("Two")))

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    /** The phone online (a network with internet) or offline (none), as NetworkState reads it (AndroidAutoResumeTest's way). */
    private fun online(on: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(cm)
        if (!on) { shadow.setDefaultNetworkActive(false); shadow.setActiveNetworkInfo(null); return }
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadow.setNetworkCapabilities(cm.activeNetwork, caps)
    }

    /** Puts [key]'s whole stream in the player's cache, as a song played to the end (or read ahead) leaves it. */
    private fun SimpleCache.putWhole(key: String, len: Long = 4096) {
        val hole = startReadWrite(key, 0, len)
        val f = startFile(key, 0, len)
        f.writeBytes(ByteArray(len.toInt()) { 7 })
        commitFile(f, len)
        releaseHoleSpan(hole)
        applyContentMetadataMutations(key, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, len) })
    }

    /** The first queued id, once the queue has started (the song lookup runs off the tap). */
    private fun firstQueued(): String? {
        val end = System.currentTimeMillis() + 10_000
        while (player.mediaItemCount == 0 && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        return if (player.mediaItemCount == 0) null else player.getMediaItemAt(0).mediaId
    }

    @Test fun aCachedVideoWithAKnownSongPlaysAsTheSong() {
        c.playerCache.putWhole(c.songCacheKey(video.id))
        assertTrue("the video counts as on the phone", c.availableOffline(video.id))
        c.plays.learn(video.id, song, PairSource.VIDEO_MATCH)
        online(true)
        c.player.playQueue(listOf(video, Song("s2", "Next")), 0, playlist)
        assertEquals("the song known for the video plays in its place, as in 1.8.9", song.id, firstQueued())
    }

    @Test fun offlineTheKnownSongTakesOverOnlyWhenItIsOnThePhoneToo() {
        c.playerCache.putWhole(c.songCacheKey(video.id))
        c.plays.learn(video.id, song, PairSource.VIDEO_MATCH)
        online(false)
        c.player.playQueue(listOf(video, Song("s2", "Next")), 0, playlist)
        assertEquals("offline, the video on the phone plays, not a song that isn't", video.id, firstQueued())
    }

    @Test fun aCachedVideoWithNoKnownSongStartsAtOnceAsItself() {
        online(true)
        c.playerCache.putWhole(c.songCacheKey(video.id))
        c.player.playQueue(listOf(video, Song("s2", "Next")), 0, playlist)
        // I238: no lookup to wait for, so the queue is there straight away.
        assertEquals("the video on the phone starts at once", video.id, player.mediaItemCount.takeIf { it > 0 }?.let { player.getMediaItemAt(0).mediaId })
    }
}
