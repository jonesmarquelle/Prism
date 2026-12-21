package com.prism.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.player.PlayerMarquee
import com.prism.music.ui.player.artistLinkText
import com.prism.music.ui.player.deviceSubtitle
import com.prism.music.ui.player.drawNote
import com.prism.music.ui.player.marqueeTextStyle
import com.prism.music.ui.screens.CustomizePlayerGroups
import com.prism.music.ui.screens.SettingsIndex
import com.prism.music.ui.screens.StoredSettings
import com.prism.music.ui.screens.settings.CanvasOptions
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9 Batch B (Player) regression and fix tests:
 * - I57 (#642): instrumental note single-layer alpha + "Bluetooth · Playing" subtitle spacing
 * - I110 (#676): multi-artist clickable text color on Color mesh + Title section in player settings sheet
 * - I114: Arabic title ("البخت") unclipped in player marquee
 * - I66 (#650): Canvas sheet switch named "Loops from music videos" and searchable under "music video"
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class PlayerBatchBTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made

    @Before fun fresh() { kotlinx.coroutines.runBlocking { container.settings.editNow { it.clear() } } }
    @After fun close() {
        if (made.isInitialized()) kotlinx.coroutines.runBlocking { container.settings.editNow { it.clear() } }
        made.closeAfterTest()
    }

    @Test fun i57InstrumentalNoteHasUniformHalfAlphaWithNoOverlapSeams() {
        compose.setContent {
            Box(Modifier.size(44.dp).background(Color.Black).testTag("note")) {
                Canvas(Modifier.size(44.dp)) { drawNote(Color.White.copy(alpha = 0.5f)) }
            }
        }
        val px = compose.onNodeWithTag("note").captureToImage().toPixelMap()
        var maxRed = 0f
        var litPixels = 0
        for (y in 0 until px.height) for (x in 0 until px.width) {
            val r = px[x, y].red
            if (r > 0.1f) litPixels++
            if (r > maxRed) maxRed = r
        }
        assertTrue("note drew visible pixels", litPixels > 50)
        // Drawn at alpha 0.5 over black, no overlapping stem/head/beam pixel may compound above ~0.55.
        assertTrue("no overlap alpha compounding (maxRed=$maxRed)", maxRed <= 0.55f)
    }

    @Test fun i57PlayOnSubtitleHasSpaceBeforeDot() {
        assertEquals("Bluetooth · Playing", deviceSubtitle("Bluetooth", selected = true, playingSuffix = "· Playing"))
        assertEquals("Bluetooth · Playing", deviceSubtitle("Bluetooth", selected = true, playingSuffix = " · Playing"))
        assertEquals("Bluetooth", deviceSubtitle("Bluetooth", selected = false, playingSuffix = "· Playing"))
    }

    @Test fun i110MultiArtistClickableTextMatchesSingleArtistColor() {
        val artists = listOf(ArtistRef("Alpha", "id1"), ArtistRef("Beta", "id2"))
        val artistColor = Color.White.copy(alpha = 0.6f)
        compose.setContent {
            // Simulate a dark/blended colorScheme.primary (e.g. Color mesh) that would hide unstyled links.
            MaterialTheme(colorScheme = darkColorScheme(primary = Color.Black)) {
                Column(Modifier.background(Color.Black)) {
                    Box(Modifier.background(Color.Black).testTag("single")) {
                        PlayerMarquee(
                            artistLinkText("Alpha, Beta", artists, separate = false, color = artistColor) {},
                            TextStyle(fontSize = 18.sp), artistColor, enabled = false,
                        )
                    }
                    Box(Modifier.background(Color.Black).testTag("multi")) {
                        PlayerMarquee(
                            artistLinkText("Alpha, Beta", artists, separate = true, color = artistColor) {},
                            TextStyle(fontSize = 18.sp), artistColor, enabled = false,
                        )
                    }
                }
            }
        }
        fun brightPixels(tag: String): Int {
            val px = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
            var count = 0
            for (y in 0 until px.height) for (x in 0 until px.width) if (px[x, y].red > 0.25f) count++
            return count
        }
        val single = brightPixels("single")
        val multi = brightPixels("multi")
        assertTrue("single-artist text is visible ($single px)", single > 20)
        assertTrue("multi-artist clickable text matches single-artist contrast (multi=$multi, single=$single)", multi >= (single * 0.8f).toInt())
    }

    @Test fun i110PlayerSettingsFromPlayerShowsTitleSection() {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) {
                    StoredSettings {
                        Column { CustomizePlayerGroups() }
                    }
                }
            }
        }
        compose.onNodeWithText(tr(R.string.title)).assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.alignment)).assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.scrolling_titles)).assertIsDisplayed()
    }

    @Test fun i114ArabicTitleFitsUnclippedWithoutNegativeLetterSpacing() {
        val arabic = "البخت"
        val heading = TextStyle(fontSize = 25.sp, lineHeight = 31.sp, letterSpacing = (-0.02).em)
        val effective = marqueeTextStyle(arabic, heading)
        assertEquals(0.sp, effective.letterSpacing)
        assertEquals(TextDirection.Content, effective.textDirection)

        var layout: TextLayoutResult? = null
        compose.setContent {
            Box(Modifier.width(240.dp)) {
                Text(arabic, style = effective, maxLines = 1, onTextLayout = { layout = it })
            }
        }
        compose.waitForIdle()
        val result = requireNotNull(layout) { "TextLayoutResult should be produced" }
        assertFalse("Arabic title must not overflow", result.didOverflowWidth)
        assertTrue("Full text width fits in box", result.getLineRight(0) <= result.size.width + 0.5f)
    }

    @Test fun i66CanvasSwitchIsNamedLoopsFromMusicVideosAndSearchable() {
        val byMusicVideo = SettingsIndex.search("music video")
        assertTrue("SettingsIndex finds switch under 'music video'", byMusicVideo.any { it.title == tr(R.string.canvas_loops_from_videos) })
        val byLoops = SettingsIndex.search("Loops from music videos")
        assertTrue("SettingsIndex finds switch under 'Loops from music videos'", byLoops.any { it.title == tr(R.string.canvas_loops_from_videos) })

        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) {
                    StoredSettings {
                        Column { CanvasOptions() }
                    }
                }
            }
        }
        compose.onNodeWithText(tr(R.string.canvas_loops_from_videos)).assertIsDisplayed()
    }
}
