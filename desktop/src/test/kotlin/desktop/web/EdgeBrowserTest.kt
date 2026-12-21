package desktop.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Starting and ending the sign-in browser (F4) with a made-up process in place of Edge: no browser ever starts. */
class EdgeBrowserTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A process that runs until it is destroyed. */
    class FakeProcess : Process() {
        @Volatile var running = true
        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getInputStream(): InputStream = InputStream.nullInputStream()
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()
        override fun waitFor(): Int { while (running) Thread.sleep(10); return 0 }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            val end = System.nanoTime() + unit.toNanos(timeout)
            while (running && System.nanoTime() < end) Thread.sleep(10)
            return !running
        }
        override fun exitValue(): Int = if (running) throw IllegalThreadStateException() else 0
        override fun destroy() { running = false }
        override fun destroyForcibly(): Process = apply { running = false }
        override fun isAlive(): Boolean = running
    }

    private val profiles get() = File(tmp.root, "web")
    private val started = mutableListOf<FakeProcess>()

    private fun profileOf(args: List<String>) = File(args.first { it.startsWith("--user-data-dir=") }.removePrefix("--user-data-dir="))

    /** Edge that never says its DevTools port ([answers] false), or says one at once. */
    private fun browser(answers: Boolean) = EdgeBrowser(profiles, find = { File("C:\\made-up\\msedge.exe") }, startMs = 10_000, launch = { args ->
        val dir = profileOf(args)
        File(dir, "Default").mkdirs()
        File(dir, "Default/Cookies").writeText("MADEUP-PROFILE-COOKIE")
        if (answers) File(dir, "DevToolsActivePort").writeText("9\n/devtools/browser/made-up\n")
        FakeProcess().also { started += it }
    })

    @After fun endAll() = EdgeBrowser.killAll()

    @Test fun aCancelWhileStartingEndsTheBrowserAndDeletesItsProfile() = runBlocking<Unit> {
        val b = browser(answers = false)
        val opening = launch(Dispatchers.IO) { b.open(visible = true) }
        while (started.isEmpty()) delay(10)
        delay(100)
        opening.cancelAndJoin()
        assertFalse(started.single().isAlive, "no Edge left running")
        assertEquals(emptyList(), profiles.listFiles().orEmpty().toList(), "no profile (cookies) left on disk")
    }

    @Test fun aBrowserThatNeverAnswersIsEndedToo() = runBlocking<Unit> {
        val b = EdgeBrowser(profiles, find = { File("x") }, startMs = 200, launch = { args -> profileOf(args).mkdirs(); FakeProcess().also { started += it } })
        assertNull(b.open(visible = false))
        assertFalse(started.single().isAlive)
        assertEquals(emptyList(), profiles.listFiles().orEmpty().toList())
    }

    @Test fun prismsExitEndsEveryOpenWindowAndDeletesItsProfile() = runBlocking<Unit> {
        val b = browser(answers = true)
        val w = assertNotNull(b.open(visible = true))
        assertEquals(1, EdgeBrowser.openCount)
        assertTrue(w.alive)
        EdgeBrowser.killAll()
        assertFalse(started.single().isAlive)
        assertEquals(0, EdgeBrowser.openCount)
        assertEquals(emptyList(), profiles.listFiles().orEmpty().toList())
    }

    @Test fun cleaningWaitsForNoWindowAndThenDeletesLeftProfiles() = runBlocking<Unit> {
        File(profiles, "pcrash01/Default").mkdirs()
        val b = browser(answers = true)
        val w = assertNotNull(b.open(visible = false))
        // The crash's profile went before the first start; this window's own stays while it's open.
        assertFalse(File(profiles, "pcrash01").exists())
        assertFalse(b.clean(), "never while a window is open")
        assertEquals(1, profiles.listFiles()!!.size)
        val t = async(Dispatchers.IO) { w.close() }
        t.await()
        assertTrue(b.clean())
        assertEquals(emptyList(), profiles.listFiles().orEmpty().toList())
    }
}
