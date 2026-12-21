package desktop.ui.tour

import android.content.FilePrefs
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopTourTest {
    @get:Rule
    val temp = TemporaryFolder()

    @get:Rule
    val rule = createComposeRule()

    @After
    fun tearDown() {
        DesktopCoach.skip()
    }

    @Test
    fun tourStoreShowsFirstStepsOnceAndWhatsNewOnlyOnUpgrade() {
        val file = temp.newFile("tour.json")
        val v1 = DesktopTourStore(FilePrefs(file), currentVersion = "1.9.0")
        assertTrue(v1.shouldShowFirstSteps())
        assertFalse("Fresh install must not show What's new", v1.shouldShowWhatsNew())

        v1.markFirstStepsDone()
        assertFalse(v1.shouldShowFirstSteps())
        assertFalse(v1.shouldShowWhatsNew())

        val v2 = DesktopTourStore(FilePrefs(file), currentVersion = "1.9.1")
        assertFalse(v2.shouldShowFirstSteps())
        assertTrue("Upgrading user should see What's new once", v2.shouldShowWhatsNew())

        v2.markWhatsNewSeen()
        assertFalse(v2.shouldShowWhatsNew())
    }

    @Test
    fun firstStepsRunsOnceAndCanBeSkippedOrFinished() {
        val file = temp.newFile("tour-skip.json")
        val store = DesktopTourStore(FilePrefs(file), currentVersion = "1.9.0")
        val player = FakePlayer.withDemoQueue().apply { setVolume(0f) }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = SearchSource { SearchSections() },
                    tourStore = store,
                )
            }
        }
        rule.waitForIdle()

        // First steps auto-started on fresh install.
        rule.onNodeWithTag(DesktopCoachTags.LAYER).assertIsDisplayed()
        rule.onNodeWithTag(DesktopCoachTags.CAPTION).assertIsDisplayed()

        // Advance one step then go back, then skip.
        rule.onNodeWithTag(DesktopCoachTags.NEXT).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(DesktopCoachTags.BACK).assertIsDisplayed()
        rule.onNodeWithTag(DesktopCoachTags.SKIP).performClick()
        rule.waitForIdle()

        assertNull("Coach should be closed after Skip", DesktopCoach.run)
        assertTrue("First steps should be marked done after Skip", store.firstStepsDone)
    }

    @Test
    fun guideFiltersTopicsAndTriggersFirstStepsAndWhatsNew() {
        var firstStepsClicked = 0
        var whatsNewClicked = 0
        var showMeTopic: DesktopGuideTopic? = null

        rule.setContent {
            PrismDesktopTheme {
                DesktopGuideScreen(
                    onTakeFirstSteps = { firstStepsClicked++ },
                    onOpenWhatsNew = { whatsNewClicked++ },
                    onShowMe = { showMeTopic = it },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(DesktopTourTags.GUIDE_SCREEN).assertIsDisplayed()
        rule.onNodeWithTag("${DesktopTourTags.GUIDE_TOPIC}playing").assertIsDisplayed()

        rule.onNodeWithTag(DesktopTourTags.GUIDE_FIRST_STEPS).performClick()
        rule.onNodeWithTag(DesktopTourTags.GUIDE_WHATS_NEW).performClick()
        rule.onNodeWithTag("${DesktopTourTags.GUIDE_SHOW_ME}playing").performClick()
        rule.waitForIdle()

        assertEquals(1, firstStepsClicked)
        assertEquals(1, whatsNewClicked)
        assertEquals("playing", showMeTopic?.id)

        rule.onNodeWithTag(DesktopTourTags.GUIDE_SEARCH).performTextInput("zzzzzz_no_match")
        rule.waitForIdle()
        rule.onNodeWithTag(DesktopTourTags.GUIDE_NOTHING).assertIsDisplayed()
    }

    @Test
    fun whatsNewDialogStepsThroughPagesAndCloses() {
        var dismissed = false
        rule.setContent {
            PrismDesktopTheme {
                DesktopWhatsNewDialog(version = "1.9.0", onDismiss = { dismissed = true })
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(DesktopTourTags.WHATS_NEW_DIALOG).assertIsDisplayed()
        // Five pages: the intro, Ambient, links, Blend, and phone/desktop sync (last).
        repeat(4) {
            rule.onNodeWithTag(DesktopTourTags.WHATS_NEW_NEXT).performClick()
            rule.waitForIdle()
        }
        rule.onNodeWithText(com.prism.music.tr(com.prism.music.R.string.tour_sync_title)).assertIsDisplayed()
        rule.onNodeWithTag(DesktopTourTags.WHATS_NEW_DONE).performClick()
        rule.waitForIdle()
        assertTrue(dismissed)
    }
}
