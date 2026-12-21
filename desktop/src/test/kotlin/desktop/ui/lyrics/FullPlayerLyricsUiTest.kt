package desktop.ui.lyrics

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.RomanizeMode
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class FullPlayerLyricsUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val emptySearch = SearchSource { SearchSections() }

    private val songA = Song("song-a", "Made-up Song A", listOf(ArtistRef("Made-up Artist")), durationSec = 200)
    private val songB = Song("song-b", "Made-up Song B", listOf(ArtistRef("Made-up Artist")), durationSec = 180)

    @Test
    fun showsLoadingThenNoLyricsState() {
        val gate = CompletableDeferred<Lyrics?>()
        val player = FakePlayer(PlayerState(queue = listOf(songA), index = 0, durationMs = 200_000L))
        val loader = LyricsLoader { gate.await() }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }

        rule.onNodeWithTag("lyrics_loading").assertIsDisplayed()

        gate.complete(null)
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_empty").assertIsDisplayed()
        rule.onNodeWithText("No lyrics for this song").assertIsDisplayed()
    }

    @Test
    fun showsPlainLyricsAndDoesNotSeekOnClick() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 12_000L, durationMs = 200_000L)
        )
        val plain = Lyrics(
            source = LyricsSource.GENIUS,
            synced = false,
            lines = listOf(
                LyricLine(-1L, "First made-up line"),
                LyricLine(-1L, "Second made-up line"),
            ),
        )
        val loader = LyricsLoader { plain }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_plain").assertIsDisplayed()
        rule.onNodeWithText("First made-up line").assertIsDisplayed()
        rule.onNodeWithText("Second made-up line").assertIsDisplayed()
        // The phone's renderer says where the lyrics are from at their end.
        rule.onNodeWithText("Lyrics from Genius", substring = true).assertExists()
        rule.onNodeWithTag("lyrics_romanize_toggle").assertDoesNotExist()

        rule.onNodeWithText("Second made-up line").performClick()
        rule.waitForIdle()
        assertEquals(12_000L, player.state.value.positionMs)
    }

    @Test
    fun showsSyncedWordTimedLyricsAndSeeksOnClick() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 6_500L, durationMs = 200_000L)
        )
        val synced = Lyrics(
            source = LyricsSource.LYRICSPLUS,
            synced = true,
            lines = listOf(
                LyricLine(
                    timeMs = 5_000L,
                    text = "First made-up line",
                    endMs = 9_000L,
                    words = listOf(
                        LyricWord(5_000L, 6_000L, "First "),
                        LyricWord(6_000L, 7_500L, "made-up "),
                        LyricWord(7_500L, 9_000L, "line"),
                    ),
                ),
                LyricLine(
                    timeMs = 15_000L,
                    text = "Second made-up line",
                    endMs = 20_000L,
                    words = listOf(
                        LyricWord(15_000L, 17_000L, "Second "),
                        LyricWord(17_000L, 20_000L, "made-up line"),
                    ),
                ),
            ),
        )
        val loader = LyricsLoader { synced }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("lyrics_synced").assertIsDisplayed()
        // The line being sung reads as selected (the phone's renderer marks it so); the next one doesn't.
        rule.onAllNodes(isSelected() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("lyrics_synced"))).assertCountEquals(1)
        rule.onNode(hasText("Second made-up line") and isNotSelected()).assertExists()
        rule.onNodeWithText("Lyrics from LyricsPlus · Karaoke", substring = true).assertExists()

        // Clicking the second line seeks the player to its timestamp.
        rule.onNodeWithText("Second made-up line").performClick()
        rule.waitForIdle()
        assertEquals(15_000L, player.state.value.positionMs)
    }

    @Test
    fun songChangeCancelsPreviousFetchAndLoadsNextSong() {
        val gateA = CompletableDeferred<Lyrics?>()
        var cancelledA = false
        val player = FakePlayer(
            PlayerState(queue = listOf(songA, songB), index = 0, durationMs = 200_000L)
        )
        val lyricsB = Lyrics(
            source = LyricsSource.LRCLIB,
            synced = true,
            lines = listOf(LyricLine(1_000L, "Line for second made-up song")),
        )
        val loader = LyricsLoader { song ->
            if (song.id == songA.id) {
                try {
                    gateA.await()
                } catch (e: CancellationException) {
                    cancelledA = true
                    throw e
                }
            } else {
                lyricsB
            }
        }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = loader,
                    initialFullPlayerOpen = true,
                )
            }
        }

        rule.onNodeWithTag("lyrics_loading").assertIsDisplayed()

        // Paused after the skip: playing, the phone's lyric clock asks for every frame, so the test rule never sees idle.
        rule.runOnIdle { player.next(); player.pause() }
        rule.waitForIdle()

        assertTrue("In-flight fetch for previous song must be cancelled", cancelledA)
        rule.onNodeWithText("Line for second made-up song").assertIsDisplayed()
        rule.onNodeWithText("Lyrics from LRCLIB", substring = true).assertExists()
    }

    @Test
    fun romanizedLinesFollowTheSettingAndTheToggleTurnsThemOffForTheSong() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 2_000L, durationMs = 200_000L)
        )
        val korean = LyricLine(1_000L, "안녕하세요")
        val lyrics = Lyrics(source = LyricsSource.LRCLIB, synced = true, lines = listOf(korean, LyricLine(5_000L, "こんにちは")))
        val roman = DesktopRomanizer.romanizeLine(korean)!!.text

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = LyricsLoader { lyrics },
                    initialFullPlayerOpen = true,
                )
            }
        }
        // Settings → Lyrics' default (Under each line, as on the phone): the Latin letters show under the line.
        rule.waitUntil(timeoutMillis = 3_000L) { rule.onAllNodesWithText(roman).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("lyrics_romanize_toggle").assertIsDisplayed()

        // The toggle is the phone's per-song pick: off for this song.
        rule.onNodeWithTag("lyrics_romanize_toggle").performClick()
        rule.waitUntil(timeoutMillis = 3_000L) { rule.onAllNodesWithText(roman).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun romanizingOffInSettingsShowsNoLatinLettersUntilAskedForTheSong() {
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, positionMs = 2_000L, durationMs = 200_000L)
        )
        val korean = LyricLine(1_000L, "안녕하세요")
        val lyrics = Lyrics(source = LyricsSource.LRCLIB, synced = true, lines = listOf(korean, LyricLine(5_000L, "こんにちは")))
        val roman = DesktopRomanizer.romanizeLine(korean)!!.text
        val off = AppSettings().copy(romanize = RomanizeMode.OFF)

        rule.setContent {
            PrismDesktopTheme(settings = off) {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = LyricsLoader { lyrics },
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(roman).assertDoesNotExist()

        rule.onNodeWithTag("lyrics_romanize_toggle").performClick()
        rule.waitUntil(timeoutMillis = 3_000L) { rule.onAllNodesWithText(roman).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun lyricsDoNotStealShellKeyboardShortcuts() {
        val synced = Lyrics(
            source = LyricsSource.LRCLIB,
            synced = true,
            lines = listOf(
                LyricLine(1_000L, "First made-up line"),
                LyricLine(8_000L, "Second made-up line"),
            ),
        )
        fun open(player: FakePlayer) = rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    lyricsLoader = LyricsLoader { synced },
                    initialFullPlayerOpen = true,
                )
            }
        }
        val player = FakePlayer(
            PlayerState(queue = listOf(songA), index = 0, playing = false, positionMs = 1_000L, durationMs = 200_000L)
        )
        open(player)
        rule.waitForIdle()

        // Click a lyric line first, then verify Esc and Space still reach the shell.
        rule.onNodeWithText("Second made-up line").performClick()
        rule.waitForIdle()
        assertEquals(8_000L, player.state.value.positionMs)

        assertFalse(player.state.value.playing)
        // Once playing, the phone's lyric clock asks for every frame: the clock is driven by hand from here on.
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Second made-up line").performKeyInput { pressKey(Key.Spacebar) }
        assertTrue("Space must still toggle playback when lyrics are shown", player.state.value.playing)

        rule.onNodeWithText("Second made-up line").performKeyInput { pressKey(Key.Escape) }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithTag("full_player_view").assertDoesNotExist()
    }
}
