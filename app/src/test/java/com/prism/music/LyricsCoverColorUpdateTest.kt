package com.prism.music

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsColor
import com.prism.music.data.prefs.LyricsLookPrefs
import com.prism.music.data.prefs.LyricsStyle
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.player.LyricsLook
import com.prism.music.ui.player.SungLine
import com.prism.music.ui.player.rememberLyricsLook
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTheme
import com.prism.music.ui.theme.PrismTokens
import com.prism.music.ui.theme.SpectrumPresets
import org.junit.After
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I60 (Reddit): changing the song while the player is open must update the lyric colour to follow the new song's
 * cover palette (Karaoke's cover-spectrum fill and Glow's halo both kept the first song's colour until the player
 * was closed and reopened).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi", application = android.app.Application::class)
class LyricsCoverColorUpdateTest {
    @get:Rule val compose = createComposeRule()

    private val originalLight = PrismTokens.light
    private val originalCoverStops = SpectrumPresets.coverStops

    @After
    fun tearDown() {
        PrismTokens.light = originalLight
        SpectrumPresets.coverStops = originalCoverStops
    }

    @Test
    fun karaokeFillFollowsCoverPaletteWhenSongChanges() {
        val redStops = listOf(0xFFFF2222.toInt(), 0xFFFF6600.toInt())
        val blueStops = listOf(0xFF0055FF.toInt(), 0xFF00CCFF.toInt())
        SpectrumPresets.coverStops = redStops
        PrismTokens.light = SpectrumPresets.light(SpectrumPresets.COVER, emptyList(), false)

        val settings = AppSettings(
            themeMode = ThemeMode.DARK,
            spectrumPreset = SpectrumPresets.COVER,
            lyricsLook = LyricsLookPrefs().startFrom(LyricsStyle.KARAOKE),
        )
        var coverUrl by mutableStateOf("cover://song-1")
        var observedLook: LyricsLook? = null

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides settings) {
                PrismTheme(settings, artworkColor = null) {
                    observedLook = rememberLyricsLook(settings, coverUrl)
                    Text("line")
                }
            }
        }
        compose.waitForIdle()
        val firstLook = observedLook!!
        assertTrue("song 1 should have reddish cover fill, got ${firstLook.sungSolid}", firstLook.sungSolid.red > firstLook.sungSolid.blue)

        // Song changes while player stays open: cover spectrum updates to blue.
        compose.runOnUiThread {
            SpectrumPresets.coverStops = blueStops
            PrismTokens.light = SpectrumPresets.light(SpectrumPresets.COVER, emptyList(), false)
            coverUrl = "cover://song-2"
        }
        compose.waitForIdle()
        val secondLook = observedLook!!
        assertNotEquals("lyric brush must update for the new song", firstLook.sung, secondLook.sung)
        assertTrue("song 2 should have bluish cover fill, got ${secondLook.sungSolid}", secondLook.sungSolid.blue > secondLook.sungSolid.red)
    }

    @Test
    fun glowHaloUpdatesWhenSongColorChanges() {
        val red = Color(0xFFFF2020)
        val blue = Color(0xFF2060FF)
        var currentColor by mutableStateOf(red)
        val line = LyricLine(0L, "Glowing lyric", 2_000L, listOf(LyricWord(0L, 1_000L, "Glowing "), LyricWord(1_000L, 2_000L, "lyric")))
        val settings = AppSettings(themeMode = ThemeMode.DARK, lyricsLook = LyricsLookPrefs().startFrom(LyricsStyle.GLOW).copy(sungColor = LyricsColor.COVER))

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides settings) {
                PrismTheme(settings, artworkColor = null) {
                    val look = LyricsLook(
                        motion = com.prism.music.data.prefs.LyricsMotion.NONE,
                        halo = true,
                        sung = androidx.compose.ui.graphics.SolidColor(Color.White),
                        sungSolid = currentColor,
                    )
                    val clock = remember { mutableLongStateOf(2_000L) }
                    SungLine(line, clock, TextStyle(fontSize = 32.sp), look, axis = null)
                }
            }
        }
        compose.waitForIdle()

        fun dominantChroma(): Pair<Long, Long> {
            val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
            var rSum = 0L
            var bSum = 0L
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    val px = bmp.getPixel(x, y)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    // Count colored halo pixels (non-grey).
                    if (kotlin.math.abs(r - b) > 20) {
                        rSum += r
                        bSum += b
                    }
                }
            }
            return rSum to bSum
        }

        val (r1, b1) = dominantChroma()
        assertTrue("first song halo should be red-dominant (r=$r1, b=$b1)", r1 > b1 && r1 > 0)

        compose.runOnUiThread { currentColor = blue }
        compose.waitForIdle()

        val (r2, b2) = dominantChroma()
        assertTrue("second song halo should update to blue-dominant (r=$r2, b=$b2)", b2 > r2 && b2 > 0)
    }
}
