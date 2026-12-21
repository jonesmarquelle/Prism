package com.prism.music

import android.content.Context
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.spotify.Spotify
import com.prism.music.data.spotify.SpotifyFeature
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.SpotifyTokens
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * I55 (1.8.9): "Also on mobile data" for the daily Spotify re-read (off by default).
 * On a metered network, a scheduled likes run skips re-reading (only places matched songs) when off,
 * and re-reads Spotify likes when on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SpotifyMobileDataTest {
    private val app = RuntimeEnvironment.getApplication()
    private val made = lazy { AppContainer(app) }
    private val c by made

    @Before fun reset() {
        runBlocking { c.settings.editNow { it.clear() } }
        app.getSharedPreferences(SpotifyStore.AUTH_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(SpotifyStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun close() {
        runCatching { runBlocking { c.settings.editNow { it.clear() } } }
        app.getSharedPreferences(SpotifyStore.AUTH_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(SpotifyStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        made.closeAfterTest()
    }

    @Test fun defaultIsOffAndHelperGatesScheduledMeteredRuns() {
        assertFalse(AppSettings().behavior.spotifyMobileData)
        assertFalse(Spotify.dailyReReadAllowed(scheduled = true, unmetered = false, onMobileData = false))
        assertTrue(Spotify.dailyReReadAllowed(scheduled = true, unmetered = false, onMobileData = true))
        assertTrue(Spotify.dailyReReadAllowed(scheduled = true, unmetered = true, onMobileData = false))
        assertTrue(Spotify.dailyReReadAllowed(scheduled = false, unmetered = false, onMobileData = false))
    }

    @Test fun scheduledLikesOnMeteredNetworkFollowsSwitch() = runBlocking {
        // Seed connected + likes enabled before lazy c.spotify initializes (avoids AndroidKeyStore & WorkManager in Robolectric).
        app.getSharedPreferences(SpotifyStore.AUTH_PREFS, Context.MODE_PRIVATE)
            .edit().putString("access", "test-token").putBoolean("revoked", false).putString("user_id", "samr").commit()
        app.getSharedPreferences(SpotifyStore.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("on_likes", true).commit()
        var syncCalls = 0
        var placeCalls = 0
        c.spotify.runLikesSyncForTest = { syncCalls++ }
        c.spotify.runLikesPlaceForTest = { placeCalls++ }

        val now = 10_000_000_000L
        // Off by default: scheduled metered run skips re-read and only places matched songs.
        assertFalse(c.settings.current.behavior.spotifyMobileData)
        c.spotify.run(SpotifyFeature.LIKES, scheduled = true, unmetered = false, now = now)
        assertEquals(0, syncCalls)
        assertEquals(1, placeCalls)

        // Turned on: scheduled metered run re-reads Spotify likes.
        c.settings.setSpotifyMobileData(true)
        val deadline = System.currentTimeMillis() + 5_000
        while (!c.settings.current.behavior.spotifyMobileData && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(c.settings.current.behavior.spotifyMobileData)

        c.spotify.run(SpotifyFeature.LIKES, scheduled = true, unmetered = false, now = now)
        assertEquals(1, syncCalls)
        assertEquals(1, placeCalls)
    }
}
