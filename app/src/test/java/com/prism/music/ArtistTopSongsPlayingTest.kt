package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.exoplayer.ExoPlayer
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ViewLook
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.components.ArtPalette
import com.prism.music.ui.components.ArtworkAccent
import com.prism.music.ui.screens.TopSongsGrid
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * 1.8.9.6 I311 (#827): the artist page's Top songs row marks the playing song the same way album and playlist rows do
 * (Now playing state description, PlayingBars, and page-color bars when playingInPageColor is on).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp", application = Application::class)
class ArtistTopSongsPlayingTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @After fun close() = made.closeAfterTest()

    private fun withTestPlayer(body: (ExoPlayer) -> Unit) {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        c.player.testPlayer = player
        try { body(player) } finally { c.player.testPlayer = null; player.release() }
    }

    @Test fun topSongsRowMarksThePlayingSong() = withTestPlayer {
        val s1 = Song("s1", "Te Estoy Correteando", listOf(ArtistRef("Fred again..")), durationSec = 210)
        val s2 = Song("s2", "Delilah", listOf(ArtistRef("Fred again..")), durationSec = 240)
        c.player.playQueue(listOf(s1, s2), 0, QueueSource(QueueKind.OTHER, "Top songs"))
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        c.player.refreshForTest()
        assertEquals("s1", c.player.currentSong.value?.id)

        compose.setContent {
            PrismTheme(AppSettings(view = ViewLook(playingInPageColor = true)), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    ArtworkAccent(ArtPalette(vibrant = Color(0xFFE8731E), dominant = Color(0xFF3A2410))) {
                        TopSongsGrid(listOf(s1, s2), "Top songs")
                    }
                }
            }
        }
        compose.waitForIdle()

        val nowPlaying = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, tr(R.string.now_playing))
        compose.onNode(hasText("Te Estoy Correteando") and nowPlaying).assertIsDisplayed()
        assertEquals(
            "non-playing row has no Now playing mark",
            0,
            compose.onAllNodes(hasText("Delilah") and nowPlaying).fetchSemanticsNodes().size,
        )
        assertEquals(
            "playing row shows PlayingBars",
            1,
            compose.onAllNodes(hasTestTag("pageColorBars"), useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }
}
