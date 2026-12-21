package com.prism.music

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.screens.HomeYearCard
import com.prism.music.ui.screens.ReplayCard
import com.prism.music.ui.screens.ReplayCardData
import com.prism.music.ui.screens.ReplayCardStyle
import com.prism.music.ui.screens.homeYearCard
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #751: In December once Rewind is open, Home keeps RewindHomeCard for the default WASH style
 * and draws the listener's picked ReplayCardStyle worded for Rewind for every other style.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
class ReplayCardDecemberTest {
    @get:Rule val compose = createComposeRule()

    private var prevResources: android.content.res.Resources? = null

    private val baseData = ReplayCardData(
        year = 2026,
        total = "86h 40m",
        bars = listOf(310L, 280, 420, 390, 510, 470, 620, 580, 540, 690, 610, 450).map { it * 60_000 },
        topSong = "Billie Jean",
        topSongArtist = "Michael Jackson",
        topArtist = "Michael Jackson",
        yearDone = 0.94f,
        songCount = 1240,
    )

    @Before fun setUp() {
        prevResources = Strings.resources
        Strings.resources = RuntimeEnvironment.getApplication().resources
    }

    @After fun tearDown() {
        Strings.resources = prevResources
    }

    @Test fun homeYearCardRouting() {
        assertEquals(HomeYearCard.REWIND_CARD, homeYearCard(rewind = true, style = ReplayCardStyle.WASH))
        for (style in ReplayCardStyle.entries) {
            if (style != ReplayCardStyle.WASH) {
                assertEquals(
                    "December with $style should use STYLED",
                    HomeYearCard.STYLED,
                    homeYearCard(rewind = true, style = style),
                )
            }
            assertEquals(
                "Non-December with $style should use STYLED",
                HomeYearCard.STYLED,
                homeYearCard(rewind = false, style = style),
            )
        }
    }

    @Test fun everyStyleShowsRewindLabelWhenRewindIsTrue() {
        var style by mutableStateOf(ReplayCardStyle.entries.first())
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                Box(Modifier.width(360.dp)) {
                    ReplayCard(style, baseData.copy(rewind = true), art = null) {}
                }
            }
        }
        for (s in ReplayCardStyle.entries) {
            compose.runOnUiThread { style = s }
            compose.waitForIdle()
            compose.onNodeWithText("Rewind 2026", ignoreCase = true).assertIsDisplayed()
            compose.onNodeWithText("Replay 2026", substring = true, ignoreCase = true).assertDoesNotExist()
        }
    }

    @Test fun everyStyleShowsReplayLabelWhenRewindIsFalse() {
        var style by mutableStateOf(ReplayCardStyle.entries.first())
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                Box(Modifier.width(360.dp)) {
                    ReplayCard(style, baseData.copy(rewind = false), art = null) {}
                }
            }
        }
        for (s in ReplayCardStyle.entries) {
            compose.runOnUiThread { style = s }
            compose.waitForIdle()
            val expected = if (s == ReplayCardStyle.COVER) "Replay 2026 · your #1" else "Replay 2026"
            compose.onNodeWithText(expected, ignoreCase = true).assertIsDisplayed()
            compose.onNodeWithText("Rewind 2026", substring = true, ignoreCase = true).assertDoesNotExist()
        }
    }

    @Test fun clickingStyledRewindCardInvokesOnClick() {
        var clicks = 0
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                Box(Modifier.width(360.dp)) {
                    ReplayCard(ReplayCardStyle.AURORA, baseData.copy(rewind = true), art = null) {
                        clicks++
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Rewind 2026", substring = true, ignoreCase = true).performClick()
        compose.waitForIdle()
        assertEquals(1, clicks)
    }
}
