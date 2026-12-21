package com.prism.music

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.TonearmStyle
import com.prism.music.ui.player.VinylRecord
import com.prism.music.ui.screens.settings.TonearmChoice
import com.prism.music.ui.screens.settings.tonearmChoice
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * #591 (1.8.8.5): the Vinyl layout's tonearm "flipped so it sits like a real turntable's" (the reporter's drawing: the arm
 * nearly straight down the record's right side, its head bent in toward the spindle, the needle out in the grooves).
 * Classic stays as Prism comes. Pictures go to app/build/design-previews/tonearm-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class TonearmTest {
    @get:Rule val compose = createComposeRule()
    private val c get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container

    private var shown by androidx.compose.runtime.mutableStateOf<Pair<Boolean, Boolean>?>(null)
    private var started = false

    /** The record (300 dp) with the arm, as [turntable] and [playing]; still (held), so the record doesn't turn. */
    private fun shoot(turntable: Boolean, playing: Boolean): androidx.compose.ui.graphics.PixelMap {
        shown = turntable to playing
        if (!started) {
            started = true
            compose.setContent {
                val (t, p) = shown ?: return@setContent
                val s = AppSettings()
                CompositionLocalProvider(LocalContainer provides c) {
                    PrismTheme(s, artworkColor = null) {
                        CompositionLocalProvider(LocalAppSettings provides s) {
                            Box(Modifier.background(Color(0xFF1A1614)).padding(20.dp).testTag("shot")) {
                                // A fresh arm for each state, so it is drawn where the state puts it, not on its way there.
                                androidx.compose.runtime.key(t, p) {
                                    VinylRecord(
                                        ImageRequest.Builder(LocalContext.current).data(null).build(), p, tonearm = true,
                                        modifier = Modifier.size(300.dp).testTag("record"), hold = true, turntable = t,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(3_000)
        val name = (if (turntable) "turntable" else "classic") + (if (playing) "-playing" else "-paused")
        val dir = File("build/design-previews").apply { mkdirs() }
        File(dir, "tonearm-$name.png").outputStream().use { compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        return compose.onNodeWithTag("record").captureToImage().toPixelMap()
    }

    /** Whether the arm's light metal shows near ([fx], [fy]) of the record's width. */
    private fun metal(map: androidx.compose.ui.graphics.PixelMap, fx: Float, fy: Float): Boolean {
        val cx = (map.width * fx).toInt(); val cy = (map.height * fy).toInt()
        for (x in cx - 6..cx + 6) for (y in cy - 3..cy + 3) {
            val p = map[x.coerceIn(0, map.width - 1), y.coerceIn(0, map.height - 1)]
            if ((p.red + p.green + p.blue) / 3f > 0.5f) return true
        }
        return false
    }

    @Test fun turntableRunsDownTheSideAndBendsIn() {
        val classic = shoot(turntable = false, playing = true)
        val turntable = shoot(turntable = true, playing = true)
        // Halfway down: Classic's arm is well in over the record, Turntable's still near its right edge.
        assertTrue("classic reaches in", metal(classic, 0.76f, 0.456f))
        assertFalse("classic not down the side", metal(classic, 0.904f, 0.456f))
        assertTrue("turntable down the side", metal(turntable, 0.904f, 0.456f))
        assertFalse("turntable doesn't reach in there", metal(turntable, 0.76f, 0.456f))
        // Turntable's bend: from the elbow its last part heads in (left) toward the spindle.
        assertTrue("turntable's bend heads in", metal(turntable, 0.83f, 0.66f))
        shoot(turntable = false, playing = false)
        shoot(turntable = true, playing = false)
    }

    @Test fun oneChoiceOverTheStoredSwitchAndShape() {
        val d = AppSettings()
        assertEquals("as Prism comes", TonearmChoice.CLASSIC, tonearmChoice(d))
        assertEquals(TonearmStyle.CLASSIC, d.player.tonearm)
        assertEquals(TonearmChoice.TURNTABLE, tonearmChoice(d.copy(player = d.player.copy(tonearm = TonearmStyle.TURNTABLE))))
        assertEquals(TonearmChoice.OFF, tonearmChoice(d.copy(vinylTonearm = false, player = d.player.copy(tonearm = TonearmStyle.TURNTABLE))))
    }

    @Test fun theChoiceIsStored() = kotlinx.coroutines.runBlocking {
        val prefs = c.settings
        com.prism.music.ui.screens.settings.setTonearm(prefs, TonearmChoice.TURNTABLE)
        kotlinx.coroutines.withTimeout(5_000) { prefs.stored.first { it.vinylTonearm && it.player.tonearm == TonearmStyle.TURNTABLE } }
        com.prism.music.ui.screens.settings.setTonearm(prefs, TonearmChoice.OFF)
        val off = kotlinx.coroutines.withTimeout(5_000) { prefs.stored.first { !it.vinylTonearm } }
        assertEquals("the shape kept for when it's back", TonearmStyle.TURNTABLE, off.player.tonearm)
        com.prism.music.ui.screens.settings.setTonearm(prefs, TonearmChoice.CLASSIC)
        kotlinx.coroutines.withTimeout(5_000) { prefs.stored.first { it.vinylTonearm && it.player.tonearm == TonearmStyle.CLASSIC } }
        Unit
    }
}
