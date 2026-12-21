package com.prism.music

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.screens.PinnedTile
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** I88 (#659): tapping Shuffle on a Home pinned-playlist tile starts the playlist with shuffle on. */
@RunWith(RobolectricTestRunner::class)
class PinnedTileShuffleTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private lateinit var player: ExoPlayer

    @Before fun setUp() {
        player = ExoPlayer.Builder(app).build()
        app.container.player.testPlayer = player
    }

    @After fun tearDown() {
        app.container.player.testPlayer = null
        player.release()
    }

    @Test fun shuffleButtonStartsPlaylistWithShuffleOn() {
        val songs = (1..5).map { Song("s$it", "Song $it") }
        val source = QueueSource(QueueKind.OTHER, "Pinned Mix")
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK), artworkColor = null) {
                Column(Modifier.width(400.dp)) {
                    PinnedTile(
                        "Pinned Mix", "Playlist", null,
                        onOpen = {},
                        onPlay = { app.container.player.playQueue(songs, 0, source, shuffle = false) },
                        onShuffle = { app.container.player.playQueue(songs, 0, source, shuffle = true) },
                    )
                }
            }
        }
        compose.onNodeWithTag("pinTilePlay").performClick()
        assertFalse("Play leaves shuffle off", player.shuffleModeEnabled)
        compose.onNodeWithTag("pinTileShuffle").performClick()
        assertTrue("Shuffle turns shuffle on", player.shuffleModeEnabled)
        assertEquals(5, player.mediaItemCount)
    }
}
