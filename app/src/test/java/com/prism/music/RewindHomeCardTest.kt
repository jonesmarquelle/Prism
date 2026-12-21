package com.prism.music

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.screens.RewindHomeCard
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * M1: Home's December Rewind card at a 360 dp phone width must display the full headline ("Your year in music")
 * and subtitle without cutting them off (previously constrained to 68% width with maxLines = 1 / 2).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
class RewindHomeCardTest {
    @get:Rule val compose = createComposeRule()

    private var prevResources: android.content.res.Resources? = null

    @Before fun setUp() {
        prevResources = Strings.resources
        Strings.resources = RuntimeEnvironment.getApplication().resources
    }

    @After fun tearDown() {
        Strings.resources = prevResources
    }

    @Test fun rewindCardDisplaysFullHeadlineWithoutOverflowAt360dp() {
        var headlineLayout: TextLayoutResult? = null
        var subtitleLayout: TextLayoutResult? = null
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                Box(Modifier.width(360.dp)) {
                    RewindHomeCard(
                        year = 2026,
                        totalFull = "86h 40m",
                        onClick = {},
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        onHeadlineLayout = { headlineLayout = it },
                        onSubtitleLayout = { subtitleLayout = it },
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText(tr(R.string.your_year_in_music)).assertIsDisplayed()
        assertNotNull("Headline layout should be measured", headlineLayout)
        assertNotNull("Subtitle layout should be measured", subtitleLayout)
        assertFalse("Rewind headline must not visually overflow at 360 dp", headlineLayout!!.hasVisualOverflow)
        assertFalse("Rewind subtitle must not visually overflow at 360 dp", subtitleLayout!!.hasVisualOverflow)
    }
}
