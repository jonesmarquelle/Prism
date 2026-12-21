package com.prism.music

import com.prism.music.ui.tour.Coach
import com.prism.music.ui.tour.CoachActions
import com.prism.music.ui.tour.ShowMeCoach
import com.prism.music.ui.tour.Tour
import com.prism.music.ui.tour.TourAnchor
import com.prism.music.ui.tour.TourPlan
import com.prism.music.ui.tour.TourState
import com.prism.music.ui.tour.TourStep
import com.prism.music.ui.tour.WhatsNewReturn
import com.prism.music.ui.tour.whatsNewShowMe
import com.prism.music.ui.theme.PrismIcons
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.8.9: the "Lyrics, from everyone" card's Show me points at the player's Lyrics button, so it goes to the place and
 * then opens the player over it ([ShowMeCoach.openPlayer]); cards whose control is on a page still close the player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WhatsNewOpensPlayerTest {
    @Before fun reset() { WhatsNewReturn.clear(); Coach.skip() }
    @After fun tearDown() { WhatsNewReturn.clear(); Coach.skip() }

    /** What the card's coach step does as it starts, in order. */
    private fun prepOf(step: TourStep): List<String> {
        val plan = TourPlan(welcome = false, steps = listOf(step))
        whatsNewShowMe(plan, page = 1, step = step, here = null, tv = false) { error("the coach opens the place, not open()") }
        val run = assertNotNull(Coach.run).let { Coach.run!! }
        val done = mutableListOf<String>()
        val actions = CoachActions(go = { done += "go $it" }, setPlayerOpen = { done += if (it) "open player" else "close player" })
        run.step.prep!!.invoke(actions, TourState())
        return done
    }

    @Test fun aCardInThePlayerGoesThereThenOpensThePlayer() {
        val step = TourStep(since = 71, icon = PrismIcons.Lyrics, title = "t", body = "b", showMe = "home",
            coach = ShowMeCoach(TourAnchor.PLAYER_LYRICS, "c", openPlayer = true))
        assertEquals(listOf("close player", "go home", "open player"), prepOf(step))
    }

    @Test fun aCardOnAPageLeavesThePlayerClosed() {
        val step = TourStep(since = 71, icon = PrismIcons.Settings, title = "t", body = "b", showMe = "settings",
            coach = ShowMeCoach(TourAnchor.CROSSFADE, "c"))
        assertEquals(listOf("close player", "go settings"), prepOf(step))
    }

    @Test fun theLyricsHeadlineOf189OpensThePlayerOnItsLyricsButton() {
        // allSteps: the 1.8.9 cards join Tour.steps once versionCode is 71 (the release bump).
        val headline = Tour.allSteps.first { it.since == Tour.V1_8_9 }
        val coach = assertNotNull(headline.coach).let { headline.coach!! }
        assertEquals(TourAnchor.PLAYER_LYRICS, coach.anchor)
        assertTrue("the Lyrics button is in the player", coach.openPlayer)
    }
}
