package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PlayerButton
import com.prism.music.data.prefs.PlayerPart
import com.prism.music.data.prefs.PlayerTitleAlign
import com.prism.music.data.prefs.shows
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.player.NowPlayingScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * 1.8.9.5 I240 (#774): with centered titles on the player, the left balancing spacer must match the
 * header buttons actually shown on the right — nothing when no buttons are shown, the heart's room
 * when only the heart shows, and both buttons' width when both show.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
class CenteredTitleBalanceTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val track = Song("s0000000001", "Short", listOf(ArtistRef("Artist")), durationSec = 180)

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        player = ExoPlayer.Builder(app).build()
        c.player.testPlayer = player
        c.player.playQueue(listOf(track), 0, QueueSource(QueueKind.LIBRARY, "Songs"))
        c.player.refreshForTest()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun titleCenterOffsetDp(): Float {
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(c.settings.current, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    Box(Modifier.fillMaxSize().testTag("playerScreenRoot")) {
                        NowPlayingScreen(onCollapse = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        val rootBounds = compose.onNodeWithTag("playerScreenRoot", useUnmergedTree = true).getBoundsInRoot()
        val titleBounds = compose.onNodeWithTag("playerTitle", useUnmergedTree = true).getBoundsInRoot()
        val rootCenter = (rootBounds.left.value + rootBounds.right.value) / 2f
        val titleCenter = (titleBounds.left.value + titleBounds.right.value) / 2f
        return abs(titleCenter - rootCenter)
    }

    @Test fun centeredTitleWithoutHeaderButtonsSitsAtScreenCenter() {
        c.settings.setPlayerTitleAlign(PlayerTitleAlign.CENTER)
        c.settings.setPartShown(PlayerPart.MENU, false)
        c.settings.setPlayerButtons(listOf(PlayerButton.LIKE, PlayerButton.LYRICS, PlayerButton.QUEUE))
        settled { it.player.titleAlign == PlayerTitleAlign.CENTER && !it.shows(PlayerPart.MENU) && PlayerButton.LIKE in it.player.buttons }

        val offsetDp = titleCenterOffsetDp()
        assertTrue("Expected title center within 2 dp of screen center when no header buttons are shown, was ${offsetDp}dp off", offsetDp <= 2.dp.value)
    }

    @Test fun centeredTitleWithHeaderButtonsShownSitsAtScreenCenter() {
        c.settings.setPlayerTitleAlign(PlayerTitleAlign.CENTER)
        c.settings.setPartShown(PlayerPart.MENU, true)
        c.settings.setPlayerButtons(listOf(PlayerButton.LYRICS, PlayerButton.QUEUE))
        settled { it.player.titleAlign == PlayerTitleAlign.CENTER && it.shows(PlayerPart.MENU) && PlayerButton.LIKE !in it.player.buttons }

        val offsetDp = titleCenterOffsetDp()
        assertTrue("Expected title center within 2 dp of screen center when heart and menu buttons are shown, was ${offsetDp}dp off", offsetDp <= 2.dp.value)
    }

    @Test fun centeredTitleWithOnlyHeartInHeaderSitsAtScreenCenter() {
        c.settings.setPlayerTitleAlign(PlayerTitleAlign.CENTER)
        c.settings.setPartShown(PlayerPart.MENU, false)
        c.settings.setPlayerButtons(listOf(PlayerButton.LYRICS, PlayerButton.QUEUE))
        settled { it.player.titleAlign == PlayerTitleAlign.CENTER && !it.shows(PlayerPart.MENU) && PlayerButton.LIKE !in it.player.buttons }

        val offsetDp = titleCenterOffsetDp()
        assertTrue("Expected title center within 2 dp of screen center when only heart is in header, was ${offsetDp}dp off", offsetDp <= 2.dp.value)
    }
}
