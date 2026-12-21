package com.prism.music

import com.prism.music.ui.screens.hoursAndMinutes
import com.prism.music.ui.screens.monthBarLabel
import com.prism.music.ui.screens.rewindCardLine
import com.prism.music.ui.screens.rewindChipLabel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * 1.8.9.5's check (Rewind on the mid emulator in English, German and Arabic): the Home pill was cut to
 * "Your Rewind 2026 is r…", the German card read "85 Std. 18 Min.. Deine…", and Arabic showed a Latin "h" on the
 * hour ("٣h") on the month's recap card, Replay's headline and the "Hours by month" bars.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RewindTextTest {
    private val before = Locale.getDefault()
    @Before fun fresh() { Strings.resources = null; Locale.setDefault(Locale.US) }
    @After fun back() { Strings.resources = null; Locale.setDefault(before) }

    @Test fun thePillIsShort() {
        assertEquals("Rewind 2026", rewindChipLabel(2026))
    }

    @Test fun englishCardLineIsAsBefore() {
        assertEquals("85h 18m. Your top songs and artists, your year in Prism, and more", rewindCardLine("85h 18m"))
        assertEquals("3h", hoursAndMinutes(180))
        assertEquals("116h", monthBarLabel(116 * 3_600_000L, hours = true))
        assertEquals("<1h", monthBarLabel(20 * 60_000L, hours = true))
    }

    @Test @Config(qualifiers = "de") fun germanHasNoDoubleDot() {
        val line = rewindCardLine(hoursAndMinutes(85 * 60L + 18))
        assertFalse(line, line.contains(".."))
        assertTrue(line, line.startsWith("85 Std. 18 Min. Deine"))
        assertFalse(rewindCardLine(hoursAndMinutes(85 * 60L)).contains(".."))
    }

    @Test @Config(qualifiers = "ar-rEG") fun arabicHasNoLatinHourOnTheHour() {
        val onTheHour = hoursAndMinutes(180)
        assertFalse(onTheHour, onTheHour.contains("h"))
        assertTrue(onTheHour, onTheHour.contains("س"))
        val bar = monthBarLabel(116 * 3_600_000L, hours = true)
        assertFalse(bar, bar.contains("h"))
        assertFalse(monthBarLabel(20 * 60_000L, hours = true).contains("h"))
    }
}
