package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.screens.ResultRow
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Q6 (1.8.8.5, #553): every song and video row Search lists can be swiped, as song rows elsewhere: right plays next.
 * Only some kinds of result could be (the "Songs" filter's rows and Top results' songs couldn't).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class SearchSwipeTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    @Before fun setUp() {
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.player.playQueue(listOf(Song("p0", "Playing"), Song("p1", "Next on the list")), 0, QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest"))
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
    }

    /** A drag far to the right on [item]'s row, as Search draws it. */
    private fun swipeRight(item: BrowseItem) {
        var density = Density(1f)
        compose.setContent {
            val s by c.settings.flow.collectAsState()
            CompositionLocalProvider(LocalContainer provides c) {
                PrismTheme(s, artworkColor = null) {
                    CompositionLocalProvider(LocalAppSettings provides s) {
                        density = LocalDensity.current
                        Box(Modifier.width(400.dp).testTag("row")) { ResultRow(item, swipe = true) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        val far = with(density) { 300.dp.toPx() }
        compose.onNodeWithTag("row").performTouchInput {
            down(Offset(30f, centerY))
            moveBy(Offset(viewConfiguration.touchSlop + 1f, 0f))
            repeat(10) { moveBy(Offset(far / 10, 0f)) }
            up()
        }
        compose.waitForIdle()
    }

    private fun nextId() = player.getMediaItemAt(player.nextMediaItemIndex).mediaId

    @Test fun aSongResultSwipedRightPlaysNext() {
        swipeRight(SongItem(Song("found", "Found in search")))
        assertEquals("found", nextId())
    }

    @Test fun aVideoResultSwipedRightPlaysNext() {
        swipeRight(SongItem(Song("vid", "A music video", isVideo = true)))
        assertEquals("vid", nextId())
    }
}
