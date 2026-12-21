package desktop.ui.player

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.input.ShortcutActions
import desktop.ui.input.handleDesktopKey
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class AmbientScreenTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun ambientDriftStaysWithinBurnInSafeBounds() {
        val samples = listOf(0L, 60_000L, 105_000L, 210_000L, 315_000L, 420_000L)
        for (ms in samples) {
            val d = ambientDrift(ms)
            assertTrue("x drift out of bounds: ${d.x}", abs(d.x.value) <= 14.01f)
            assertTrue("y drift out of bounds: ${d.y}", abs(d.y.value) <= 10.01f)
        }
        val d0 = ambientDrift(0L)
        val d1 = ambientDrift(105_000L)
        assertTrue("drift should move over time", abs(d1.x.value - d0.x.value) > 5f)
    }

    @Test
    fun ctrlShiftATogglesAmbientShortcut() {
        var toggled = 0
        val actions = ShortcutActions(onToggleAmbient = { toggled++ })
        assertTrue(
            handleDesktopKey(
                key = Key.A,
                type = KeyEventType.KeyDown,
                isCtrl = true,
                isAlt = false,
                isShift = true,
                isTextFieldFocused = false,
                actions = actions,
            ),
        )
        assertEquals(1, toggled)
        // Plain Ctrl+A is not intercepted (keeps select-all working).
        assertFalse(
            handleDesktopKey(
                key = Key.A,
                type = KeyEventType.KeyDown,
                isCtrl = true,
                isAlt = false,
                isShift = false,
                isTextFieldFocused = true,
                actions = actions,
            ),
        )
    }

    @Test
    fun ambientScreenDisplaysCoverClockTitleArtistAndSyncedLyric() {
        val song = Song(
            id = "amb-song-01",
            title = "Quiet Desk Song",
            artists = listOf(ArtistRef("Desk Trio", "UCdesk1")),
            durationSec = 180,
        )
        val state = PlayerState(
            queue = listOf(song),
            index = 0,
            playing = true,
            positionMs = 15_000L,
            durationMs = 180_000L,
            volume = 0f,
        )
        val loader = LyricsLoader {
            Lyrics(
                lines = listOf(
                    LyricLine(0L, "First made-up line"),
                    LyricLine(10_000L, "Second made-up line"),
                    LyricLine(30_000L, "Third made-up line"),
                ),
                synced = true,
                source = LyricsSource.LRCLIB,
            )
        }
        var exited = false
        val fixedMs = 1_700_000_000_000L

        rule.setContent {
            PrismDesktopTheme {
                AmbientScreen(
                    state = state,
                    lyricsLoader = loader,
                    positionNow = { 15_000L },
                    onExit = { exited = true },
                    nowMs = { fixedMs },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(AmbientTags.SCREEN).assertIsDisplayed()
        rule.onNodeWithTag(AmbientTags.COVER).assertIsDisplayed()
        rule.onNodeWithTag(AmbientTags.CLOCK).assertTextEquals(formatAmbientClock(fixedMs))
        rule.onNodeWithTag(AmbientTags.TITLE).assertTextEquals("Quiet Desk Song")
        rule.onNodeWithTag(AmbientTags.ARTIST).assertTextEquals("Desk Trio")
        rule.onNodeWithTag(AmbientTags.LYRIC).assertTextEquals("Second made-up line")

        rule.onNodeWithTag(AmbientTags.EXIT).performClick()
        rule.waitForIdle()
        assertTrue(exited)
    }

    @Test
    fun fullPlayerMenuOpensAmbientScreenAndExitClosesIt() {
        val player = FakePlayer.withDemoQueue().apply { setVolume(0f) }
        val search = SearchSource { SearchSections() }
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = search,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("full_player_menu").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("player_menu_ambient").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag(AmbientTags.SCREEN).assertIsDisplayed()
        rule.onNodeWithTag(AmbientTags.EXIT).performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("full_player_view").assertIsDisplayed()
    }
}
