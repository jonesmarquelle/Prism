package com.prism.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.Habits
import com.prism.music.data.Personality
import com.prism.music.data.StoryPart
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.SongPlays
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.Period
import com.prism.music.ui.screens.ReplayStory
import com.prism.music.ui.screens.StatRow
import com.prism.music.ui.screens.StorySlide
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9 check, Galaxy A16: the "You listened for" slide's big figure ("82h 50m") lost its last letter at the right
 * edge, and the German Top artist slide's stats ("12 Std. 39 Min. | 227 Wiedergaben | 3 Songs") squeezed the last two
 * until their labels broke inside a word. Both slides at 360 and 411 dp, in English and German: every text fits its box
 * on one line (the figure) and no label is broken inside a word.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w1000dp-h900dp-xhdpi")
class RewindStoryTextFitTest {
    @get:Rule val compose = createComposeRule()

    @Before fun freshLanguage() { Strings.resources = null }
    @org.junit.After fun forgetLanguage() { Strings.resources = null }

    private fun story(totalMs: Long, artistMs: Long, plays: Int) = ReplayStory(
        period = Period.year(2026), title = "2026", totalMs = totalMs, previousMs = null, previousLabel = null, plays = plays,
        activeDays = 300, songCount = 3_000, artistCount = 400,
        songs = listOf(SongPlays("a", 9, 900_000, "A song", "Artist", null, null, 200, null, "Artist"), SongPlays("b", 9, 900_000, "B song", "Artist", null, null, 200, null, "Artist"), SongPlays("c", 9, 900_000, "C song", "Artist", null, null, 200, null, "Artist")),
        artists = listOf(ArtistPlays("Artist", plays, artistMs, null, null)),
        genres = emptyList(), genreSongs = emptyMap(), habits = Habits(LongArray(24), LongArray(7), 3, null, 0),
        newArtists = null, personality = Personality("", ""), topArtistImage = null, topArtistType = com.prism.music.ui.theme.ArtistTypography.standard,
        rewind = true,
    )

    private val hours123 = (123 * 60 + 59) * 60_000L

