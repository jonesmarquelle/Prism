package desktop.ui.gaps

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.PlayerGesture
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.player.PlayerBarMenuTags
import desktop.ui.player.PlayerGestureActions
import desktop.ui.player.SleepTimer
import desktop.ui.player.SleepTimerTags
import desktop.ui.player.runPlayerGesture
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The sleep timer on the desktop (the phone's SleepTimerDialog and SleepBadge): from the player bar's ⋯ and the full
 * player's ⋯, the minutes, End of song and a time of your own, the time left shown while it runs, and Turn off.
 */
@OptIn(ExperimentalTestApi::class)
class SleepTimerUiTest {
    @get:Rule val rule = createComposeRule()

    private val songs = listOf(
        Song("t1", "Made-up Lantern", listOf(ArtistRef("Made-up Band")), durationSec = 200),
        Song("t2", "Made-up Harbor", listOf(ArtistRef("Made-up Band")), durationSec = 180),
    )
    private val now = 1_000_000_000L
    private val player = FakePlayer().apply { clock = { now }; playQueue(songs, 0) }

    private fun node(tag: String): SemanticsNodeInteraction = rule.onNodeWithTag(tag, useUnmergedTree = true)
    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun shell() {
        rule.setContent {
            PrismDesktopTheme { PrismDesktopShell(player = player, searchSource = SearchSource { SearchSections() }) }
        }
        rule.waitForIdle()
    }

    private fun openFromBar() {
        node(PlayerBarMenuTags.BUTTON).performClick()
        rule.waitForIdle()
        node(PlayerBarMenuTags.SLEEP).performClick()
        rule.waitForIdle()
        assertTrue("the timer opens", exists(SleepTimerTags.DIALOG))
    }

    @Test fun aChoiceInMinutesSetsItAndTheBarShowsTheTimeLeft() {
        shell()
        assertFalse("no badge with no timer", exists(SleepTimerTags.BADGE))
        openFromBar()
        node(SleepTimerTags.minutes(15)).performClick()
        rule.waitForIdle()
        assertEquals(now + 15 * 60_000L, player.state.value.sleepAtMs)
        assertFalse("the dialog closes", exists(SleepTimerTags.DIALOG))
        assertTrue("the time left shows on the bar", exists(SleepTimerTags.BADGE))
    }

    @Test fun theBadgeOpensTheTimerAndTurnOffEndsIt() {
        player.setSleepTimer(30)
        shell()
        node(SleepTimerTags.BADGE).performClick()
        rule.waitForIdle()
        node(SleepTimerTags.STATE).assertTextContains("Stops in", substring = true)
        node(SleepTimerTags.OFF).performClick()
        rule.waitForIdle()
        assertEquals(0L, player.state.value.sleepAtMs)
        assertFalse(player.state.value.sleepEndOfSong)
        assertFalse("the badge goes", exists(SleepTimerTags.BADGE))
    }

    @Test fun endOfSong() {
        shell()
        openFromBar()
        node(SleepTimerTags.END_OF_SONG).performClick()
        rule.waitForIdle()
        assertTrue(player.state.value.sleepEndOfSong)
        assertEquals(0L, player.state.value.sleepAtMs)
        assertTrue(exists(SleepTimerTags.BADGE))
        rule.onNodeWithTag(SleepTimerTags.BADGE).assertTextContains("Song end", substring = true)
    }

    @Test fun aTimeOfYourOwn() {
        shell()
        openFromBar()
        node(SleepTimerTags.CUSTOM).performClick()
        rule.waitForIdle()
        node(SleepTimerTags.HOURS).performTextClearance()
        node(SleepTimerTags.HOURS).performTextInput("1")
        node(SleepTimerTags.MINUTES).performTextClearance()
        node(SleepTimerTags.MINUTES).performTextInput("5")
        rule.waitForIdle()
        node(SleepTimerTags.START).performClick()
        rule.waitForIdle()
        assertEquals(now + 65 * 60_000L, player.state.value.sleepAtMs)
    }

    @Test fun nothingToStartAtNoTime() {
        shell()
        openFromBar()
        node(SleepTimerTags.CUSTOM).performClick()
        rule.waitForIdle()
        node(SleepTimerTags.HOURS).performTextClearance()
        node(SleepTimerTags.MINUTES).performTextClearance()
        rule.waitForIdle()
        node(SleepTimerTags.START).assertIsNotEnabled()
    }

    @Test fun theFullPlayersMenuHasIt() {
        shell()
        node("player_bar_cover").performClick()
        rule.waitForIdle()
        node("full_player_menu").performClick()
        rule.waitForIdle()
        // Sleep is one of the menu's own items (in the list or under More, as the menu is laid out).
        if (!exists("player_menu_sleep") && !exists("player_menu_tile_sleep")) { node("player_menu_more").performClick(); rule.waitForIdle() }
        node(if (exists("player_menu_tile_sleep")) "player_menu_tile_sleep" else "player_menu_sleep").performClick()
        rule.waitForIdle()
        assertTrue(exists(SleepTimerTags.DIALOG))
        node(SleepTimerTags.minutes(45)).performClick()
        rule.waitForIdle()
        assertEquals(now + 45 * 60_000L, player.state.value.sleepAtMs)
        assertTrue("the time left shows under the title", exists(SleepTimerTags.BADGE))
    }

    @Test fun theRules() {
        // Rounded up as the phone shows it: the last seconds are "1 min".
        assertEquals(1L, SleepTimer.minutesLeft(now + 20_000, now))
        assertEquals(15L, SleepTimer.minutesLeft(now + 15 * 60_000L - 1, now))
        assertEquals(12 to 0, SleepTimer.clampCustom(14, 30))
        assertEquals(2 to 59, SleepTimer.clampCustom(2, 80))
        assertNull(SleepTimer.shortLabel(PlayerState(), now))
        assertEquals("Song end", SleepTimer.shortLabel(PlayerState(sleepEndOfSong = true), now))
        assertEquals("5 min", SleepTimer.shortLabel(PlayerState(sleepAtMs = now + 5 * 60_000L - 1), now))
        assertEquals(listOf(5, 10, 15, 30, 45, 60, 90), SleepTimer.MINUTES)
    }

    @Test fun theCoversSleepActionOpensIt() {
        val log = mutableListOf<String>()
        runPlayerGesture(PlayerGesture.SLEEP, PlayerGestureActions(sleep = { log += "sleep" }))
        assertEquals(listOf("sleep"), log)
    }
}
