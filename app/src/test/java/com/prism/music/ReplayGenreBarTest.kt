package com.prism.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.GenreBarRow
import com.prism.music.ui.screens.inkOn
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * C12: Replay's "Top genres" bars keep the label inside the bar, choose clipped ink from the
 * fill's luminance (dark on a light fill, light on a dark fill), keep the outside ink contrasting
 * with the card behind without bleeding under the fill, and expose one accessibility node per row.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ReplayGenreBarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun inkContrastsWithLightAndDarkFills() {
        val lightFill = Color(0xFFB5C4FF)
        val darkFill = Color(0xFF1A4BB8)
        assertTrue("Light fill should pick dark ink", inkOn(lightFill).luminance() < 0.1f)
        assertTrue("Dark fill should pick light ink", inkOn(darkFill).luminance() > 0.9f)
        assertEquals(Color(0xFF111111), inkOn(lightFill))
        assertEquals(Color.White, inkOn(darkFill))
    }

    @Test fun talkBackReadsEachGenreOnce() {
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK), null) {
                Box(Modifier.width(320.dp)) {
                    GenreBarRow(name = "Indie & alternative", time = "7h 26m", fraction = 0.22f)
                }
            }
        }
        compose.waitForIdle()

        val genreMatcher = hasText("Indie & alternative", substring = true) or
            hasContentDescription("Indie & alternative", substring = true)
        compose.onAllNodes(genreMatcher).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Indie & alternative, 7h 26m").assertCountEquals(1)
        compose.onAllNodesWithText("Indie & alternative").assertCountEquals(0)
    }

    @Test fun lightFillDrawsDarkClippedInkAndNoWhiteBleedUnderFill() {
        val lightFill = Color(0xFFB5C4FF)
        val darkCard = Color(0xFF1C1C20)
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK), null) {
                // The page's ink on a dark page is light: outside the fill the label keeps it.
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    Box(Modifier.width(320.dp).background(darkCard)) {
                        GenreBarRow(
                            name = "Indie & alternative",
                            time = "7h 26m",
                            fraction = 0.50f,
                            fillStart = lightFill,
                            fillEnd = lightFill,
                            trackBg = darkCard,
                            surfaceBg = darkCard,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val fillLum = lightFill.luminance()

        // Left (filled) half: dark text pixels exist, and NO pixel is brighter than the fill (no white under-draw bleed).
        var darkPixelsInFill = 0
        var brighterThanFill = 0
        for (y in 2 until bmp.height - 2) {
            for (x in 2 until (bmp.width * 0.45f).toInt()) {
                val lum = Color(bmp.getPixel(x, y)).luminance()
                if (lum < 0.25f) darkPixelsInFill++
                if (lum > fillLum + 0.05f) brighterThanFill++
            }
        }
        assertTrue("Expected dark text pixels over light fill, found $darkPixelsInFill", darkPixelsInFill > 20)
        assertEquals("No light under-draw pixels should bleed over the light fill", 0, brighterThanFill)

        // Right (unfilled dark card) half: light text pixels exist.
        var lightPixelsOutside = 0
        for (y in 2 until bmp.height - 2) {
            for (x in (bmp.width * 0.55f).toInt() until bmp.width - 2) {
                val lum = Color(bmp.getPixel(x, y)).luminance()
                if (lum > 0.75f) lightPixelsOutside++
            }
        }
        assertTrue("Expected light text pixels on dark card outside fill, found $lightPixelsOutside", lightPixelsOutside > 20)
    }

    @Test fun darkFillDrawsLightClippedInkAndDarkOutsideInkOnLightCard() {
        val darkFill = Color(0xFF1A4BB8)
        val lightCard = Color(0xFFF0F0F5)
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.LIGHT), null) {
                // The page's ink on a light page is dark: outside the fill the label keeps it (the old code
                // drew a second, unclipped copy under the fill, so light ink bled over it).
                CompositionLocalProvider(LocalContentColor provides Color(0xFF111111)) {
                    Box(Modifier.width(320.dp).background(lightCard)) {
                        GenreBarRow(
                            name = "Indie & alternative",
                            time = "7h 26m",
                            fraction = 0.50f,
                            fillStart = darkFill,
                            fillEnd = darkFill,
                            trackBg = lightCard,
                            surfaceBg = lightCard,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()

        // Left (filled dark) half: light text pixels exist.
        var lightPixelsInFill = 0
        for (y in 2 until bmp.height - 2) {
            for (x in 2 until (bmp.width * 0.45f).toInt()) {
                val lum = Color(bmp.getPixel(x, y)).luminance()
                if (lum > 0.75f) lightPixelsInFill++
            }
        }
        assertTrue("Expected light text pixels over dark fill, found $lightPixelsInFill", lightPixelsInFill > 20)

        // Right (unfilled light card) half: dark text pixels exist.
        var darkPixelsOutside = 0
        for (y in 2 until bmp.height - 2) {
            for (x in (bmp.width * 0.55f).toInt() until bmp.width - 2) {
                val lum = Color(bmp.getPixel(x, y)).luminance()
                if (lum < 0.25f) darkPixelsOutside++
            }
        }
        assertTrue("Expected dark text pixels on light card outside fill, found $darkPixelsOutside", darkPixelsOutside > 20)
    }
}
