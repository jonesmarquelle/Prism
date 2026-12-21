package desktop.ui.player

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsAlign
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.PlayerLayout
import com.prism.music.data.prefs.ThemeMode
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Rule
import org.junit.Test

/**
 * The full player draws what Settings → Player and Lyrics & Sing say, with the phone's shared drawing: the cover per
 * Player → Layout, the background per Player → Background, and the lyrics per Lyrics' look. The player is paused (the
 * lyric clock then stands still, so the test rule can settle).
 */
@OptIn(ExperimentalTestApi::class)
class SharedPlayerDrawingUiTest {
    @get:Rule
    val rule = createComposeRule()

    private fun open(settings: AppSettings) {
        val player = FakePlayer(PlayerState(queue = listOf(PlayerTestKit.songA), index = 0, playing = false, positionMs = 6_000L, durationMs = 200_000L))
        rule.setContent {
            PrismDesktopTheme(settings = settings) {
                PrismDesktopShell(
                    player = player,
                    searchSource = SearchSource { SearchSections() },
                    lyricsLoader = LyricsLoader { PlayerTestKit.lyrics },
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.waitForIdle()
    }

    private fun AppSettings.withLayout(l: PlayerLayout) = copy(player = player.copy(layout = l))
    private fun AppSettings.withBackground(b: PlayerBackground) = copy(player = player.copy(background = b))
    private val base = AppSettings().copy(themeMode = ThemeMode.DARK)

    @Test
    fun theStandardLayoutShowsTheCover() {
        open(base)
        rule.onNodeWithTag("full_player_cover_standard").assertExists()
    }

    @Test
    fun vinylTurnsTheCoverIntoARecord() {
        open(base.withLayout(PlayerLayout.VINYL))
        rule.onNodeWithTag("full_player_cover_vinyl").assertExists()
        rule.onNodeWithTag("full_player_cover_standard").assertDoesNotExist()
    }

    @Test
    fun cassetteShowsTheTape() {
        open(base.withLayout(PlayerLayout.CASSETTE))
        rule.onNodeWithTag("full_player_cover_cassette").assertExists()
    }

    @Test
    fun minimalHasNoCover() {
        open(base.withLayout(PlayerLayout.MINIMAL))
        rule.onNodeWithTag("full_player_cover_minimal").assertDoesNotExist()
        rule.onNodeWithTag("full_player_title").assertExists()
    }

    @Test
    fun theBackgroundFollowsPlayerBackground() {
        open(base)
        // Prism's default: the cover's color mesh.
        rule.onNodeWithTag("player_background_mesh").assertExists()
    }

    @Test
    fun blurredCoverBackground() {
        open(base.withBackground(PlayerBackground.BLUR))
        rule.onNodeWithTag("player_background_blur").assertExists()
        rule.onNodeWithTag("player_background_mesh").assertDoesNotExist()
    }

    @Test
    fun themeBackground() {
        open(base.withBackground(PlayerBackground.THEME))
        rule.onNodeWithTag("player_background_theme").assertExists()
    }

    @Test
    fun yourBackgroundOnThePlayer() {
        open(base.withBackground(PlayerBackground.APPEARANCE))
        rule.onNodeWithTag("player_background_appearance").assertExists()
    }

    @Test
    fun lyricsInCapitalsWhenPicked() {
        open(base.copy(lyricsLook = base.lyricsLook.copy(uppercase = true)))
        // The next line rests (the playing one is drawn by its sweep): in capitals, as Lyrics → Capitals has it.
        rule.onNodeWithText("WE HUM ALONG TO THE SLOW TIDE").assertExists()
        rule.onNodeWithText("We hum along to the slow tide").assertDoesNotExist()
    }

    @Test
    fun lyricsAsTheyAreByDefault() {
        open(base.copy(lyrics = base.lyrics.copy(align = LyricsAlign.CENTER)))
        rule.onNodeWithText("We hum along to the slow tide").assertExists()
    }
}
