package com.prism.music

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prism.music.data.spotify.KeystoreBox
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * I368 (1.9.0): the Discord sign-in is sealed with the real Android Keystore under a key of its own. On a device (the unit
 * tests have no Keystore): it round-trips, the sealed text holds nothing of the token, and forgetting Spotify's key leaves
 * Discord's working (and the other way round).
 */
@RunWith(AndroidJUnit4::class)
class KeystoreBoxDeviceTest {
    private val spotify = KeystoreBox(KeystoreBox.ALIAS + "_test")
    private val discord = KeystoreBox(KeystoreBox.DISCORD_ALIAS + "_test")

    @After fun end() { spotify.forget(); discord.forget() }

    @Test fun discordsSignInRoundTripsAndIsntReadable() {
        val token = "mfa.device-test-token-1234567890"
        val sealed = discord.seal(token)
        assertFalse(token in sealed)
        assertEquals(token, discord.open(sealed))
    }

    @Test fun eachServiceForgetsAlone() {
        val d = discord.seal("discord-token")
        val s = spotify.seal("spotify-token")
        spotify.forget()
        assertEquals("discord-token", discord.open(d))
        assertNull(spotify.open(s))
        discord.forget()
        assertNull(discord.open(d))
    }
}