    private fun check(kind: StoryPart, widthDp: Int, s: ReplayStory, hours: Boolean = true): List<Pair<String, TextLayoutResult>> {
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK, reduceMotion = true, replayHours = hours), artworkColor = null) {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 1f)) {
                    Box(Modifier.size(widthDp.dp, 780.dp).background(Color.Black)) { StorySlide(kind, s) }
                }
            }
        }
        compose.waitForIdle()
        val out = ArrayList<Pair<String, TextLayoutResult>>()
        for (n in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()) {
            val t = n.config[SemanticsProperties.Text].joinToString { it.text }
            val layouts = ArrayList<TextLayoutResult>()
            n.config.getOrElseNullable(SemanticsActions.GetTextLayoutResult) { null }?.action?.invoke(layouts)
            layouts.firstOrNull()?.let { out += t to it }
        }
        return out
    }

    private fun noOverflow(name: String, texts: List<Pair<String, TextLayoutResult>>, strict: Boolean = false) {
        for ((t, l) in texts) for (i in 0 until l.lineCount) assertTrue("$name: \"$t\" line $i runs past its box (${l.getLineRight(i)} of ${l.size.width})", l.getLineRight(i) <= l.size.width + 1f && l.getLineLeft(i) >= -1f && !(strict && l.didOverflowWidth))
    }

    /** A line breaks inside a word when it ends without a space (or the text's end) and the next one starts without one. */
    private fun noBrokenWords(name: String, texts: List<Pair<String, TextLayoutResult>>) {
        for ((t, l) in texts) for (i in 0 until l.lineCount - 1) {
            val end = l.getLineEnd(i, visibleEnd = false)
            assertTrue("$name: \"$t\" breaks a word at line $i", end in 1..t.length && (t[end - 1].isWhitespace() || t[end].isWhitespace()))
        }
    }

    private fun minutes(name: String, w: Int) {
        val texts = check(StoryPart.MINUTES, w, story(hours123, hours123 / 2, 12_345))
        val figure = texts.filter { it.first.any { c -> c.isDigit() } && it.second.layoutInput.style.fontSize.value > 30f }.maxByOrNull { it.first.length }!!
        assertEquals("$name: the figure stays on one line", 1, figure.second.lineCount)
        noOverflow(name, listOf(figure), strict = true)
    }

    /** The Top artist slide's stat row, as the slide builds it, at the slide's width (a phone's, less 26 dp padding each side). */
    private fun topArtist(name: String, w: Int, plays: Int = 12_345) {
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK, reduceMotion = true, replayHours = true), artworkColor = null) {
                val total = com.prism.music.ui.screens.listenTotal(hours123)
                Box(Modifier.size((w - 52).dp, 400.dp).background(Color.Black)) {
                    StatRow(
                        listOf(
                            total.text(total.value) to total.unit.ifEmpty { tr(R.string.listened).lowercase() },
                            "%,d".format(plays) to trp(R.plurals.plays_word, plays),
                            "%,d".format(3) to trp(R.plurals.songs_word, 3),
                        ),
                        gap = 26.dp,
                    )
                }
            }
        }
        compose.waitForIdle()
        val texts = ArrayList<Pair<String, TextLayoutResult>>()
        for (n in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()) {
            val layouts = ArrayList<TextLayoutResult>()
            n.config.getOrElseNullable(SemanticsActions.GetTextLayoutResult) { null }?.action?.invoke(layouts)
            layouts.firstOrNull()?.let { texts += n.config[SemanticsProperties.Text].joinToString { t -> t.text } to it }
        }
        assertEquals("$name: three figures and three labels", 6, texts.size)
        noOverflow(name, texts)
        noBrokenWords(name, texts)
        // Every label whole, on one line: never squeezed to a column of letters.
        for ((t, l) in texts) assertEquals("$name: \"$t\" on one line", 1, l.lineCount)
    }
    @Test fun figureEnglish360() = minutes("en360", 360)
    @Test fun figureEnglish411() = minutes("en411", 411)
    @Test @Config(qualifiers = "de-w1000dp-h900dp-xhdpi") fun figureGerman360() = minutes("de360", 360)
    @Test @Config(qualifiers = "de-w1000dp-h900dp-xhdpi") fun figureGerman411() = minutes("de411", 411)
    @Test @Config(qualifiers = "ar-ldrtl-w1000dp-h900dp-xhdpi") fun figureArabic360() = minutes("ar360", 360)

    /**
     * The word under the figure when Replay counts in minutes (1.8.9's check, A16 in Arabic: "دقيقة" broke inside the
     * word, "دقيق" over "ة"). One word stays whole on one line, shrinking if it must.
     */
    private fun minutesWord(name: String, w: Int) {
        val texts = check(StoryPart.MINUTES, w, story(hours123, hours123 / 2, 12_345), hours = false)
        val unit = com.prism.music.ui.screens.minutesTotal(hours123).unit.uppercase()
        val word = texts.firstOrNull { it.first == unit } ?: throw AssertionError("$name: no \"$unit\" on the slide: ${texts.map { it.first }}")
        assertEquals("$name: \"${word.first}\" on one line", 1, word.second.lineCount)
        noOverflow(name, listOf(word), strict = true)
    }

    @Test fun minutesWordEnglish360() = minutesWord("en360", 360)
    @Test @Config(qualifiers = "de-w1000dp-h900dp-xhdpi") fun minutesWordGerman360() = minutesWord("de360", 360)
    @Test @Config(qualifiers = "ar-ldrtl-w1000dp-h900dp-xhdpi") fun minutesWordArabic360() = minutesWord("ar360", 360)
    @Test @Config(qualifiers = "ar-ldrtl-w1000dp-h900dp-xhdpi") fun minutesWordArabic411() = minutesWord("ar411", 411)

    @Test fun statsEnglish360() = topArtist("en360", 360)
    @Test @Config(qualifiers = "de-w1000dp-h900dp-xhdpi") fun statsGerman360() = topArtist("de360", 360)
    @Test @Config(qualifiers = "de-w1000dp-h900dp-xhdpi") fun statsGerman411() = topArtist("de411", 411)
}
