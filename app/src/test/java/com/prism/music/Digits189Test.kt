package com.prism.music

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import com.prism.music.data.Habits
import com.prism.music.data.Personality
import com.prism.music.data.ReplayStats
import com.prism.music.data.StoryPart
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.SongPlays
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.ClockGrid
import com.prism.music.ui.screens.Period
import com.prism.music.ui.screens.ReplayStory
import com.prism.music.ui.screens.StorySlide
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Rewind in Arabic (A4 of the 1.8.8.5 check): the figures Prism writes itself take the language's digits, as %d does.
 * Only the formatting locale is Arabic, not the resources: settings' labels are read once for the whole test run, so
 * another language's resources would stay with the tests after this one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h860dp-xxhdpi")
class Digits189Test {
    @get:Rule val compose = createComposeRule()
    private var before: java.util.Locale? = null

    @Before fun arabicFigures() {
        before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
    }
    @After fun back() { before?.let { java.util.Locale.setDefault(it) }; Strings.resources = null }

    private val western = Regex("[0-9]")

    // No digits in the names, so any digit found is one Prism wrote.
    private val names = listOf("ا", "ب", "ج", "د", "ه")
    private fun story() = ReplayStory(
        period = Period.year(2026), title = "2026", totalMs = 40_000_000L, previousMs = null, previousLabel = null, plays = 400,
        activeDays = 100, songCount = 90, artistCount = 30,
        songs = names.mapIndexed { i, n -> SongPlays("s$i", 40 - i, 200_000L, n, n, null, null, 200, null, n) },
        artists = names.map { ArtistPlays(it, 100, 9_000_000, null, null) },
        genres = listOf("Pop" to 20_000_000L, "Rock" to 10_000_000L), genreSongs = emptyMap(),
        habits = Habits(LongArray(24) { 100_000L }, LongArray(7) { 1 }, 12, null, 0),
        newArtists = null, personality = Personality("", ""), topArtistImage = null, topArtistType = com.prism.music.ui.theme.ArtistTypography.standard,
    )

    private fun texts(kind: StoryPart): List<String> {
        val s = story()
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK, reduceMotion = true), artworkColor = null) {
                androidx.compose.runtime.CompositionLocalProvider(com.prism.music.ui.theme.LocalContainer provides app) { StorySlide(kind, s) }
            }
        }
        compose.waitForIdle()
        return compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .map { n -> n.config[SemanticsProperties.Text].joinToString { it.text } }
    }

    private fun assertRanks(t: List<String>) {
        assertTrue("no rank in the phone's digits: $t", t.any { it.startsWith("١") })
        assertFalse("a rank in Western digits: $t", t.any { Regex("[0-9]( {2}.*)?").matches(it) })
    }

    @Test @Config(application = PrismApp::class) fun topArtistRanks() = assertRanks(texts(StoryPart.TOP_ARTISTS))
    @Test @Config(application = PrismApp::class) fun topSongRanks() = assertRanks(texts(StoryPart.TOP_SONGS))
    @Test @Config(application = PrismApp::class) fun summaryRanks() = assertRanks(texts(StoryPart.SUMMARY))

    @Test @Config(application = PrismApp::class) fun genreShares() {
        val shares = texts(StoryPart.GENRES).filter { it.endsWith("%") }
        assertTrue("no shares", shares.size == 2)
        assertFalse(shares.toString(), shares.any { western.containsMatchIn(it) })
    }

    @Test fun datesAndHours() {
        val day = java.time.LocalDate.of(2026, 9, 18).format(localDates("MMMd"))
        assertFalse(day, western.containsMatchIn(day))
        val hour = java.time.LocalTime.of(22, 0).format(localDates("j"))
        assertFalse(hour, western.containsMatchIn(hour))
        val clock = ClockGrid.hourLabel(22, false)
        assertFalse(clock, western.containsMatchIn(clock))
    }

    @Test fun everyPersonalityLine() {
        // Each of the personalities in turn: the others' scores are held low.
        fun line(loyal: Long = 0, newArtists: Int? = null, plays: Int = 0, perDayMs: Long = 0, night: Boolean = false, morning: Boolean = false): String {
            val hours = LongArray(24) { h -> if (night && h == 23 || morning && h == 7) 1_000_000L else if (h == 14) 1L else 0L }
            val total = if (perDayMs > 0) perDayMs else 1_000_000L
            return ReplayStats.personality(
                totalMs = total, topFiveArtistsMs = total * loyal / 100, artistCount = 30, newArtistCount = newArtists,
                plays = plays, songCount = 10, topSongPlays = 26, topSongTitle = "ا", activeDays = if (perDayMs > 0) 1 else 1_000,
                topGenreShare = null, habits = Habits(hours, LongArray(7), 0, null, 0),
            ).line
        }
        val lines = listOf(
            line(loyal = 90), line(newArtists = 25), line(plays = 260), line(perDayMs = 60_000_000L), line(night = true), line(morning = true),
        )
        assertTrue(lines.toString(), lines.toSet().size == 6)
        for (l in lines) assertFalse(l, western.containsMatchIn(l))
    }

    @Test fun yourNumberOne() {
        for (id in listOf(R.string.your_1_song, R.string.your_1_song_2, R.string.replay_your_1)) {
            val shown = com.prism.music.localDigits(tr(id, "{y}"))
            assertFalse(shown, western.containsMatchIn(shown))
        }
    }
}
