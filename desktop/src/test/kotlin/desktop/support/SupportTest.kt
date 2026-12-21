package desktop.support

import android.content.FilePrefsContext
import android.content.pm.PackageManager
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.BehaviorPrefs
import com.prism.music.ui.support.SupportAsks
import com.prism.music.ui.support.SupportMarks
import com.prism.music.ui.support.Supporters
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * B48 on the desktop: the Supporters list is the phone's file as it ships, and the support asks follow the phone's rules
 * (a quiet first week from Prism's first run here, the Home card after 100 hours, each ask once, one a day, never with
 * "I've supported Prism").
 */
class SupportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val day = 86_400_000L
    private val start = 1_750_000_000_000L

    @After fun clock() {
        SupportMarks.testNow = null
        SupportMarks.testInstalledAt = null
    }

    @Test fun theSupportersListIsThePhonesFileAsItShips() {
        val phone = Supporters.parse(File("../app/src/main/assets/supporters.json").readText())!!
        val shipped = DesktopSupport.supporters()
        assertEquals(phone, shipped)
        assertFalse(shipped.isEmpty)
    }

    @Test fun prismsFirstRunHereIsKeptAndDoesNotMove() {
        var now = start
        val dir = File(tmp.root, "prefs")
        val first = PackageManager(dir) { now }.getPackageInfo("com.prism.music", 0).firstInstallTime
        assertTrue(first <= start)
        now = start + 30 * day
        assertEquals(first, PackageManager(dir) { now }.getPackageInfo("com.prism.music", 0).firstInstallTime)
        assertTrue(File(dir, PackageManager.FIRST_RUN).isFile)
    }

    private fun support(listened: Long = 0L) = DesktopSupport(SupportMarks(FilePrefsContext(File(tmp.root, "prefs"))), { listened }, openKofi = {})

    private fun settings(supported: Boolean = false) = AppSettings(onboarded = true, behavior = BehaviorPrefs(supported = supported))

    @Test fun theHomeCardWaitsForAQuietWeekAndOneHundredHours() {
        SupportMarks.testInstalledAt = start
        val s = support()
        SupportMarks.testNow = start + 3 * day
        assertTrue(s.homeQuiet(settings()))
        assertFalse(s.due(SupportAsks.HOME, settings(), SupportAsks.HOURS_MS))
        SupportMarks.testNow = start + 8 * day
        assertFalse(s.homeQuiet(settings()))
        assertFalse(s.due(SupportAsks.HOME, settings(), SupportAsks.HOURS_MS - 1))
        assertTrue(s.due(SupportAsks.HOME, settings(), SupportAsks.HOURS_MS))
        // "I've supported Prism" turns every ask off.
        assertTrue(s.homeQuiet(settings(supported = true)))
        assertFalse(s.due(SupportAsks.HOME, settings(supported = true), SupportAsks.HOURS_MS))
    }

    @Test fun eachAskShowsOnceAndOnlyOneADay() {
        SupportMarks.testInstalledAt = start
        SupportMarks.testNow = start + 10 * day
        val s = support()
        assertTrue(s.due(SupportAsks.REPLAY, settings()))
        s.marks.end(SupportAsks.REPLAY)
        assertFalse(s.due(SupportAsks.REPLAY, settings()))
        // Another ask the same day waits for tomorrow.
        assertFalse(s.due(SupportAsks.REWIND, settings()))
        SupportMarks.testNow = start + 11 * day
        assertTrue(s.due(SupportAsks.REWIND, settings()))
        // Kept in the data folder: a new start remembers.
        assertFalse(support().due(SupportAsks.REPLAY, settings()))
        assertTrue(File(tmp.root, "prefs/${SupportMarks.PREFS}.json").isFile)
    }
}
