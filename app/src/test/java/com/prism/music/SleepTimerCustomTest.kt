package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.player.SleepTimerDialog
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

/** I133 (#686): Custom hours + minutes choice in SleepTimerDialog (1 min to 12 h). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp", application = Application::class)
class SleepTimerCustomTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @After fun close() = made.closeAfterTest()

    private fun openDialog(onDismiss: () -> Unit = {}) {
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    SleepTimerDialog(onDismiss = onDismiss)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun customOneHourTwentyMinutesSetsSleepAtEightyMinutesAhead() {
        var dismissed = false
        openDialog { dismissed = true }

        compose.onNodeWithText("Custom").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("sleep_hours_up").performClick()
        compose.onNodeWithTag("sleep_minutes_input").performTextReplacement("20")
        compose.waitForIdle()

        val before = System.currentTimeMillis()
        compose.onNodeWithText("Start").assertIsEnabled().performClick()
        compose.waitForIdle()
        val after = System.currentTimeMillis()

        assertTrue("Dialog should dismiss after starting custom timer", dismissed)
        val expectedMin = before + 80 * 60_000L
        val expectedMax = after + 80 * 60_000L
        val sleepAt = c.player.sleepAt.value
        assertTrue(
            "Expected sleepAt near 80 min ahead ($expectedMin..$expectedMax), got $sleepAt (diff ${(sleepAt - expectedMin) / 1000}s)",
            sleepAt in (expectedMin - 5_000L)..(expectedMax + 5_000L),
        )
        // Clean up timer coroutine before teardown
        c.player.setSleepTimer(0)
    }

    @Test fun zeroDurationDisablesStartAndTwelveHoursCapsMinutes() {
        openDialog()
        compose.onNodeWithText("Custom").performClick()
        compose.waitForIdle()

        // 0 h 0 min is below the 1 min minimum -> Start disabled.
        compose.onNodeWithTag("sleep_hours_input").performTextReplacement("0")
        compose.onNodeWithTag("sleep_minutes_input").performTextReplacement("0")
        compose.waitForIdle()
        compose.onNodeWithText("Start").assertIsNotEnabled()

        // 12 h caps minutes at 0 (720 min max).
        compose.onNodeWithTag("sleep_minutes_input").performTextReplacement("45")
        compose.onNodeWithTag("sleep_hours_input").performTextReplacement("12")
        compose.waitForIdle()
        compose.onNodeWithTag("sleep_minutes_up").assertIsNotEnabled()

        val before = System.currentTimeMillis()
        compose.onNodeWithText("Start").assertIsEnabled().performClick()
        compose.waitForIdle()
        val diffMin = abs((c.player.sleepAt.value - before) - 12 * 60 * 60_000L)
        assertTrue("Expected 12 h (720 min) cap, diff was ${diffMin}ms", diffMin < 5_000L)
        assertEquals(false, c.player.sleepEndOfSong.value)
        c.player.setSleepTimer(0)
    }

    /** C47: Hours and Minutes number fields expose TalkBack labels via contentDescription. */
    @Test fun customDurationFieldsHaveTalkBackLabels() {
        openDialog()
        compose.onNodeWithText("Custom").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("sleep_hours_input").assertContentDescriptionEquals("Hours")
        compose.onNodeWithTag("sleep_minutes_input").assertContentDescriptionEquals("Minutes")
    }
}
