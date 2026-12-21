package desktop.app

import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.data.PlayHistory
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Quitting Prism: everything closed in an order that loses nothing (desktop.app.AppShutdown). */
class AppShutdownTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun theOrderIsSignInBackgroundPlayerHistoryDatabaseThenTheLock() {
        val done = mutableListOf<String>()
        val s = AppShutdown(database = { done += "database" }, lock = { done += "lock" }, log = {})
        s.signIn.set { done += "sign-in" }
        s.background.set { done += "background" }
        s.player.set { done += "player" }
        s.history.set { done += "history" }
        s.run()
        s.run() // once only (the shutdown hook comes after)
        assertEquals(listOf("sign-in", "background", "player", "history", "database", "lock"), done)
    }

    /** desktop/spotify-web: a sign-in's browser is ended after the background work stops, before the player and the database. */
    @Test
    fun theSignInBrowsersAreEndedAfterTheBackgroundWork() {
        val done = mutableListOf<String>()
        val s = AppShutdown(database = { done += "database" }, lock = { done += "lock" }, log = {}, browsers = { done += "browsers" })
        s.background.set { done += "background" }
        s.player.set { done += "player" }
        s.run()
        assertEquals(listOf("background", "browsers", "player", "database", "lock"), done)
    }

    /** The background work is stopped and waited for (briefly) before the database closes. */
    @Test
    fun theBackgroundWorkIsStoppedAndWaitedFor() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val finished = AtomicBoolean(false)
        val started = CountDownLatch(1)
        scope.launch {
            try { started.countDown(); delay(60_000) } finally { withContext(NonCancellable) { delay(100); finished.set(true) } }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        AppShutdown.stopScope(scope).close()
        assertTrue("waited for it to wind up", finished.get())
        assertFalse(scope.isActive)
        // Work that won't stop isn't waited for long.
        val stuck = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        stuck.launch { withContext(NonCancellable) { delay(30_000) } }
        val t = System.nanoTime()
        AppShutdown.stopScope(stuck, waitMs = 200).close()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 5_000)
    }

    @Test
    fun aStepThatFailsDoesntStopTheRest() {
        val done = mutableListOf<String>()
        val problems = mutableListOf<String>()
        val s = AppShutdown(database = { done += "database" }, lock = { done += "lock" }, log = { problems += it })
        s.player.set { error("the sound device went away") }
        s.history.set { done += "history" }
        s.run()
        assertEquals(listOf("history", "database", "lock"), done)
        assertTrue(problems.single(), "stop the player" in problems.single())
    }

    /** The song still on is saved before the database closes, and the lock is let go only after that. */
    @Test
    fun theSongStillOnIsSavedBeforeTheLockGoes() {
        val file = File(tmp.root, "prism.db")
        val db = DesktopDatabase.open(file)
        var clock = 0L
        val history = PlayHistory(db, elapsedMs = { clock })
        val song = Song(id = "on", title = "Made-up song still on", artists = emptyList(), durationSec = 200)
        history.onState(PlayerState(queue = listOf(song), index = 0, playing = true, durationMs = 200_000, playKey = 1))
        clock += 30_000
        var databaseClosedFirst = false
        val s = AppShutdown(db, lock = {
            databaseClosedFirst = runCatching { db.write { } }.isFailure
        }, log = {})
        s.history.set(history)
        s.run()
        assertTrue("the lock went before the database was closed", databaseClosedFirst)
        DesktopDatabase.open(file).use { again ->
            assertEquals(listOf("on" to 30_000L), runBlocking { again.db.plays().eventsSince(0) }.map { it.songId to it.playedMs })
        }
    }
}
