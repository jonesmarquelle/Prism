package desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import desktop.app.SingleInstance
import desktop.player.RepeatMode
import desktop.ui.debug.FakePlayer
import desktop.ui.input.ShortcutActions
import desktop.ui.input.handleDesktopKey
import desktop.ui.mini.MiniPlayerPosition
import desktop.ui.mini.ScreenRect
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DesktopUnitTest {

    @Test
    fun singleInstancePrimaryAcquiresLockAndSecondaryNotifiesPrimary() {
        val dir = Files.createTempDirectory("prism-single-instance-test").toFile()
        try {
            val activated = CountDownLatch(1)
            val first = SingleInstance.acquire(dir) { activated.countDown() }
            assertTrue("First instance should be Primary", first is SingleInstance.AcquireResult.Primary)
            val primary = first as SingleInstance.AcquireResult.Primary
            primary.use {
                val second = SingleInstance.acquire(dir) { }
                assertTrue("Second instance should be Secondary", second is SingleInstance.AcquireResult.Secondary)
                assertTrue("Secondary should notify Primary", (second as SingleInstance.AcquireResult.Secondary).notifiedPrimary)
                assertTrue("Primary callback should fire", activated.await(3, TimeUnit.SECONDS))
            }

            // After primary closes, a new instance can acquire the lock again.
            val third = SingleInstance.acquire(dir) { }
            assertTrue("Third instance after close should be Primary", third is SingleInstance.AcquireResult.Primary)
            (third as SingleInstance.AcquireResult.Primary).close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun miniPlayerPositionClampsToExistingScreenAndPersists() {
        val primary = ScreenRect(0, 0, 1920, 1080)
        val secondary = ScreenRect(1920, 0, 1920, 1080)

        // Valid saved position on second monitor is preserved
        val onSecond = MiniPlayerPosition.resolve(2100 to 120, 340, 120, listOf(primary, secondary))
        assertEquals(2100 to 120, onSecond)

        // When second monitor is unplugged, falls back to primary top-right
        val afterUnplug = MiniPlayerPosition.resolve(2100 to 120, 340, 120, listOf(primary))
        assertTrue(afterUnplug.first in primary.x..(primary.right - 340))
        assertTrue(afterUnplug.second in primary.y..(primary.bottom - 120))

        // Persistence round-trip
        val dir = Files.createTempDirectory("prism-mini-pos-test").toFile()
        try {
            val file = dir.resolve("window-state.properties")
            MiniPlayerPosition.save(file, 450, 220)
            assertEquals(450 to 220, MiniPlayerPosition.load(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keyboardShortcutsDispatchAndRespectTextFocus() {
        var toggledPlay = 0
        var nextCount = 0
        var prevCount = 0
        var volDelta = 0f
        var lyricsCount = 0
        var miniCount = 0
        var searchCount = 0
        var backCount = 0
        var escaped = false

        val actions = ShortcutActions(
            onTogglePlay = { toggledPlay++ },
            onNext = { nextCount++ },
            onPrevious = { prevCount++ },
            onVolumeDelta = { volDelta += it },
            onToggleLyrics = { lyricsCount++ },
            onToggleMiniPlayer = { miniCount++ },
            onFocusSearch = { searchCount++ },
            onBack = { backCount++ },
            onEscape = { escaped = true; true },
        )

        // Space works when no text field is focused, ignored when focused
        assertTrue(handleDesktopKey(Key.Spacebar, KeyEventType.KeyDown, false, false, false, false, actions))
        assertFalse(handleDesktopKey(Key.Spacebar, KeyEventType.KeyDown, false, false, false, true, actions))
        assertEquals(1, toggledPlay)

        // Slash ignored when typing, focuses search when not typing
        assertFalse(handleDesktopKey(Key.Slash, KeyEventType.KeyDown, false, false, false, true, actions))
        assertTrue(handleDesktopKey(Key.Slash, KeyEventType.KeyDown, false, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.K, KeyEventType.KeyDown, true, false, false, true, actions))
        assertEquals(2, searchCount)

        // Transport, volume, lyrics, mini, back, escape
        assertTrue(handleDesktopKey(Key.DirectionRight, KeyEventType.KeyDown, true, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.DirectionLeft, KeyEventType.KeyDown, true, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.DirectionUp, KeyEventType.KeyDown, true, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.DirectionDown, KeyEventType.KeyDown, true, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.L, KeyEventType.KeyDown, true, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.M, KeyEventType.KeyDown, true, false, false, false, actions))
        assertTrue(handleDesktopKey(Key.DirectionLeft, KeyEventType.KeyDown, false, true, false, false, actions))
        assertTrue(handleDesktopKey(Key.Escape, KeyEventType.KeyDown, false, false, false, false, actions))

        assertEquals(1, nextCount)
        assertEquals(1, prevCount)
        assertEquals(0f, volDelta, 0.001f)
        assertEquals(1, lyricsCount)
        assertEquals(1, miniCount)
        assertEquals(1, backCount)
        assertTrue(escaped)
    }

    @Test
    fun fakePlayerQueueMoveRemoveAndPreviousBehavior() {
        val player = FakePlayer.withDemoQueue()
        // Position is 84s (> 3s): previous restarts current track
        player.previous()
        assertEquals(0L, player.state.value.positionMs)
        assertEquals(0, player.state.value.index)

        // Move index 0 to index 2 -> current index follows moved track
        player.move(0, 2)
        assertEquals(2, player.state.value.index)
        assertEquals("Neon Harbor", player.state.value.current?.title)

        // Repeat ONE keeps index on next()
        player.setRepeat(RepeatMode.ONE)
        player.next()
        assertEquals(2, player.state.value.index)

        // Remove current item updates queue cleanly
        player.removeAt(2)
        assertEquals(5, player.state.value.queue.size)
        assertTrue(player.state.value.queue.none { it.title == "Neon Harbor" })
    }

    @Test
    fun navigatorTracksBackAndForwardHistory() {
        val nav = DesktopNavigator(Route.Home)
        assertFalse(nav.canGoBack)
        nav.navigate(Route.Explore)
        nav.navigate(Route.Search("jazz"))
        assertTrue(nav.canGoBack)
        assertTrue(nav.back())
        assertEquals(Route.Explore, nav.current)
        assertTrue(nav.canGoForward)
        assertTrue(nav.forward())
        assertEquals(Route.Search("jazz"), nav.current)
    }
}
