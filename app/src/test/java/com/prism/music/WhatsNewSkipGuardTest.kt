package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.theme.PrismTheme
import com.prism.music.ui.tour.TourOverlay
import com.prism.music.ui.tour.TourPlan
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #539: What's new flashed and closed by itself on a phone in Chinese, most likely an ad-skipping tool tapping its Skip
 * the moment it appeared. A tap on Skip in What's new's first 800 ms is ignored (no one reads and taps that fast); one
 * after that closes it as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp", application = android.app.Application::class)
class WhatsNewSkipGuardTest {
    @get:Rule val compose = createComposeRule()

    private var closed by mutableIntStateOf(0)

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                val nav = rememberNavController()
                CompositionLocalProvider(LocalNavigator provides remember(nav) { Navigator(nav, {}) }) {
                    if (closed == 0) TourOverlay(TourPlan(welcome = false, steps = emptyList()), onOpen = {}, onDone = { closed++ })
                }
            }
        }
        compose.mainClock.advanceTimeBy(16)
    }

    private fun skip() = compose.onNodeWithText(tr(R.string.skip_tour))

    @Test fun aSkipTapAtOneTenthOfASecondLeavesItOpenAndOneAtASecondClosesIt() {
        show()
        compose.mainClock.advanceTimeBy(84)
        skip().performClick()
        compose.mainClock.advanceTimeBy(32)
        assertEquals("a tap 0.1 s after it opened is ignored", 0, closed)
        skip().assertExists()

        compose.mainClock.advanceTimeBy(900)
        skip().performClick()
        assertEquals("a tap after a second closes it", 1, closed)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(32)
        skip().assertDoesNotExist()
    }
}
