package com.prism.music

import androidx.test.core.app.ApplicationProvider
import com.prism.music.playback.DiscordPresence
import com.prism.music.ui.screens.settings.discordValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * #597: a gateway that can't be reached used to leave "Connecting to Discord…" on for ever, retrying without end.
 * After three failed tries Prism stops, says why (the network, or what Discord answered) and offers Try again.
 * Only this computer's own ports are used: one nothing listens on, one that answers like a blocked gateway.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DiscordGiveUpTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @After fun end() = scope.cancel()

    private fun presence(url: String, apiBase: String = "https://discord.com/api/v9") =
        DiscordPresence(context, OkHttpClient(), scope, gatewayUrl = url, backoffMs = { 10L }, apiBase = apiBase, box = DiscordTokenSealTest.PlainBox).apply {
        signIn("test-token")
        setEnabled(true)
    }

    private fun waitFor(p: DiscordPresence, state: DiscordPresence.State, ms: Long = 15_000) {
        val until = System.currentTimeMillis() + ms
        while (p.state.value != state && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(state, p.state.value)
    }

    /** A port nothing listens on: every try is refused. */
    private fun deadPort(): Int = ServerSocket(0).use { it.localPort }

    @Test fun anUnreachableGatewayStopsAfterThreeTries() {
        val p = presence("ws://127.0.0.1:${deadPort()}/")
        waitFor(p, DiscordPresence.State.FAILED)
        val f = p.failure.value!!
        assertNull(f.closeCode)
        assertNull(f.httpCode)
        assertEquals(tr(R.string.discord_failed_network), discordValue(signedIn = true, on = true, state = p.state.value, user = "mina", failure = f))
    }

    @Test fun aRefusedHandshakeSaysWhatDiscordAnswered() {
        val tries = AtomicInteger()
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { s ->
                    tries.incrementAndGet()
                    s.getInputStream().read(ByteArray(4096))
                    s.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    s.getOutputStream().flush()
                }
            }
        }
        try {
            val p = presence("ws://127.0.0.1:${server.localPort}/")
            waitFor(p, DiscordPresence.State.FAILED)
            assertEquals(403, p.failure.value!!.httpCode)
            Thread.sleep(300)
            assertEquals("three tries, then no more", 3, tries.get())
            assertTrue(discordValue(true, true, p.state.value, null, p.failure.value).contains("403"))

            // Try again starts afresh: three more tries.
            p.tryAgain()
            waitFor(p, DiscordPresence.State.FAILED)
            Thread.sleep(300)
            assertEquals(6, tries.get())
        } finally {
            server.close()
        }
    }

    @Test fun turningItOffClearsTheFailure() {
        val p = presence("ws://127.0.0.1:${deadPort()}/")
        waitFor(p, DiscordPresence.State.FAILED)
        p.setEnabled(false)
        assertEquals(DiscordPresence.State.OFF, p.state.value)
    }

    /**
     * 1.8.9 (I101, #597's diagnostics had no Discord line at all): each try, the failure and the giving up go into the
     * playback diagnostics, and the session token never does.
     */
    @Test fun eachTryAndTheGivingUpAreInTheDiagnosticsWithoutTheToken() {
        val log = java.io.File(context.filesDir, "diagnostics/audio.log")
        log.delete()
        com.prism.music.playback.AudioDiagnostics.init(context)
        com.prism.music.playback.AudioDiagnostics.setEnabled(true) { "test" }
        try {
            val p = presence("ws://127.0.0.1:${deadPort()}/")
            waitFor(p, DiscordPresence.State.FAILED)
            val until = System.currentTimeMillis() + 5_000
            while (!(log.takeIf { it.exists() }?.readText().orEmpty().contains("gave up")) && System.currentTimeMillis() < until) Thread.sleep(20)
            val lines = log.readText().lines().filter { "[discord]" in it }
            assertEquals(lines.joinToString("\n"), 3, lines.count { "connecting (try" in it })
            assertEquals(lines.joinToString("\n"), 3, lines.count { "connection failed: " in it })
            assertTrue(lines.joinToString("\n"), lines.last().contains("gave up after 3 tries"))
            assertTrue("the token is never written", lines.none { "test-token" in it })
        } finally {
            com.prism.music.playback.AudioDiagnostics.setEnabled(false) { "" }
        }
    }

    /** One server run for [answer]: it answers every request with that HTTP reply (or, null, hangs up). */
    private fun coverLog(answer: String?): List<String> {
        val log = java.io.File(context.filesDir, "diagnostics/audio.log")
        log.delete()
        com.prism.music.playback.AudioDiagnostics.init(context)
        com.prism.music.playback.AudioDiagnostics.setEnabled(true) { "test" }
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { s ->
                    s.getInputStream().read(ByteArray(4096))
                    if (answer != null) { s.getOutputStream().write(answer.toByteArray()); s.getOutputStream().flush() }
                }
            }
        }
        try {
            val p = presence("ws://127.0.0.1:${deadPort()}/", "http://127.0.0.1:${server.localPort}")
            p.show(com.prism.music.data.model.Song(id = "s1", title = "Song", thumbnail = "https://example.com/cover.jpg?secret=abc"), true, 0, 200_000)
            val until = System.currentTimeMillis() + 5_000
            fun covers() = log.takeIf { it.exists() }?.readText().orEmpty().lines().filter { "[discord]" in it && "cover" in it }
            while (covers().isEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
            Thread.sleep(400)
            return covers()
        } finally {
            server.close()
            com.prism.music.playback.AudioDiagnostics.setEnabled(false) { "" }
        }
    }

    /** I286 (1.8.9.6): a cover Discord refuses used to leave no trace; now one line with the code, and nothing secret. */
    @Test fun aCoverRefusedWithHttp400IsOneLineInTheLog() {
        val lines = coverLog("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
        assertEquals(lines.joinToString("\n"), 1, lines.size)
        assertTrue(lines[0], "HTTP 400" in lines[0])
        assertTrue(lines[0], "test-token" !in lines[0] && "example.com" !in lines[0] && "secret" !in lines[0])
    }

    @Test fun aCoverRequestThatThrowsIsOneLineWithTheClassOnly() {
        val lines = coverLog(null)
        assertEquals(lines.joinToString("\n"), 1, lines.size)
        assertTrue(lines[0], "Exception" in lines[0])
        assertTrue(lines[0], "test-token" !in lines[0] && "example.com" !in lines[0] && "127.0.0.1" !in lines[0])
    }

    @Test fun theFailedLinesSayTheirReason() {
        assertEquals(tr(R.string.discord_failed_code, 4000), discordValue(true, true, DiscordPresence.State.FAILED, null, DiscordPresence.Failure(closeCode = 4000)))
        assertEquals(tr(R.string.discord_failed_http, 429), discordValue(true, true, DiscordPresence.State.FAILED, null, DiscordPresence.Failure(httpCode = 429)))
    }
}
