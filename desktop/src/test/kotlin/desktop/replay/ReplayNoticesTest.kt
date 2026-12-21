package desktop.replay

import android.content.MemoryPrefs
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.BehaviorPrefs
import desktop.data.DesktopDatabase
import desktop.replay.ui.SharePicture
import desktop.replay.ui.ShareCard
import desktop.replay.ui.SummaryCard
import desktop.replay.ui.recapKey
import com.prism.music.ui.screens.replayGradient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.time.YearMonth
import javax.imageio.ImageIO

/** Replay's notices (the phone's days and settings), their links, and the share pictures. */
class ReplayNoticesTest {
    @get:Rule val tmp = TemporaryFolder()
    private var db: DesktopDatabase? = null
    @After fun close() { db?.close() }

    private class Told : ReplayNotices {
        val links = ArrayList<String>()
        override fun post(title: String, text: String, link: String) { assertTrue(title.isNotBlank() && text.isNotBlank()); links += link }
    }

    private fun clock(now: Long, settings: AppSettings, told: Told, prefs: MemoryPrefs = MemoryPrefs()): Pair<ReplayNoticeClock, MemoryPrefs> {
        val d = db ?: ReplayFixtures.seeded(tmp.root, until = ReplayFixtures.at(2026, 12, 5, 12)).also { db = it }
        val replay = ReplayFixtures.replay(d, tmp.root, now)
        return ReplayNoticeClock(replay, { settings }, told, prefs) to prefs
    }

    private val on = AppSettings(rewindNotification = true, behavior = BehaviorPrefs(recapNotify = true))

    @Test fun rewindIsToldOnceFromTheFirstOfDecemberAtTen() = runBlocking {
        val told = Told()
        val (early, prefs) = clock(ReplayFixtures.at(2026, 12, 1, 9, 59), on, told)
        assertEquals(emptyList<String>(), early.check())
        val (atTen, _) = clock(ReplayFixtures.at(2026, 12, 1, 10, 0), on, told, prefs)
        assertEquals(listOf(ReplayLinks.rewind(2026)), atTen.check())
        // Not again, even after a restart (kept in prefs).
        val (later, _) = clock(ReplayFixtures.at(2026, 12, 3, 12), on, told, prefs)
        assertTrue(ReplayLinks.rewind(2026) !in later.check())
        assertEquals(1, told.links.count { it == ReplayLinks.rewind(2026) })
    }

    @Test fun novembersRecapWaitsForTheSecondOfDecemberAndBothFollowTheirSettings() = runBlocking {
        val told = Told()
        val (first, prefs) = clock(ReplayFixtures.at(2026, 12, 1, 12), on, told)
        assertEquals(listOf(ReplayLinks.rewind(2026)), first.check())
        val (second, _) = clock(ReplayFixtures.at(2026, 12, 2, 10, 0), on, told, prefs)
        assertEquals(listOf("prism://recap/2026-11"), second.check())
        // Off: nothing.
        val off = AppSettings(rewindNotification = false, behavior = BehaviorPrefs(recapNotify = false))
        val quiet = Told()
        val (c, _) = clock(ReplayFixtures.at(2026, 12, 2, 12), off, quiet)
        assertEquals(emptyList<String>(), c.check())
        assertTrue(quiet.links.isEmpty())
    }

    @Test fun aRecapIsToldOnlyInItsMonthsFirstWeek() = runBlocking {
        val told = Told()
        val (oct, prefs) = clock(ReplayFixtures.at(2026, 11, 1, 10, 5), on, told)
        assertEquals(listOf("prism://recap/2026-10"), oct.check())
        val (late, _) = clock(ReplayFixtures.at(2026, 11, 20, 12), on, Told(), MemoryPrefs())
        assertEquals(emptyList<String>(), late.check())
        assertEquals(1, told.links.size)
        assertTrue(prefs.getString("told_recap_month", null) == "2026-10")
    }

    @Test fun linksOpenTheirStory() {
        assertEquals("y2026", ReplayLinks.periodOf(ReplayLinks.rewind(2026)))
        assertEquals("m2026-10", ReplayLinks.periodOf("prism://recap/2026-11"))
        assertEquals(recapKey(YearMonth.of(2026, 11)), ReplayLinks.periodOf("prism://recap/2026-11"))
        assertNull(ReplayLinks.periodOf(ReplayLinks.REPLAY))
        assertNull(ReplayLinks.periodOf("prism://recap/nonsense"))
    }

    @Test fun theSharePictureIsAPortraitPngAndItsNameIsSafe() {
        val png = SharePicture.render { ShareCard(replayGradient(), "Prism", "Made-up title", "Made-up subtitle") { SummaryCard(ReplayFixtures.everySlide()) } }
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), png.copyOf(4))
        val img = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(1080, img.width)
        assertEquals(1350, img.height)
        // Not one flat color: the card drew something.
        val colors = (0 until 20).map { img.getRGB(img.width * it / 20, img.height / 2) }.toSet()
        assertTrue(colors.size > 1)
        assertEquals("Rewind 2026 my clock.png", SharePicture.fileName("Rewind 2026: my/clock?"))
        assertEquals("Prism.png", SharePicture.fileName("  "))
    }
}
