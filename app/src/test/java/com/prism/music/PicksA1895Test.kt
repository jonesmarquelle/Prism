package com.prism.music

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.BehaviorPrefs
import com.prism.music.data.prefs.NavBarFill
import com.prism.music.data.prefs.NavBarTint
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.ScreenSpeed
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.playback.AudioDiagnostics
import com.prism.music.ui.DisplayModeInfo
import com.prism.music.ui.player.canvasHeldReason
import com.prism.music.ui.player.canvasScrim
import com.prism.music.ui.player.coverGradientOf
import com.prism.music.ui.player.stops
import com.prism.music.ui.preferredModeId
import com.prism.music.ui.screens.speedDialPages
import com.prism.music.ui.screens.speedDialTiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * 1.8.9.5 §5 picks A:
 * - I125 (#682) "One color" player background
 * - I138 (#690) Canvas brightness
 * - D89/I153/I202 Canvas held-still reason and diagnostics header
 * - I184 (#725) Tab bar color
 * - I196 (#730) Speed dial rows (3 / 5 / 6)
 * - I139 (#691, #688) Screen speed (Phone decides / Fastest / 60 Hz)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class PicksA1895Test {

    // ------------------------------------------------------------------ I125 (#682): One color player background

    private fun hueOf(argb: Int): Float = FloatArray(3).also { ColorUtils.colorToHSL(argb, it) }[0]
    private fun hueDiff(a: Float, b: Float): Float = abs(a - b).let { if (it > 180f) 360f - it else it }

    @Test fun oneColorBackdropUsesOnlyPinkShadesOnPinkCover() {
        val pink = 0xFFE82270.toInt()
        val cyan = 0xFF00D4FF.toInt()
        val bmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(pink)
        // A contrasting cyan patch that Cover gradient would pick as second color.
        canvas.drawRect(0f, 0f, 50f, 50f, Paint().apply { color = cyan })

        val grad = coverGradientOf(bmp)!!
        assertNotEquals("regular gradient mixes two colors", grad.lead, grad.second)

        val mono = grad.oneColor()
        assertEquals(grad.lead, mono.second)
        val pinkHue = hueOf(pink)
        for (depth in listOf(0f, 0.5f, 1f)) {
            val stops = mono.stops(depth)
            assertTrue("top stays pink at depth $depth", hueDiff(hueOf(stops.top), pinkHue) < 12f)
            assertTrue("middle stays pink at depth $depth", hueDiff(hueOf(stops.middle), pinkHue) < 12f)
            if (depth < 1f) {
                assertTrue("foot stays pink at depth $depth", hueDiff(hueOf(stops.foot), pinkHue) < 12f)
            }
            // White text stays readable on every stop.
            assertTrue("top readable", ColorUtils.calculateContrast(0xFFFFFFFF.toInt(), stops.top) >= 4.5)
            assertTrue("middle readable", ColorUtils.calculateContrast(0xFFFFFFFF.toInt(), stops.middle) >= 4.5)
            assertTrue("foot readable", ColorUtils.calculateContrast(0xFFFFFFFF.toInt(), stops.foot) >= 4.5)
        }
    }

    @Test fun oneColorAndNewLookKeysRoundTripThroughLookCode() {
        val prefs = SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        runBlocking {
            prefs.editNow { it.clear() }
            prefs.setPlayerBackground(PlayerBackground.ONE_COLOR)
            prefs.setCanvasBrightness(1.35f)
            prefs.setNavBarTint(NavBarTint.ACCENT)
        }
        val until = System.currentTimeMillis() + 5_000
        while (prefs.stored.value.let { it.player.background != PlayerBackground.ONE_COLOR || it.view.navBarTint != NavBarTint.ACCENT } && System.currentTimeMillis() < until) Thread.sleep(10)

        val raw = runBlocking { withTimeout(5_000) { prefs.lookValues.first { it["player_background"] == "s:ONE_COLOR" && it["nav_bar_tint"] == "s:ACCENT" && "canvas_brightness" in it } } }
        val code = LookCode.encode(Look(id = "picks", name = "Picks A", values = raw))
        val decoded = LookCode.decode(code, prefs.lookKinds)!!
        assertEquals("s:ONE_COLOR", decoded.values["player_background"])
        assertEquals("s:ACCENT", decoded.values["nav_bar_tint"])
        assertTrue("canvas_brightness encoded", decoded.values["canvas_brightness"]?.startsWith("f:") == true)
        runBlocking { prefs.editNow { it.clear() } }
    }

    // ------------------------------------------------------------------ I138 (#690): Canvas brightness

    @Test fun canvasScrimStaysInRangeAndReadableAtSliderEnds() {
        val def = canvasScrim(1f, 0f, video = false, brightness = 1f)
        val bright = canvasScrim(1f, 0f, video = false, brightness = 1.5f)
        val dark = canvasScrim(1f, 0f, video = false, brightness = 0.5f)
        // Brighter means lighter top/middle darkening; darker means heavier darkening.
        assertTrue("brighter lifts top scrim", bright[0] < def[0])
        assertTrue("brighter lifts mid scrim", bright[1] < def[1])
        assertTrue("darker deepens top scrim", dark[0] > def[0])
        assertTrue("darker deepens mid scrim", dark[1] > def[1])
        // Every combination stays within 0..0.92, the bottom >= 0.55 for white text and the top >= 0.2 under the controls.
        for (b in listOf(0.5f, 1f, 1.5f)) {
            for (c in listOf(0f, 1f)) {
                for (p in listOf(0f, 1f)) {
                    for (v in listOf(false, true)) {
                        val s = canvasScrim(c, p, v, b)
                        for (i in 0..2) {
                            assertTrue("in range 0..0.92 (b=$b c=$c p=$p v=$v i=$i -> ${s[i]})", s[i] in 0f..0.92f)
                        }
                        assertTrue("bottom stays readable (b=$b c=$c p=$p v=$v -> ${s[2]})", s[2] >= 0.55f)
                        assertTrue("top keeps the controls readable (b=$b c=$c p=$p v=$v -> ${s[0]})", s[0] >= 0.2f * c)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ D89/I153/I202: Canvas held still + diagnostics

    @Test fun canvasHeldReasonExplainsWhyItIsStill() {
        assertNull(canvasHeldReason(performancePaused = false, powerSave = false, hot = false))
        assertEquals("Performance mode", canvasHeldReason(performancePaused = true, powerSave = false, hot = false))
        assertEquals("Battery saver", canvasHeldReason(performancePaused = false, powerSave = true, hot = false, movesInSaver = false))
        assertNull("movesInSaver lets it run in battery saver", canvasHeldReason(performancePaused = false, powerSave = true, hot = false, movesInSaver = true))
        assertEquals("Hot phone", canvasHeldReason(performancePaused = false, powerSave = false, hot = true))
    }

    @Test fun diagnosticsHeaderLogsBatterySaverAndThermalState() {
        assertEquals("none", AudioDiagnostics.thermalStateName(0))
        assertEquals("severe", AudioDiagnostics.thermalStateName(3))
        assertEquals("battery saver true, thermal severe", AudioDiagnostics.phoneStrainHeader(true, 3))
        assertEquals("battery saver false, thermal n/a", AudioDiagnostics.phoneStrainHeader(false, null))
    }

    // ------------------------------------------------------------------ I184 (#725): Tab bar color

    @Test fun navBarFillColorTintsWithAccentWhenPicked() {
        val surface = Color(0xFF1E1E22)
        val accent = Color(0xFFE53935) // red
        // Default (USUAL) unchanged.
        assertEquals(Color.Unspecified, navBarFillColor(NavBarFill.GLASS, NavBarTint.USUAL, surface, accent, dark = true))
        assertEquals(surface, navBarFillColor(NavBarFill.SOLID, NavBarTint.USUAL, surface, accent, dark = true))
        // ACCENT tints GLASS, LIGHT, and SOLID toward the accent color.
        val glassAccent = navBarFillColor(NavBarFill.GLASS, NavBarTint.ACCENT, surface, accent, dark = true)
        val solidAccent = navBarFillColor(NavBarFill.SOLID, NavBarTint.ACCENT, surface, accent, dark = true)
        assertNotEquals(Color.Unspecified, glassAccent)
        assertTrue("glass accent carries red hue", glassAccent.red > glassAccent.blue + 0.15f)
        assertTrue("solid accent carries red hue", solidAccent.red > solidAccent.blue + 0.15f)
    }

    // ------------------------------------------------------------------ I196 (#730): Speed dial rows (3 / 5 / 6)

    @Test fun speedDialRowsChangesTilesPerPage() {
        val items = (1..60).map { i -> SongItem(Song(id = "s$i", title = "Song $i", artists = emptyList())) }
        assertEquals(listOf(9, 9, 9), speedDialPages(speedDialTiles(items, emptyList(), emptyList(), youtubeOnly = false, rows = 3), rows = 3).map { it.size })
        assertEquals(listOf(15, 15, 15), speedDialPages(speedDialTiles(items, emptyList(), emptyList(), youtubeOnly = false, rows = 5), rows = 5).map { it.size })
        assertEquals(listOf(18, 18, 18), speedDialPages(speedDialTiles(items, emptyList(), emptyList(), youtubeOnly = false, rows = 6), rows = 6).map { it.size })
    }

    // ------------------------------------------------------------------ I139 (#691, #688): Screen speed

    @Test fun preferredModeIdPicks60OrFastestOrPhoneDecides() {
        val modes = listOf(
            DisplayModeInfo(1, 1080, 2400, 60f),
            DisplayModeInfo(2, 1080, 2400, 90f),
            DisplayModeInfo(3, 1080, 2400, 120f),
            DisplayModeInfo(4, 720, 1600, 144f),
        )
        assertEquals(0, preferredModeId(modes, currentId = 3, speed = ScreenSpeed.PHONE))
        assertEquals(3, preferredModeId(modes, currentId = 1, speed = ScreenSpeed.FASTEST))
        assertEquals(1, preferredModeId(modes, currentId = 3, speed = ScreenSpeed.HZ60))
    }

    @Test fun performanceModePausesFastestButKeeps60Hz() {
        val fastest = AppSettings(performanceMode = true, behavior = BehaviorPrefs(screenSpeed = ScreenSpeed.FASTEST))
        assertEquals(ScreenSpeed.PHONE, fastest.effective().behavior.screenSpeed)
        val hz60 = AppSettings(performanceMode = true, behavior = BehaviorPrefs(screenSpeed = ScreenSpeed.HZ60))
        assertEquals(ScreenSpeed.HZ60, hz60.effective().behavior.screenSpeed)
    }
}
