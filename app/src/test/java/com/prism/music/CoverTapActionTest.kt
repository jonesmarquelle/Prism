package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PlayerGesture
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.player.coverTapsAndHolds
import com.prism.music.ui.player.fullBleedShowsIn
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9.5 (I37, #624): choosing what a single tap on the player's cover does.
 * Default is [PlayerGesture.NONE]; Cover layout / full-screen video still toggles the controls deck;
 * every cover gesture choice fires on a single tap and persists independently of `#464` (`lyrics_cover_plays`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class CoverTapActionTest {
    @get:Rule val compose = createComposeRule()

    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun clean() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    @Test fun defaultCoverTapIsNoneAndFullBleedAndImmersiveAreCoverChoices() {
        assertEquals(PlayerGesture.NONE, AppSettings().gestures.coverTap)
        val coverChoices = PlayerGesture.choices()
        assertTrue(PlayerGesture.PLAY_PAUSE in coverChoices)
        assertTrue(PlayerGesture.LYRICS in coverChoices)
        assertTrue(PlayerGesture.QUEUE in coverChoices)
        assertTrue(PlayerGesture.LIKE in coverChoices)
        assertTrue(PlayerGesture.FULL_BLEED in coverChoices)
        assertTrue(PlayerGesture.IMMERSIVE in coverChoices)
        assertTrue(PlayerGesture.NONE in coverChoices)
        // Mini-player-only gestures stay out of cover choices, and cover-only layouts stay out of mini choices.
        val miniChoices = PlayerGesture.choices(mini = true)
        assertFalse(PlayerGesture.FULL_BLEED in miniChoices)
        assertFalse(PlayerGesture.IMMERSIVE in miniChoices)
    }

    @Test fun singleTapRunsChosenGesture() {
        val fired = mutableListOf<PlayerGesture>()
        var current = PlayerGesture.PLAY_PAUSE
        val state = androidx.compose.runtime.mutableStateOf(current)
        compose.setContent {
            Box(
                Modifier
                    .size(200.dp)
                    .testTag("cover")
                    .coverTapsAndHolds(
                        panelOpen = false,
                        tapShowsDeck = false,
                        coverTap = state.value,
                        doubleTap = PlayerGesture.NONE,
                        longPress = PlayerGesture.NONE,
                        seekStep = 10,
                        onToggleDeck = {},
                        onTapGesture = { fired += it },
                        onSeekSide = {},
                        onDoubleTapGesture = {},
                        onLongPressGesture = {},
                    ),
            )
        }
        val toTest = listOf(
            PlayerGesture.PLAY_PAUSE,
            PlayerGesture.LYRICS,
            PlayerGesture.QUEUE,
            PlayerGesture.LIKE,
            PlayerGesture.FULL_BLEED,
            PlayerGesture.IMMERSIVE,
            PlayerGesture.MENU,
        )
        for (choice in toTest) {
            state.value = choice
            compose.waitForIdle()
            compose.onNodeWithTag("cover").performTouchInput { click() }
            compose.waitForIdle()
        }
        assertEquals(toTest, fired)
    }

    @Test fun defaultNoneDoesNothingOnTap() {
        var taps = 0
        var deck = 0
        compose.setContent {
            Box(
                Modifier
                    .size(200.dp)
                    .testTag("cover")
                    .coverTapsAndHolds(
                        panelOpen = false,
                        tapShowsDeck = false,
                        coverTap = PlayerGesture.NONE,
                        doubleTap = PlayerGesture.NONE,
                        longPress = PlayerGesture.NONE,
                        seekStep = 10,
                        onToggleDeck = { deck++ },
                        onTapGesture = { taps++ },
                        onSeekSide = {},
                        onDoubleTapGesture = {},
                        onLongPressGesture = {},
                    ),
            )
        }
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(0, taps)
        assertEquals(0, deck)
    }

    @Test fun coverLayoutTapShowsDeckTakesPrecedence() {
        var taps = 0
        var deck = 0
        compose.setContent {
            Box(
                Modifier
                    .size(200.dp)
                    .testTag("cover")
                    .coverTapsAndHolds(
                        panelOpen = false,
                        tapShowsDeck = true,
                        coverTap = PlayerGesture.PLAY_PAUSE,
                        doubleTap = PlayerGesture.NONE,
                        longPress = PlayerGesture.NONE,
                        seekStep = 10,
                        onToggleDeck = { deck++ },
                        onTapGesture = { taps++ },
                        onSeekSide = {},
                        onDoubleTapGesture = {},
                        onLongPressGesture = {},
                    ),
            )
        }
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, deck)
        assertEquals(0, taps)
    }

    @Test fun coverTapPersistsIndependentlyOfLyricsCoverPlays() {
        repo.setGesture("cover_tap", PlayerGesture.FULL_BLEED)
        repo.setLyricsCoverPlays(true)
        val deadline = System.currentTimeMillis() + 5_000
        while ((repo.stored.value.gestures.coverTap != PlayerGesture.FULL_BLEED || !repo.stored.value.behavior.lyricsCoverPlays) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertEquals(PlayerGesture.FULL_BLEED, repo.stored.value.gestures.coverTap)
        assertTrue(repo.stored.value.behavior.lyricsCoverPlays)
    }

    // ---- Second-read fixes (1.8.9.5 I37)

    private class Log { val taps = mutableListOf<PlayerGesture>(); var deck = 0; val seeks = mutableListOf<Boolean>(); val doubles = mutableListOf<PlayerGesture>(); val holds = mutableListOf<PlayerGesture>() }

    private fun setCover(
        log: Log, coverTap: PlayerGesture, doubleTap: PlayerGesture = PlayerGesture.NONE, longPress: PlayerGesture = PlayerGesture.NONE,
        panelOpen: Boolean = false, tapShowsDeck: Boolean = false,
    ) = compose.setContent {
        Box(
            Modifier.size(200.dp).testTag("cover").coverTapsAndHolds(
                panelOpen = panelOpen, tapShowsDeck = tapShowsDeck, coverTap = coverTap, doubleTap = doubleTap, longPress = longPress, seekStep = 10,
                onToggleDeck = { log.deck++ }, onTapGesture = { log.taps += it }, onSeekSide = { log.seeks += it },
                onDoubleTapGesture = { log.doubles += it }, onLongPressGesture = { log.holds += it },
                nowMs = { compose.mainClock.currentTime },
            ),
        )
    }

    @Test fun seekSidesSingleTapFiresAfterTheDoubleTapTimeout() {
        val log = Log()
        setCover(log, PlayerGesture.PLAY_PAUSE, doubleTap = PlayerGesture.SEEK_SIDES)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals("waits for a possible second tap", emptyList<PlayerGesture>(), log.taps)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(listOf(PlayerGesture.PLAY_PAUSE), log.taps)
        assertTrue(log.seeks.isEmpty())
    }

    @Test fun seekSidesDoubleTapSeeksAndDoesNotRunTheCoverTap() {
        val log = Log()
        setCover(log, PlayerGesture.PLAY_PAUSE, doubleTap = PlayerGesture.SEEK_SIDES)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("cover").performTouchInput { doubleClick(Offset(width * 0.9f, height / 2f)) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(true), log.seeks)
        assertTrue(log.taps.isEmpty())
    }

    @Test fun aThirdQuickTapSeeksAgainInItsHalfInsteadOfRunningTheCoverTap() {
        val log = Log()
        setCover(log, PlayerGesture.PLAY_PAUSE, doubleTap = PlayerGesture.SEEK_SIDES)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("cover").performTouchInput { doubleClick(Offset(width * 0.1f, height / 2f)) }
        compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithTag("cover").performTouchInput { click(Offset(width * 0.1f, height / 2f)) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(false, false), log.seeks)
        assertTrue("the third tap must not pause", log.taps.isEmpty())
    }

    @Test fun aSingleTapLongAfterTheSeekingDoubleTapRunsTheCoverTap() {
        val log = Log()
        setCover(log, PlayerGesture.PLAY_PAUSE, doubleTap = PlayerGesture.SEEK_SIDES)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("cover").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(PlayerGesture.PLAY_PAUSE), log.taps)
        assertEquals(1, log.seeks.size)
    }

    @Test fun longPressStillWorksWithACoverTapSet() {
        val log = Log()
        setCover(log, PlayerGesture.PLAY_PAUSE, longPress = PlayerGesture.LYRICS)
        compose.onNodeWithTag("cover").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf(PlayerGesture.LYRICS), log.holds)
        assertTrue(log.taps.isEmpty())
    }

    @Test fun panelOpenDoesNothing() {
        val log = Log()
        setCover(log, PlayerGesture.PLAY_PAUSE, doubleTap = PlayerGesture.SEEK_SIDES, longPress = PlayerGesture.LYRICS, panelOpen = true, tapShowsDeck = true)
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.onNodeWithTag("cover").performTouchInput { doubleClick() }
        compose.onNodeWithTag("cover").performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(log.taps.isEmpty() && log.seeks.isEmpty() && log.doubles.isEmpty() && log.holds.isEmpty())
        assertEquals(0, log.deck)
    }

    @Test fun theDeckNeverRunsTheCoverTapButKeepsDoubleTapAndLongPress() {
        val log = Log()
        // What NowPlaying hands the controls deck: the single-tap choice is dropped.
        setCover(log, PlayerGesture.NONE, doubleTap = PlayerGesture.LIKE, longPress = PlayerGesture.LYRICS)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("cover").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(log.taps.isEmpty())
        compose.onNodeWithTag("cover").performTouchInput { doubleClick() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(PlayerGesture.LIKE), log.doubles)
        compose.onNodeWithTag("cover").performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(PlayerGesture.LYRICS), log.holds)
    }

    @Test fun fullBleedShowsOnlyWhereTheLayoutReadsIt() {
        for (l in com.prism.music.data.prefs.PlayerLayout.entries) {
            val shows = fullBleedShowsIn(l, wide = false)
            assertEquals(l.name, l != com.prism.music.data.prefs.PlayerLayout.VINYL && l != com.prism.music.data.prefs.PlayerLayout.CASSETTE, shows)
            assertFalse(fullBleedShowsIn(l, wide = true))
        }
    }
    /** A16 check: the third tap lands a double tap's wait after its press, so the label must outlast the chain by that. */
    @Test fun theSeekLabelOutlastsTheChainByADoubleTapsWait() {
        assertTrue(com.prism.music.ui.player.SEEK_LABEL_MS >= com.prism.music.ui.player.SEEK_CHAIN_MS + 300)
    }

    /** A16 check: the Tap choice named the setting as its Undo bar and the Player page do ("Edge-to-edge cover"). */
    @Test fun fullBleedIsNamedAsTheSettingIs() {
        assertEquals(com.prism.music.tr(com.prism.music.R.string.edge_to_edge_cover), PlayerGesture.FULL_BLEED.label)
    }
}
