package desktop.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.prism.music.FONT_FILES
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ColorSource
import com.prism.music.data.prefs.CoverShape
import com.prism.music.data.prefs.FontChoice
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.data.prefs.TitleSize
import com.prism.music.ui.theme.AppFonts
import com.prism.music.ui.theme.PrismUi
import com.prism.music.ui.theme.themeColors
import desktop.test.TestSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The desktop's theme follows the real settings, through the phone's own theme code. */
class ThemeTokensTest {
    @get:Rule val rule = createComposeRule()

    private fun hue(c: Color): Float = FloatArray(3).also { ColorUtils.colorToHSL(c.toArgb(), it) }[0]

    /** Degrees between two hues, the short way round. */
    private fun hueGap(a: Float, b: Float): Float = kotlin.math.abs(((a - b + 540f) % 360f) - 180f)

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean) = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    @Test
    fun themeModeAndAccentInTheSettingsChangeTheDrawnColors() {
        val repo = TestSettings.fresh()
        var drawn: PrismDesktopColors? = null
        var dark: Boolean? = null
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) {
                drawn = PrismDesktopTheme.colors
                dark = PrismDesktopTheme.isDark
            }
        }
        rule.waitForIdle()
        // Prism's defaults: System (Windows light here), Prism's blue.
        assertEquals(false, dark)
        assertTrue("a light page", drawn!!.material.background.luminance() > 0.8f)
        assertTrue("Prism's blue", hueGap(hue(drawn!!.material.primary), hue(Color(0xFF3A86FF))) < 12f)

        repo.setThemeMode(ThemeMode.DARK)
        rule.waitUntil(5_000) { dark == true }
        assertTrue("a dark page", drawn!!.material.background.luminance() < 0.05f)
        assertTrue("the window and player bar follow", drawn!!.windowGradientMid.luminance() < 0.05f && drawn!!.playerBarBg.luminance() < 0.1f)

        repo.setAccent(0xFFFF3B5C.toInt())
        rule.waitUntil(5_000) { hueGap(hue(drawn!!.material.primary), hue(Color(0xFFFF3B5C))) < 12f }
        assertEquals("the play button is the accent", drawn!!.material.primary, drawn!!.playButtonBg)
        // The full player's field grows from the accent's hue too.
        assertTrue(hueGap(hue(drawn!!.fullPlayerGlowWarm), hue(Color(0xFFFF3B5C))) < 12f)
    }

    @Test
    fun systemFollowsWindowsDarkMode() {
        var dark: Boolean? = null
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings(), systemDark = true) { dark = PrismDesktopTheme.isDark }
        }
        rule.waitForIdle()
        assertEquals(true, dark)
        assertEquals(true, isDesktopDark(AppSettings().copy(themeMode = ThemeMode.SYSTEM), systemDark = true))
        assertEquals(false, isDesktopDark(AppSettings().copy(themeMode = ThemeMode.LIGHT), systemDark = true))
    }

    @Test
    fun theCoversColorIsTheAccentWhenTheAccentFollowsTheArtwork() {
        var drawn: PrismDesktopColors? = null
        val green = Color(0xFF2EC27E)
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings().copy(colorSource = ColorSource.ARTWORK), artworkColor = green, systemDark = false) {
                drawn = PrismDesktopTheme.colors
            }
        }
        rule.waitForIdle()
        assertTrue(hueGap(hue(drawn!!.material.primary), hue(green)) < 12f)
    }

    @Test
    fun windowsAccentStandsInForTheWallpaper() {
        val before = androidx.compose.material3.WindowsAccent.override
        androidx.compose.material3.WindowsAccent.override = { Color(0xFFE056FD) }
        try {
            val s = AppSettings().copy(colorSource = ColorSource.DYNAMIC)
            val dynamic = com.prism.music.ui.theme.dynamicSchemes(s, android.content.Context())
            assertNotNull("the desktop takes the wallpaper path", dynamic)
            val scheme = themeColors(s, false, Color(s.accent), dynamic).scheme
            assertTrue(hueGap(hue(scheme.primary), hue(Color(0xFFE056FD))) < 12f)
        } finally {
            androidx.compose.material3.WindowsAccent.override = before
        }
        // The registry stores 0xAABBGGRR.
        assertEquals(Color(0xFF3A86FF), androidx.compose.material3.WindowsAccent.fromAbgr(0xFFFF863A.toInt()))
    }

    @Test
    fun cornersCoverShapesFontsAndTitleSizeFollowTheSettings() {
        val sharp = PrismDesktopShapes(PrismUi.from(AppSettings().copy(corners = com.prism.music.data.prefs.Corners.SHARP)))
        val round = PrismDesktopShapes(PrismUi.from(AppSettings()))
        assertTrue(sharp.cornerScale < round.cornerScale)

        val circles = AppSettings().let { it.copy(shapes = it.shapes.copy(songs = CoverShape.CIRCLE)) }
        assertEquals(CircleShape, PrismDesktopShapes(PrismUi.from(circles)).smallArt)

        val mono = AppSettings().copy(fontChoice = FontChoice.MONO)
        assertEquals(AppFonts.family(FontChoice.MONO), desktopTypography(mono).bodyLarge.fontFamily)
        assertNotEquals(AppFonts.family(FontChoice.PRISM), AppFonts.family(FontChoice.MONO))

        assertEquals(36.sp, desktopTypography(AppSettings()).displaySmall.fontSize)
        assertEquals(22.sp, desktopTypography(AppSettings().copy(titleSize = TitleSize.SMALL)).displaySmall.fontSize)
    }

    @Test
    fun everyPhoneTypefaceIsPackedAndReadable() {
        assertEquals(10, FONT_FILES.size)
        for (name in FONT_FILES) {
            val bytes = javaClass.classLoader.getResourceAsStream("fonts/$name")?.use { it.readBytes() }
            assertNotNull("fonts/$name is packed", bytes)
            assertNotNull("Skia reads $name", org.jetbrains.skia.FontMgr.default.makeFromData(org.jetbrains.skia.Data.makeFromBytes(bytes!!)))
        }
        // Each of the phone's choices builds a family on the desktop (none falls back to the system's).
        for (choice in FontChoice.entries.filter { it != FontChoice.SYSTEM && it != FontChoice.CUSTOM }) {
            assertNotEquals("$choice", androidx.compose.ui.text.font.FontFamily.Default, AppFonts.family(choice))
        }
    }

    @Test
    fun theSettingsReachThePhonesLocals() {
        val s = AppSettings().copy(themeMode = ThemeMode.DARK, accent = 0xFF2EC27E.toInt())
        var seen: AppSettings? = null
        var phoneDark: Boolean? = null
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                seen = com.prism.music.ui.theme.LocalAppSettings.current
                phoneDark = com.prism.music.ui.theme.LocalIsDark.current
            }
        }
        rule.waitForIdle()
        assertEquals(s, seen)
        assertEquals(true, phoneDark)
    }
}
