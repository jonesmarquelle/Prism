package com.prism.music

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.spotify.KeystoreBox
import com.prism.music.data.spotify.TokenBox
import com.prism.music.playback.DiscordPresence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket

/**
 * I368 (1.9.0, a public post in r/YouTubeMusicClients): Prism kept the Discord sign-in as plain text in its `discord`
 * prefs file. It's sealed now, like Spotify's tokens: the Android Keystore under a key of its own, never written plain,
 * and a plain one from an older Prism is sealed (and the plain copy removed) the first time it's read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DiscordTokenSealTest {
    /** "Sealed" by reversing, plainly enough to check the sign-in is never stored as it is. */
    object PlainBox : TokenBox {
        override fun seal(plain: String) = "sealed:" + plain.reversed()
        override fun open(sealed: String) = sealed.removePrefix("sealed:").reversed()
    }

    /** A box whose key is gone (the file restored onto another phone): nothing opens. */
    object LostKeyBox : TokenBox {
        override fun seal(plain: String) = "sealed:" + plain.reversed()
        override fun open(sealed: String): String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val prefs get() = context.getSharedPreferences("discord", Context.MODE_PRIVATE)

    @Before fun clean() { prefs.edit().clear().commit() }
    @After fun end() = scope.cancel()

    /** A port nothing listens on, so enabling it reads the sign-in and fails to connect, touching nothing outside. */
    private fun deadGateway() = "ws://127.0.0.1:${ServerSocket(0).use { it.localPort }}/"

    private fun presence(box: TokenBox) = DiscordPresence(context, OkHttpClient(), scope, gatewayUrl = deadGateway(), backoffMs = { 10L }, box = box)

    private fun until(ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok() && System.currentTimeMillis() < end) Thread.sleep(20)
    }

    private fun fileText() = File(context.applicationInfo.dataDir, "shared_prefs/discord.xml").let { if (it.exists()) it.readText() else "" } +
        prefs.all.values.joinToString(" ")

    @Test fun aSignInIsNeverWrittenPlain() {
        val p = presence(PlainBox)
        p.signIn("mfa.secret-discord-token")
        assertTrue(p.signedIn)
        assertNull(prefs.getString(DiscordPresence.PLAIN, null))
        assertEquals(PlainBox.seal("mfa.secret-discord-token"), prefs.getString(DiscordPresence.SEALED, null))
        assertFalse("mfa.secret-discord-token" in fileText())
    }

    @Test fun anOlderPrismsPlainSignInIsSealedAtItsFirstRead() {
        prefs.edit().putString(DiscordPresence.PLAIN, "old-plain-token").commit()
        val p = presence(PlainBox)
        assertTrue("still signed in after the update", p.signedIn)
        p.setEnabled(true) // connecting reads the sign-in
        until { prefs.getString(DiscordPresence.PLAIN, null) == null }
        assertNull(prefs.getString(DiscordPresence.PLAIN, null))
        assertEquals(PlainBox.seal("old-plain-token"), prefs.getString(DiscordPresence.SEALED, null))
        assertTrue(p.signedIn)
        assertFalse("old-plain-token" in fileText())
    }

    /** 1.9.0 check P4: with presence off nothing ever read the sign-in, so an older Prism's stayed plain for good. */
    @Test fun anOlderPrismsPlainSignInIsSealedAtStartUpWithPresenceOffAndOffTheMainThread() {
        prefs.edit().putString(DiscordPresence.PLAIN, "old-plain-token").commit()
        val sealedOn = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val p = presence(object : TokenBox {
            override fun seal(plain: String): String { sealedOn += Thread.currentThread(); return PlainBox.seal(plain) }
            override fun open(sealed: String) = PlainBox.open(sealed)
        })
        until { prefs.getString(DiscordPresence.PLAIN, null) == null }
        assertNull(prefs.getString(DiscordPresence.PLAIN, null))
        assertEquals(PlainBox.seal("old-plain-token"), prefs.getString(DiscordPresence.SEALED, null))
        assertTrue(p.signedIn)
        assertEquals("sealed once", 1, sealedOn.size)
        assertFalse("off the main thread", sealedOn.single() == Thread.currentThread())
        assertEquals("nothing connects", DiscordPresence.State.OFF, p.state.value)
    }

    /** Sealing fails, or what it made doesn't open again: the plain sign-in stays, so nobody is signed out by it. */
    @Test fun aSignInThatCantBeSealedAtStartUpIsKept() {
        val failing = object : TokenBox {
            override fun seal(plain: String): String = error("no Keystore")
            override fun open(sealed: String): String? = null
        }
        for (box in listOf(failing, LostKeyBox)) {
            prefs.edit().clear().putString(DiscordPresence.PLAIN, "old-plain-token").commit()
            val p = presence(box)
            Thread.sleep(300)
            assertEquals("old-plain-token", prefs.getString(DiscordPresence.PLAIN, null))
            assertNull(prefs.getString(DiscordPresence.SEALED, null))
            assertTrue(p.signedIn)
        }
    }

    /** A read that fails (a passing Keystore error, or a key that's gone) never deletes the sign-in: nobody is signed out by it. */
    @Test fun aSignInThatDoesntOpenIsKeptAndNothingConnects() {
        prefs.edit().putString(DiscordPresence.SEALED, "sealed:xyz").commit()
        val p = presence(LostKeyBox)
        p.setEnabled(true)
        Thread.sleep(300)
        assertEquals("sealed:xyz", prefs.getString(DiscordPresence.SEALED, null))
        assertTrue(p.signedIn)
        assertEquals(DiscordPresence.State.OFF, p.state.value)
    }

    /** Two first reads at once (the settings collector and a new song's cover) seal an older plain sign-in once, and both get it. */
    @Test fun twoFirstReadsAtOnceSealOnce() {
        prefs.edit().putString(DiscordPresence.PLAIN, "old-plain-token").commit()
        val seals = java.util.concurrent.atomic.AtomicInteger()
        val counting = object : TokenBox {
            override fun seal(plain: String): String { seals.incrementAndGet(); Thread.sleep(50); return PlainBox.seal(plain) }
            override fun open(sealed: String) = PlainBox.open(sealed)
        }
        val p = presence(counting)
        val read = DiscordPresence::class.java.getDeclaredMethod("token").apply { isAccessible = true }
        val got = java.util.Collections.synchronizedList(mutableListOf<Any?>())
        val threads = List(4) { Thread { got += read.invoke(p) } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(listOf("old-plain-token", "old-plain-token", "old-plain-token", "old-plain-token"), got.toList())
        assertEquals(1, seals.get())
        assertNull(prefs.getString(DiscordPresence.PLAIN, null))
    }

    @Test fun signingOutForgetsTheSignIn() {
        val p = presence(PlainBox)
        p.signIn("t")
        p.signOut()
        assertFalse(p.signedIn)
        assertTrue(prefs.all.isEmpty())
    }

    /** The app's own box is the Keystore one, under Discord's own key, so Disconnect Spotify can't take Discord's key with it. */
    @Test fun theAppSealsWithTheKeystoreUnderDiscordsOwnKey() {
        assertNotEquals(KeystoreBox.ALIAS, KeystoreBox.DISCORD_ALIAS)
        val src = File("src/main/java/com/prism/music/playback/DiscordPresence.kt").readText()
        assertTrue("KeystoreBox(com.prism.music.data.spotify.KeystoreBox.DISCORD_ALIAS)" in src)
        val container = File("src/main/java/com/prism/music/AppContainer.kt").readText()
        assertTrue("DiscordPresence(app, http, scope)" in container)
    }
}
