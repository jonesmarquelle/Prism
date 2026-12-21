package com.prism.music

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import com.prism.music.data.Habits
import com.prism.music.data.Personality
import com.prism.music.data.StoryPart
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.SongPlays
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.Period
import com.prism.music.ui.screens.ReplayStory
import com.prism.music.ui.screens.StorySlide
import com.prism.music.ui.screens.storyTapGoesBack
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.8.8.5 check (C54, Rewind in Arabic and German on the mid emulator): the top-genre bars and the summary card wrote
 * the genre in English ("Dance & electronic"), the "When you listen" slide wrote the peak hour as "10 PM" in every
 * language, and in Arabic a tap on the left still went back while the story runs from the right.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "de-w400dp-h860dp-xxhdpi")
class RewindWordsTest {
    @get:Rule val compose = createComposeRule()

    @Before fun freshLanguage() { Strings.resources = null }
    // Strings keeps the language it first loads for the JVM's life: German mustn't leak into the next test class.
    @org.junit.After fun forgetLanguage() { Strings.resources = null }

    private fun song(i: Int) = SongPlays("song$i", 40 - i, (40 - i) * 200_000L, "Song $i", "Artist $i", null, null, 200, null, "Artist $i")

    private fun story() = ReplayStory(
        period = Period.year(2026), title = "2026", totalMs = 40_000_000L, previousMs = null, previousLabel = null, plays = 400,
        activeDays = 100, songCount = 90, artistCount = 30, songs = (0 until 5).map(::song),
        artists = listOf(ArtistPlays("Artist 0", 100, 9_000_000, null, null)),
        genres = listOf("Dance & electronic" to 20_000_000L, "Hip-hop" to 10_000_000L), genreSongs = emptyMap(),
        habits = Habits(LongArray(24) { h -> if (h == 22) 9_000_000L else 100_000L }, LongArray(7) { 1 }, 12, null, 0),
        newArtists = null, personality = Personality("", ""), topArtistImage = null, topArtistType = com.prism.music.ui.theme.ArtistTypography.standard,
    )

    // The summary slide reads the app's container (its buttons), so that one runs with the app itself.
    private fun texts(kind: StoryPart, withApp: Boolean = false): List<String> {
        val s = story()
        val app = if (withApp) androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container else null
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK, reduceMotion = true), artworkColor = null) {
                if (app != null) androidx.compose.runtime.CompositionLocalProvider(com.prism.music.ui.theme.LocalContainer provides app) { StorySlide(kind, s) }
                else StorySlide(kind, s)
            }
        }
        compose.waitForIdle()
        return compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
            .map { n -> n.config[SemanticsProperties.Text].joinToString { it.text } }
    }

    @Test fun theGenreBarsUseTheListenersLanguage() {
        val t = texts(StoryPart.GENRES)
        assertTrue("German genre missing: $t", t.any { it == "Dance & Elektronik" })
        assertFalse("a genre stayed in English: $t", t.any { it == "Dance & electronic" || it == "Hip-hop" })
    }

    @Test @Config(application = PrismApp::class) fun theSummaryCardUsesTheListenersLanguage() {
        val t = texts(StoryPart.SUMMARY, withApp = true)
        assertTrue("German genre missing: $t", t.any { it == "Dance & Elektronik" })
        assertFalse("the summary's genre stayed in English: $t", t.any { it == "Dance & electronic" })
    }

    @Test fun thePeakHourIsWrittenTheLanguagesWay() {
        val t = texts(StoryPart.HABITS)
        assertFalse("the peak hour stayed English: $t", t.any { it == "10 PM" })
        assertTrue("no 24-hour peak hour: $t", t.any { it.startsWith("22") })
    }

    @Test fun inArabicTheRightSideGoesBack() {
        assertTrue(storyTapGoesBack(10f, 1000, rtl = false))
        assertFalse(storyTapGoesBack(900f, 1000, rtl = false))
        assertTrue(storyTapGoesBack(900f, 1000, rtl = true))
        assertFalse(storyTapGoesBack(10f, 1000, rtl = true))
    }
}
