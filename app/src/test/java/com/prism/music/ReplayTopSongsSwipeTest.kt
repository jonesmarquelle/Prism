package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.ReplayContent
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * PR #656 (1.8.9, Sashy-1221): top songs in Replay support SwipeToQueue just like other song lists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1200dp", application = android.app.Application::class)
class ReplayTopSongsSwipeTest {
    @get:Rule val compose = createComposeRule()
    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made

    @org.junit.After fun close() = made.closeAfterTest()

    @Test fun topSongRowInReplayFollowsHorizontalSwipe() {
        val now = System.currentTimeMillis()
        runBlocking {
            container.db.songs().upsert(
                Song(
                    id = "replay_swipe_song",
                    title = "Swipeable Replay Track",
                    artists = listOf(ArtistRef("Replay Artist", "UC_replay")),
                    durationSec = 200,
                ).toEntity(),
            )
            container.db.plays().insert(
                PlayEventEntity(
                    songId = "replay_swipe_song",
                    timestamp = now - 60_000L,
                    playedMs = 180_000L,
                ),
            )
        }
        var density = Density(1f)
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                density = LocalDensity.current
                val nav = rememberNavController()
                CompositionLocalProvider(
                    LocalContainer provides container,
                    LocalNavigator provides remember(nav) { Navigator(nav, {}) },
                ) {
                    ReplayContent(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(15_000) {
            runCatching {
                val list = compose.onAllNodes(hasScrollToIndexAction(), useUnmergedTree = true)[0]
                list.performScrollToIndex(0)
                list.performScrollToNode(hasText("1 play"))
                compose.onAllNodesWithText("Swipeable Replay Track").fetchSemanticsNodes().size >= 2
            }.getOrDefault(false)
        }
        compose.waitForIdle()
        val row = compose.onAllNodesWithText("Swipeable Replay Track").onLast()
        // 60 dp drag stays below SwipeToQueue's 84 dp commit threshold (so Robolectric doesn't bind MediaController)
        // while still moving the row sideways to prove SwipeToQueue wraps Replay's top song rows.
        val far = with(density) { 60.dp.toPx() }
        fun x() = row.fetchSemanticsNode().layoutInfo.coordinates.positionInRoot().x
        val from = x()
        row.performTouchInput {
            down(Offset(30f, centerY))
            moveBy(Offset(viewConfiguration.touchSlop + 1f, 0f))
            repeat(6) { moveBy(Offset(far / 6, 0f)) }
        }
        compose.waitForIdle()
        val moved = with(density) { (x() - from).toDp().value }
        row.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue("Replay top song row should follow swipe (moved $moved dp)", moved > 20f)
    }
}
