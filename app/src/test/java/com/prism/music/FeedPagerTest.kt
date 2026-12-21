package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.prism.music.ui.screens.FeedPager
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.9.0 swipe feed: up is the next card, down the one before, and each card that settles is told to the feed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FeedPagerTest {
    @get:Rule val compose = createComposeRule()

    private val settled = mutableListOf<Int>()

    private fun feed(count: Int = 5) {
        compose.setContent {
            Box(Modifier.size(360.dp, 640.dp)) {
                FeedPager(count, key = { "card$it" }, onSettled = { settled += it }) { page -> Text("Card $page") }
            }
        }
        compose.waitForIdle()
    }

    @Test fun swipeUpForTheNextDownForTheOneBefore() {
        feed()
        assertEquals(listOf(0), settled)
        compose.onNodeWithText("Card 0").assertExists()
        // Only the card on screen is made (its player is the feed's, not the next page's).
        compose.onNodeWithText("Card 1").assertDoesNotExist()

        compose.onNodeWithTag("feedPager").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertEquals(listOf(0, 1), settled)
        compose.onNodeWithText("Card 1").assertExists()

        compose.onNodeWithTag("feedPager").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithTag("feedPager").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(listOf(0, 1, 2, 1), settled)
        compose.onNodeWithText("Card 1").assertExists()
    }

    @Test fun theFirstCardCannotGoBackAndTheLastStays() {
        feed(count = 2)
        compose.onNodeWithTag("feedPager").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(listOf(0), settled)
        compose.onNodeWithTag("feedPager").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithTag("feedPager").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertEquals(listOf(0, 1), settled)
    }
}
