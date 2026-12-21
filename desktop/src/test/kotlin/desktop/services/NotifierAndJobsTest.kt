package desktop.services

import com.prism.music.data.prefs.AppSettings
import desktop.test.TestSettings
import desktop.ui.state.Route
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotifierAndJobsTest {
    private val shown = mutableListOf<Pair<String, String>>()

    private fun notifier(s: AppSettings, clock: () -> Long = { 1_000L }) =
        DesktopNotifier({ s }, clock).also { it.show = { t, x -> shown += t to x } }

    @Test fun eachKindFollowsThePhonesSwitch() {
        val off = AppSettings().let { it.copy(releaseNotifications = false, rewindNotification = false, behavior = it.behavior.copy(recapNotify = false, milestoneNotify = false)) }
        val on = AppSettings().let { it.copy(releaseNotifications = true, rewindNotification = true, behavior = it.behavior.copy(recapNotify = true, milestoneNotify = true)) }
        for (k in listOf(NoticeKind.NEW_RELEASES, NoticeKind.REWIND, NoticeKind.RECAP, NoticeKind.MILESTONE)) {
            assertFalse(k.allowedBy(off), "$k off")
            assertTrue(k.allowedBy(on), "$k on")
        }
        // The recap and milestones are off on a new install, as on the phone; the kinds without a switch always show.
        assertFalse(NoticeKind.RECAP.allowedBy(AppSettings()))
        assertFalse(NoticeKind.MILESTONE.allowedBy(AppSettings()))
        assertTrue(NoticeKind.CONNECT.allowedBy(off))

        assertFalse(notifier(off).notify(NoticeKind.MILESTONE, "Made-up milestone", "100 hours"))
        assertTrue(shown.isEmpty())
        assertTrue(notifier(on).notify(NoticeKind.MILESTONE, "Made-up milestone", "100 hours"))
        assertEquals(listOf("Made-up milestone" to "100 hours"), shown)
    }

    @Test fun withoutATrayNothingShows() {
        val n = DesktopNotifier({ AppSettings() })
        assertFalse(n.notify(NoticeKind.CONNECT, "Pairing code", "123 456"))
    }

    @Test fun theSameNotificationIsntShownTwiceInAWhile() {
        var t = 0L
        val n = notifier(AppSettings(), { t })
        assertTrue(n.notify(NoticeKind.CONNECT, "A", "b"))
        t = 60_000
        assertFalse(n.notify(NoticeKind.CONNECT, "A", "b"))
        assertTrue(n.notify(NoticeKind.CONNECT, "A", "another"))
        t = 11 * 60_000
        assertTrue(n.notify(NoticeKind.CONNECT, "A", "b"))
        assertEquals(3, shown.size)
    }

    @Test fun aClickOpensTheLinkOnceAndOnlySoonAfter() {
        var t = 0L
        val n = notifier(AppSettings(), { t })
        n.notify(NoticeKind.CONNECT, "A", "b", "prism://replay")
        assertEquals("prism://replay", n.takeLink())
        assertNull(n.takeLink())
        n.notify(NoticeKind.CONNECT, "C", "d", "prism://replay")
        t = 10 * 60_000
        assertNull(n.takeLink())
        assertEquals(Route.Replay, routeOf("prism://replay"))
        assertEquals(Route.Home, routeOf("prism://releases"))
        assertEquals(Route.Settings("accounts_sharing"), routeOf("prism://bring"))
        assertNull(routeOf("prism://somewhere-else"))
    }

    private fun store(): File = File(TestSettings.newDir(), "jobs.properties")

    @Test fun aDailyJobRunsOnceADayAcrossRestarts() = runBlocking {
        var now = 1_000_000L
        val f = store()
        var runs = 0
        val jobs = BackgroundJobs(f, { now }).apply { daily("recap") { runs++ } }
        assertEquals(listOf("recap"), jobs.runDue())
        now += 60 * 60_000
        assertEquals(emptyList(), jobs.runDue())
        // Prism opened again the same day: the time it ran was kept.
        val again = BackgroundJobs(f, { now }).apply { daily("recap") { runs++ } }
        assertEquals(emptyList(), again.runDue())
        now += BackgroundJobs.DAY_MS
        assertEquals(listOf("recap"), again.runDue())
        assertEquals(2, runs)
    }

    @Test fun aFailedJobIsTriedAgainLaterAndOthersStillRun() = runBlocking {
        var now = 0L
        var fail = true
        var other = 0
        val jobs = BackgroundJobs(store(), { now }, retryMs = 10 * 60_000L).apply {
            daily("flaky") { if (fail) throw IOException("offline") }
            every("other", 60 * 60_000L) { other++ }
        }
        assertEquals(listOf("other"), jobs.runDue())
        now += 5 * 60_000
        assertEquals(emptyList(), jobs.runDue())
        fail = false
        now += 6 * 60_000
        assertEquals(listOf("flaky"), jobs.runDue())
        assertEquals(1, other)
        assertEquals(now, jobs.lastRunOf("flaky"))
    }

    @Test fun aClockSetBackStillRunsJobs() = runBlocking {
        var now = 10 * BackgroundJobs.DAY_MS
        val jobs = BackgroundJobs(store(), { now }).apply { daily("d") {} }
        jobs.runDue()
        now -= BackgroundJobs.DAY_MS
        assertEquals(listOf("d"), jobs.runDue())
    }

    @Test fun replaysNoticesGoOutUnderTheirOwnKind() {
        val seen = mutableListOf<Pair<NoticeKind, String?>>()
        val notices = replayNotices { kind, _, _, link -> seen += kind to link; true }
        notices.post("Your Rewind is ready", "Made-up text", desktop.replay.ReplayLinks.rewind(2026))
        notices.post("Your November", "Made-up text", "prism://recap/2026-11")
        notices.post("100 hours", "Made-up text", desktop.replay.ReplayLinks.REPLAY)
        assertEquals<List<Pair<NoticeKind, String?>>>(
            listOf(NoticeKind.REWIND to "prism://rewind/2026", NoticeKind.RECAP to "prism://recap/2026-11", NoticeKind.MILESTONE to "prism://replay"),
            seen,
        )
        // Each opens Replay (the Rewind and recap with their story: Replay.open).
        seen.forEach { (_, link) -> assertEquals<desktop.ui.state.Route?>(desktop.ui.state.Route.Replay, routeOf(link!!)) }
    }
}
