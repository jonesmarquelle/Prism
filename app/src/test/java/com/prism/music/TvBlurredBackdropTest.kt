package com.prism.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.TvBackdropStyle
import com.prism.music.data.prefs.TvPrefs
import com.prism.music.ui.tv.TvBlurredCoverPicture
import com.prism.music.ui.tv.TvTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I293 (#807): "Blurred cover" for the TV's player and lyrics. As it comes unless picked (the color mesh); the blurred
 * cover is drawn into one picture per cover (never per frame), and shows the cover's colors.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w480dp-h270dp-land-mdpi", application = android.app.Application::class)
class TvBlurredBackdropTest {
    @get:Rule val compose = createComposeRule()

    private fun cover(left: Int, right: Int): ImageBitmap =
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).drawRect(0f, 0f, 64f, 64f, Paint().apply { shader = LinearGradient(0f, 0f, 64f, 0f, left, right, Shader.TileMode.CLAMP) })
        }.asImageBitmap()

    private fun settle() { repeat(10) { compose.mainClock.advanceTimeBy(120); Thread.sleep(30) }; compose.waitForIdle() }

    @Test fun asItComesUnlessPicked() {
        assertEquals(TvBackdropStyle.MESH, TvPrefs().backdropStyle)
        assertEquals(listOf("MESH", "BLURRED"), TvBackdropStyle.entries.map { it.name })
    }

    @Test fun theBlurredChoiceDrawsTheBlurredCoverAndBakesItOncePerCover() {
        val blue = cover(0xFF1E5BFF.toInt(), 0xFF1E5BFF.toInt())
        val red = cover(0xFFFF2A2A.toInt(), 0xFFFF2A2A.toInt())
        val bakes = AtomicInteger()
        var current by mutableStateOf(blue)
        var unrelated by mutableIntStateOf(0)
        compose.setContent {
            TvTheme(AppSettings()) {
                // An unrelated state read recomposes the screen without changing the cover.
                @Suppress("UNUSED_VARIABLE") val tick = unrelated
                TvBlurredCoverPicture(current, 0f, Modifier.fillMaxSize()) { bakes.incrementAndGet() }
            }
        }
        settle()
        val first = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = first.getPixel(first.width / 2, first.height / 4)
        assertTrue("the blurred cover's blue is drawn", android.graphics.Color.blue(px) > android.graphics.Color.red(px))
        assertEquals("baked once for the first cover", 1, bakes.get())
        // Redrawn screens (a focus move, lyrics moving) don't bake again.
        repeat(5) { unrelated++; settle() }
        assertEquals("not baked again as the screen redraws", 1, bakes.get())
        // A new cover is baked once more, and shown.
        current = red
        val end = System.currentTimeMillis() + 15_000
        while (bakes.get() < 2 && System.currentTimeMillis() < end) settle()
        settle()
        assertEquals("baked once for the next cover", 2, bakes.get())
        val second = compose.onRoot().captureToImage().asAndroidBitmap()
        val q = second.getPixel(second.width / 2, second.height / 4)
        assertTrue("the next cover's red is drawn", android.graphics.Color.red(q) > android.graphics.Color.blue(q))
    }
}
