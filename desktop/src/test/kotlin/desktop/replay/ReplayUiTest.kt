package desktop.replay

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.prism.music.data.StoryPart
import com.prism.music.ui.screens.ReplayTags
import desktop.data.DesktopDatabase
import desktop.replay.ui.ReplayHomeSection
import desktop.replay.ui.ReplayHomeTags
import desktop.replay.ui.ReplayPage
import desktop.replay.ui.ReplayPageTags
import desktop.replay.ui.StoryTags
import desktop.replay.ui.StoryView
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Replay's page, its story and Home's card, on a seeded database (made-up songs). */
@OptIn(ExperimentalTestApi::class)
class ReplayUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private var db: DesktopDatabase? = null
    @After fun close() { db?.close() }

    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true)

    private fun replayAt(now: Long): Replay {
        val d = ReplayFixtures.seeded(tmp.root, until = now).also { db = it }
        return ReplayFixtures.replay(d, tmp.root, now)
    }

    @Test fun nothingPlayedShowsTheEmptyPage() {
        rule.setContent { PrismDesktopTheme { ReplayPage(onPlaySongs = { _, _ -> }, onNavigate = {}, replay = Replay.None) } }
        node(ReplayPageTags.EMPTY).assertIsDisplayed()
    }

    @Test fun thisYearBeforeDecemberWaitsForItsRewindAndAChipPicksAnotherStretch() {
        val replay = replayAt(ReplayFixtures.at(2026, 11, 20, 12))
        var played = emptyList<String>()
        rule.setContent { PrismDesktopTheme { ReplayPage(onPlaySongs = { s, _ -> played = s.map { it.id } }, onNavigate = {}, replay = replay, storyAutoAdvance = false) } }
        rule.waitUntil(10_000) { runCatching { node(ReplayPageTags.HERO).assertExists(); true }.getOrDefault(false) }
        node(ReplayTags.HERO_LABEL).assertTextContains("2026", substring = true)
        // Rewind 2026 opens on 1 December (the phone's rule): no story yet.
        node(ReplayPageTags.NOT_YET).assertExists()
        node(ReplayPageTags.WATCH).assertDoesNotExist()
        // Play plays the stretch's top songs, most listened first.
        node(ReplayPageTags.PLAY).performClick()
        rule.waitForIdle()
        assertEquals("s0", played.first())
        // This month: a Replay, which can be watched now.
        node(ReplayPageTags.chip("MONTH")).performClick()
        rule.waitUntil(10_000) { runCatching { node(ReplayPageTags.WATCH).assertExists(); true }.getOrDefault(false) }
        node(ReplayPageTags.NOT_YET).assertDoesNotExist()
        // The clock and the calendar are there for a month with this much listening.
        rule.waitUntil(10_000) { runCatching { node(ReplayTags.CLOCK).assertExists(); node(ReplayTags.CALENDAR).assertExists(); true }.getOrDefault(false) }
    }

    @Test fun inDecemberTheRewindOpensAndArrowsMoveThroughItsStory() {
        val replay = replayAt(ReplayFixtures.at(2026, 12, 5, 12))
        rule.setContent { PrismDesktopTheme { ReplayPage(onPlaySongs = { _, _ -> }, onNavigate = {}, replay = replay, storyAutoAdvance = false) } }
        rule.waitUntil(10_000) { runCatching { node(ReplayPageTags.WATCH).assertExists(); true }.getOrDefault(false) }
        node(ReplayPageTags.WATCH).performClick()
        rule.waitUntil(20_000) { runCatching { node(StoryTags.STORY).assertExists(); true }.getOrDefault(false) }
        node(StoryTags.slide(StoryPart.INTRO)).assertExists()
        node(StoryTags.STORY).performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        node(StoryTags.slide(StoryPart.MINUTES)).assertExists()
        node(StoryTags.STORY).performKeyInput { pressKey(Key.DirectionLeft) }
        rule.waitForIdle()
        node(StoryTags.slide(StoryPart.INTRO)).assertExists()
        node(StoryTags.STORY).performKeyInput { pressKey(Key.Escape) }
        rule.waitForIdle()
        node(StoryTags.STORY).assertDoesNotExist()
        // The finished part of the year isn't kept yet: 2026 isn't over.
        assertTrue(!java.io.File(tmp.root, "rewind/2026.json").exists())
    }

    @Test fun everySlideOfARichRewindShowsInTurnAndTheLastSumsUp() {
        val story = ReplayFixtures.everySlide()
        assertEquals("missing: ${StoryPart.entries - story.parts.toSet()}", StoryPart.entries.toList(), story.parts)
        var closed = false
        rule.setContent { PrismDesktopTheme { StoryView(story, onClose = { closed = true }, onPlay = {}, autoAdvance = false) } }
        for (part in story.parts) {
            node(StoryTags.slide(part)).assertExists()
            node(StoryTags.STORY).performKeyInput { pressKey(Key.DirectionRight) }
            rule.waitForIdle()
        }
        // The last slide stays (nothing after it), with Play, Watch again and the picture.
        node(StoryTags.slide(StoryPart.SUMMARY)).assertExists()
        node(StoryTags.SHARE).assertExists()
        node(StoryTags.AGAIN).performClick()
        rule.waitForIdle()
        node(StoryTags.slide(StoryPart.INTRO)).assertExists()
        // A click on the window's right edge goes on; the left edge goes back.
        node(StoryTags.NEXT).performClick()
        rule.waitForIdle()
        node(StoryTags.slide(StoryPart.MINUTES)).assertExists()
        node(StoryTags.BACK).performClick()
        rule.waitForIdle()
        node(StoryTags.slide(StoryPart.INTRO)).assertExists()
        node(StoryTags.CLOSE).performClick()
        assertTrue(closed)
    }

    @Test fun homesReplayCardOpensReplayAndInDecemberItsRewind() {
        val replay = replayAt(ReplayFixtures.at(2026, 12, 5, 12))
        var went: Route? = null
        rule.setContent { PrismDesktopTheme { ReplayHomeSection(replay, onNavigate = { went = it }) } }
        rule.waitUntil(10_000) { runCatching { node(ReplayHomeTags.YEAR).assertExists(); true }.getOrDefault(false) }
        node(ReplayHomeTags.YEAR).performClick()
        rule.waitForIdle()
        assertEquals(Route.Replay, went)
        assertEquals("y2026", replay.storyRequests.value)
    }
}
