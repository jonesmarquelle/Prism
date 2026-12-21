package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.components.SongActionsSheet
import com.prism.music.ui.player.InlineQueue
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I242 (#771): "Not for me" from a queued song's ⋯ also takes it out of the queue, with the queue's own Undo bar (which
 * puts it back in its place and takes the mark off). From any other list it only marks the song.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi")
class QueueNotForMeTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val list = (0 until 6).map { Song("s$it", "Song $it") }
    private val all = list.map { it.id }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.userQueued.value = emptySet()
        c.library.dislikedIds.value = emptySet()
        c.player.playQueue(list, 0, QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest"))
        c.player.refreshForTest()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.userQueued.value = emptySet()
        c.library.dislikedIds.value = emptySet()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
    private fun playing() = player.currentMediaItem?.mediaId

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun showQueue() = show { Box(Modifier.height(1800.dp)) { InlineQueue(onRevealPlayer = {}, onHidePlayer = {}) } }

    private fun tap(text: String) {
        compose.onNodeWithText(text, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        c.player.refreshForTest()
        compose.waitForIdle()
    }

    private fun notForMe(title: String) {
        compose.onNodeWithContentDescription(tr(R.string.more_for, title), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        tap(tr(R.string.not_for_me))
    }

    @Test fun fromTheQueueItIsMarkedAndTakenOutAndUndoPutsItBack() {
        showQueue()
        notForMe("Song 2")
        assertTrue("marked", c.library.isDisliked("s2"))
        assertEquals("taken out", all - "s2", ids())
        assertEquals("what plays is left alone", "s0", playing())
        compose.onNodeWithText(tr(R.string.removed, "Song 2")).assertExists()
        tap(tr(R.string.undo))
        assertEquals("back in its place", all, ids())
        assertFalse("the mark is gone", c.library.isDisliked("s2"))
    }

    @Test fun onThePlayingSongItGoesOnToTheNext() {
        showQueue()
        notForMe("Song 0")
        assertEquals(all - "s0", ids())
        assertEquals("s1", playing())
        tap(tr(R.string.undo))
        assertEquals(all, ids())
        assertFalse(c.library.isDisliked("s0"))
    }

    @Test fun onThePlayingSongAtTheEndUndoPutsItBackAtTheEnd() {
        player.seekTo(5, 0)
        c.player.refreshForTest()
        showQueue()
        notForMe("Song 5")
        assertEquals(all - "s5", ids())
        tap(tr(R.string.undo))
        assertEquals(all, ids())
    }

    @Test fun undoLikesItAgainWhenMarkingItUnlikedIt() {
        fun liked(want: Boolean) = runBlocking { withTimeout(10_000) { c.library.likedIds.first { ("s2" in it) == want } } }
        c.library.setLiked(list[2], true)
        liked(true)
        showQueue()
        notForMe("Song 2")
        liked(false)
        tap(tr(R.string.undo))
        liked(true)
    }

    @Test fun fromAListItIsOnlyMarked() {
        show { SongActionsSheet(list[2]) {} }
        tap(tr(R.string.not_for_me))
        assertTrue(c.library.isDisliked("s2"))
        assertEquals("still queued", all, ids())
    }
}
