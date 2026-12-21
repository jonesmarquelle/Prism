package com.prism.music

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MiniPlayerStyle
import com.prism.music.data.prefs.MiniProgress
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.components.ArtPalette
import com.prism.music.ui.player.MiniPlayer
import com.prism.music.ui.screens.settings.TabsMiniPlayerPage
import com.prism.music.ui.screens.settings.miniFillShown
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * #601 (1.8.8.5): "Tint with the cover's color" (Tabs & mini player → Mini player, off as Prism comes): the whole card in
 * the cover's color at the Fill strength, whatever Progress shows. Here with Progress = Line: the card is tinted and the
 * thin line stays. Pictures go to app/build/design-previews/mini-cover-color-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class MiniCoverColorTest {
    @get:Rule val compose = createComposeRule()
    private val c get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container
    private val cover = "https://example.com/cover601.jpg"
    private val red = Color(0xFFE53935)

    private var on by androidx.compose.runtime.mutableStateOf<Boolean?>(null)
    private var started = false

    /** The song playing, and its cover's colors as if already read from the picture. */
    @Suppress("UNCHECKED_CAST")
    private fun playing() {
        val song = Song("s601", "Bohemian Rhapsody", thumbnail = cover, durationSec = 300)
        val f = c.player.javaClass.getDeclaredField("_current").apply { isAccessible = true }
        (f.get(c.player) as MutableStateFlow<Song?>).value = song
        val cache = Class.forName("com.prism.music.ui.components.FrostedKt").getDeclaredField("paletteCache").apply { isAccessible = true }
        val map = cache.get(null) as MutableMap<String, ArtPalette>
        synchronized(map) { map[cover] = ArtPalette(red, red) }
    }

    /** The card drawn with the switch [tint]; its average color over the middle of the card (away from cover and text). */
    private fun shoot(tint: Boolean, name: String): Color {
        on = tint
        if (!started) {
            started = true
            playing()
            compose.setContent {
                val t = on ?: return@setContent
                val base = AppSettings(themeMode = ThemeMode.DARK)
                val s = base.copy(
                    miniPlayerStyle = MiniPlayerStyle.CARD, miniProgress = MiniProgress.LINE,
                    view = base.view.copy(miniCoverColor = t),
                )
                CompositionLocalProvider(LocalContainer provides c) {
                    PrismTheme(s, artworkColor = null) {
                        CompositionLocalProvider(LocalAppSettings provides s) {
                            Box(Modifier.width(400.dp).padding(8.dp).testTag("mini")) { MiniPlayer(onOpen = {}) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val img = compose.onNodeWithTag("mini").captureToImage()
        val dir = File("build/design-previews").apply { mkdirs() }
        File(dir, "mini-cover-color-$name.png").outputStream().use { img.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        val map = img.toPixelMap()
        var r = 0f; var g = 0f; var b = 0f; var n = 0
        // A strip at the card's far right edge, below the buttons' middle: only the card's glass (and its tint) there.
        for (x in (map.width * 0.92f).toInt() until (map.width * 0.97f).toInt()) for (y in (map.height * 0.15f).toInt() until (map.height * 0.25f).toInt()) {
            val p = map[x, y]; r += p.red; g += p.green; b += p.blue; n++
        }
        return Color(r / n, g / n, b / n)
    }

    @Test fun theCardTakesTheCoverColorWithALine() {
        val plain = shoot(false, "off")
        val tinted = shoot(true, "on-line")
        assertTrue("redder with the switch on: $plain -> $tinted", tinted.red - plain.red > 0.04f)
        assertTrue("and not greener: $plain -> $tinted", tinted.red - tinted.green > plain.red - plain.green + 0.04f)
    }

    @Test fun fillStrengthShowsWithTheSwitch() {
        val s = AppSettings().copy(miniProgress = MiniProgress.LINE)
        assertFalse("Line, switch off: no Fill strength", miniFillShown(s))
        assertTrue("Line, switch on", miniFillShown(s.copy(view = s.view.copy(miniCoverColor = true))))
        assertTrue("Fill", miniFillShown(s.copy(miniProgress = MiniProgress.FILL)))
        assertFalse("off as Prism comes", AppSettings().view.miniCoverColor)
    }
    // The switch on the page, and what it stores: TabsMiniPlayerPageTest.miniPlayerRowsChangeWhatIsStored.
}
