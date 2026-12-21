package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTheme
import com.prism.music.ui.tour.BackToWhatsNew
import com.prism.music.ui.tour.TourPlan
import com.prism.music.ui.tour.TourStep
import com.prism.music.ui.tour.TourTopic
import com.prism.music.ui.tour.WhatsNewReturn
import com.prism.music.ui.tour.whatsNewShowMe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I105 (1.8.9): tapping "Show me" on card 1 of 2 in What's new opens the setting, and pressing Back returns to What's
 * new on card 2; pressing Back after "Show me" on the last card does not reopen What's new.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp", application = android.app.Application::class)
class WhatsNewShowMeReturnTest {
    @get:Rule val compose = createComposeRule()

    @Before fun reset() = WhatsNewReturn.clear()
    @After fun tearDown() = WhatsNewReturn.clear()

    private fun twoCardPlan() = TourPlan(
        welcome = false,
        steps = listOf(
            TourStep(since = 71, icon = PrismIcons.Settings, title = "Card 1", body = "First card", showMe = "settings"),
            TourStep(since = 71, icon = PrismIcons.Settings, title = "Card 2", body = "Second card", showMe = "settings"),
        ),
    )

    @Test fun showMeOnCard1ThenBackReturnsToCard2() {
        lateinit var nav: NavHostController
        var returned by mutableStateOf<TourPlan?>(null)
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                nav = rememberNavController()
                CompositionLocalProvider(LocalNavigator provides remember(nav) { Navigator(nav, {}) }) {
                    NavHost(nav, startDestination = "home") {
                        composable("home") { Box {} }
                        composable("settings") { Box {} }
                    }
                    BackToWhatsNew { returned = it }
                }
            }
        }
        compose.waitForIdle()
        val plan = twoCardPlan()
        val from = nav.currentBackStackEntry?.id
        compose.runOnUiThread {
            whatsNewShowMe(plan, page = 1, step = plan.steps[0], here = from, tv = false) { nav.navigate(it) }
        }
        compose.waitForIdle()
        assertEquals("settings", nav.currentDestination?.route)

        compose.runOnUiThread { nav.popBackStack() }
        compose.waitForIdle()
        assertEquals("home", nav.currentDestination?.route)
        assertEquals("What's new should reopen at card 2 (page index 2)", 2, returned?.start)
    }

    @Test fun showMeOnLastCardThenBackDoesNotLoop() {
        lateinit var nav: NavHostController
        var returned by mutableStateOf<TourPlan?>(null)
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                nav = rememberNavController()
                CompositionLocalProvider(LocalNavigator provides remember(nav) { Navigator(nav, {}) }) {
                    NavHost(nav, startDestination = "home") {
                        composable("home") { Box {} }
                        composable("settings") { Box {} }
                    }
                    BackToWhatsNew { returned = it }
                }
            }
        }
        compose.waitForIdle()
        val plan = twoCardPlan()
        val from = nav.currentBackStackEntry?.id
        compose.runOnUiThread {
            whatsNewShowMe(plan, page = 2, step = plan.steps[1], here = from, tv = false) { nav.navigate(it) }
        }
        compose.waitForIdle()
        compose.runOnUiThread { nav.popBackStack() }
        compose.waitForIdle()
        assertNull("last card should not reopen What's new on Back", returned)
    }
}
