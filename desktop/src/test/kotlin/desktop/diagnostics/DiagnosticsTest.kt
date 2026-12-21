package desktop.diagnostics

import com.prism.music.data.CheckStatus
import com.prism.music.data.SelfTest
import com.prism.music.data.SelfTestChecks
import com.prism.music.data.innertube.YouTubeSeen
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.AudioDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * B47 on the desktop: the diagnostics log (only while its switch is on, nothing personal in it), the crash log (the last
 * three, for every thread), Copy diagnostics' text, and the self-test's checks on this computer.
 */
class DiagnosticsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File

    @Before fun setUp() {
        dir = File(tmp.root, "diagnostics")
        AudioDiagnostics.init(dir)
    }

    @After fun tearDown() {
        AudioDiagnostics.setEnabled(false) { "" }
        AudioDiagnostics.flush()
    }

    @Test fun theLogIsKeptOnlyWhileItsSwitchIsOn() {
        AudioDiagnostics.log("track", "before the switch")
        AudioDiagnostics.flush()
        assertFalse(File(dir, AudioDiagnostics.LOG_NAME).exists())

        AudioDiagnostics.setEnabled(true) { "Computer: a made-up one" }
        AudioDiagnostics.log("track", "a made-up line")
        val text = AudioDiagnostics.text()
        assertTrue(text.contains("[start] Computer: a made-up one"))
        assertTrue(text.contains("[track] a made-up line"))
        assertFalse(text.contains("before the switch"))

        AudioDiagnostics.setEnabled(false) { "" }
        AudioDiagnostics.log("track", "after the switch")
        assertFalse(AudioDiagnostics.text().contains("after the switch"))
        assertTrue(AudioDiagnostics.text().contains("[stop]"))

        AudioDiagnostics.clear { "" }
        assertEquals("", AudioDiagnostics.text())
    }

    @Test fun noCookieTokenAddressOrLinkQueryReachesTheLog() {
        val said = listOf(
            "Cookie: SID=abc123; HSID=def456; SAPISID=ghi789",
            "Authorization: SAPISIDHASH 1700000000_deadbeef",
            "refresh token=ya29.made-up-token&next=1",
            "session_key: 0123456789abcdef",
            "signed in as someone.made-up@example.com",
            "GET https://rr1---sn-made-up.googlevideo.com/videoplayback?expire=1&ip=203.0.113.9&sig=AAA",
            """{"access_token": "ya29.json-secret", "session_key": "deadbeefjson"}""",
            "Bearer eyJhbGciOiJIUzI1NiJ9.madeup.sig",
            """failed reading C:\Users\AliceExample\AppData\Local\Prism\prism.db and /home/bobexample/file.txt""",
        ).map(AudioDiagnostics::scrub)
        val all = said.joinToString("\n")
        listOf(
            "abc123", "def456", "ghi789", "deadbeef", "ya29", "0123456789abcdef", "someone.made-up", "203.0.113.9", "sig=AAA",
            "json-secret", "deadbeefjson", "eyJhbGciOiJIUzI1NiJ9", "AliceExample", "bobexample",
        ).forEach {
            assertFalse("$it is in: $all", all.contains(it))
        }
        assertTrue(said[8].contains("""C:\Users\[user]\AppData"""))
        assertTrue(said[8].contains("/home/[user]/file.txt"))
        // What helps stays: where a request went, and plain words.
        assertTrue(said[5].startsWith("GET https://rr1---sn-made-up.googlevideo.com/videoplayback?"))
        assertEquals("a song started at 0:12", AudioDiagnostics.scrub("a song started at 0:12"))
        assertEquals("Prism Desktop 1.8.9.6", AudioDiagnostics.scrub("Prism Desktop 1.8.9.6"))
    }

    @Test fun crashesAreKeptThreeAtATimeNewestFirst() {
        var now = 1_000L
        val log = CrashLog(File(tmp.root, "crashes"), "1.8.9.6") { now }
        assertNull(log.lastAt())
        repeat(5) { n ->
            now = 1_000L + n
            log.write(Thread.currentThread(), IllegalStateException("made-up failure $n token=secret$n"))
        }
        assertEquals(CrashLog.KEEP, log.all().size)
        assertEquals(1_004L, log.lastAt())
        val text = log.text()
        assertTrue(text.indexOf("made-up failure 4") < text.indexOf("made-up failure 2"))
        assertFalse(text.contains("made-up failure 1"))
        assertFalse(text.contains("secret4"))
        assertTrue(text.contains("Prism Desktop 1.8.9.6"))
        log.clear()
        assertTrue(log.all().isEmpty())
    }

    @Test fun anUncaughtErrorIsWrittenAndTheHandlerBeforeStillRuns() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        var earlier: Throwable? = null
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, e -> earlier = e }
            val log = CrashLog(File(tmp.root, "crashes"), "1.8.9.6")
            log.install()
            val error = RuntimeException("made-up crash")
            val t = Thread({ throw error }, "made-up-thread")
            t.start(); t.join()
            assertEquals(error, earlier)
            assertTrue(log.text().contains("Thread: made-up-thread"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test fun copyDiagnosticsHoldsTheHeaderTheLogAndTheCrashesButNoAccount() {
        val s = AppSettings(accountName = "Made-up Name", accountEmail = "made.up@example.com", cookie = "SID=made-up")
        val header = DiagnosticsActions.about(s, "1.8.9.6", "Made-up Speakers")
        assertTrue(header.contains("Prism Desktop: 1.8.9.6"))
        assertTrue(header.contains("Output: Made-up Speakers"))
        listOf("Made-up Name", "made.up@example.com", "SID=made-up").forEach { assertFalse(header.contains(it)) }

        val crashes = CrashLog(File(tmp.root, "crashes"), "1.8.9.6")
        crashes.write(Thread.currentThread(), IllegalStateException("made-up crash"))
        val opened = ArrayList<File>()
        val actions = DiagnosticsActions(crashes, dir, { header }, openFolder = { opened += it; true })
        AudioDiagnostics.setEnabled(true, actions.header)
        AudioDiagnostics.log("track", "a made-up line")
        val report = actions.report()
        assertTrue(report.contains("Output: Made-up Speakers"))
        assertTrue(report.contains("[track] a made-up line"))
        assertTrue(report.contains("===== Crashes ====="))
        assertTrue(report.contains("made-up crash"))
        assertTrue(actions.open())
        assertEquals(listOf(dir), opened)
    }

    @Test fun theSelfTestRunsThePhonesChecksLessTheTwoAboutAndroid() = runBlocking {
        val checks = DesktopSelfTest.checks(FakeProbe())
        assertFalse(checks.any { it.key == SelfTestChecks.BATTERY || it.key == SelfTestChecks.NOTIFICATIONS })
        assertEquals(SelfTestChecks.checks(FakeProbe()).size - 2, checks.size)
        val rows = SelfTest(checks, Dispatchers.Default).run()
        assertTrue(rows.joinToString { "${it.check.key}=${it.result.status}" }, rows.all { it.result.status == CheckStatus.OK })

        // Offline: every check that goes out is skipped, the sound output is still looked at.
        val offline = SelfTest(DesktopSelfTest.checks(FakeProbe(online = false)), Dispatchers.Default).run()
        assertEquals(CheckStatus.PROBLEM, offline.first { it.check.key == SelfTestChecks.ONLINE }.result.status)
        assertEquals(CheckStatus.SKIPPED, offline.first { it.check.key == SelfTestChecks.STREAM }.result.status)
        assertEquals(CheckStatus.OK, offline.first { it.check.key == SelfTestChecks.OUTPUT }.result.status)
    }

    @Test fun aSilentPlayerIsTheOutputChecksProblem() = runBlocking {
        val rows = SelfTest(DesktopSelfTest.checks(FakeProbe(silent = true)), Dispatchers.Default).run()
        val output = rows.first { it.check.key == SelfTestChecks.OUTPUT }.result
        assertEquals(CheckStatus.PROBLEM, output.status)
        assertEquals("Made-up Speakers", output.detail)
    }

    private class FakeProbe(private val online: Boolean = true, private val silent: Boolean = false) : SelfTestChecks.Probe {
        override fun online() = online
        override suspend fun youtube() {}
        override fun signedIn() = true
        override fun signedInAt(): Long? = 1_700_000_000_000L
        override suspend fun accountSeen() = YouTubeSeen(true, null)
        override suspend fun streamLink() = SelfTestChecks.StreamLink("https://example.invalid/a", 251, 160, "WEB_REMIX")
        override suspend fun readStart(link: SelfTestChecks.StreamLink) = SelfTestChecks.Read(206, 20_000)
        override suspend fun solver() {}
        override suspend fun botAsked() = false
        override fun premium() = SelfTestChecks.Premium.GETTING
        override suspend fun lyrics() = true
        override fun output() = SelfTestChecks.Output("Made-up Speakers", silent)
        override fun backgroundAllowed() = false
        override fun notificationsAllowed() = false
    }
}
