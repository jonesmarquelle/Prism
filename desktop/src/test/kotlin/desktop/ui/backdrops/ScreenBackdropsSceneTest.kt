package desktop.ui.backdrops

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.components.LocalHiddenByPlayer
import com.prism.music.ui.player.CoverGradient
import com.prism.music.ui.player.PlayerFallbackBackdrop
import com.prism.music.ui.theme.BackdropScreen
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.debug.FakePlayer
import desktop.ui.player.PlayerTestKit
import desktop.ui.shared.DesktopScreenBackdrop
import desktop.ui.shared.PlayerBackground
import desktop.ui.shared.SharedDrawing
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import coil3.toBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * Screen backgrounds and the player's cover gradients drawn into pictures (no window): a moving background moves only
 * with Gentle motion on, Reduce motion off and the window shown, and a still one asks for no new frames; Softness
 * washes it; Gradient and One color are the phone's. Pictures for a person to judge go to build/shots/backdrops.
 */
class ScreenBackdropsSceneTest {
    private val shots = File("build/shots/backdrops").apply { mkdirs() }
    private val dark = AppSettings().copy(themeMode = ThemeMode.DARK)
    private val light = AppSettings().copy(themeMode = ThemeMode.LIGHT)

    private fun AppSettings.on(style: String) = copy(backdrops = BackdropScreen.entries.associate { it.name to style })

    @Composable
    private fun Page(settings: AppSettings, hidden: () -> Boolean = { false }) {
        PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
            CompositionLocalProvider(LocalHiddenByPlayer provides hidden) {
                SharedDrawing(PlayerState(), { 0L }, {}) { DesktopScreenBackdrop(BackdropScreen.HOME) {} }
            }
        }
    }

    private fun Image.pixels(): IntArray {
        val bmp = Bitmap.makeFromImage(this)
        val px = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) px[y * width + x] = bmp.getColor(x, y)
        bmp.close()
        return px
    }

    private fun ImageComposeScene.frame(ms: Long): IntArray = render(ms * 1_000_000L).let { img -> img.pixels().also { img.close() } }

    /** Settles the scene, then: the picture at 0.6 s and at 3 s, and whether it still asks for frames. */
    private class Run(val early: IntArray, val late: IntArray, val asksForFrames: Boolean)

    private fun run(settings: AppSettings, hidden: () -> Boolean = { false }): Run {
        val scene = ImageComposeScene(320, 200, Density(1f)) { Page(settings, hidden) }
        try {
            var t = 0L
            while (t < 600) { scene.render(t * 1_000_000L).close(); t += 16 }
            val early = scene.frame(600)
            t = 616
            while (t < 3_000) { scene.render(t * 1_000_000L).close(); t += 16 }
            val late = scene.frame(3_000)
            return Run(early, late, scene.hasInvalidations())
        } finally {
            scene.close()
        }
    }

    private fun changed(a: IntArray, b: IntArray) = a.indices.count { a[it] != b[it] }

    @Test
    fun aMovingBackgroundMovesWithGentleMotion() {
        val r = run(dark.on("AURORA"))
        assertTrue("the fields drift", changed(r.early, r.late) > 1_000)
        assertTrue("and keep asking for frames", r.asksForFrames)
    }

    @Test
    fun withGentleMotionOffItHoldsStillAndAsksForNoFrames() {
        val r = run(dark.on("AURORA").copy(backdropMotion = false))
        assertEquals(0, changed(r.early, r.late))
        assertFalse("a still background is not redrawn every frame", r.asksForFrames)
    }

    @Test
    fun reduceMotionStopsIt() {
        val r = run(dark.on("AURORA").copy(reduceMotion = true))
        assertEquals(0, changed(r.early, r.late))
        assertFalse(r.asksForFrames)
    }

    @Test
    fun performanceModeStopsIt() {
        val r = run(dark.on("WAVES").copy(performanceMode = true).effective())
        assertEquals(0, changed(r.early, r.late))
        assertFalse(r.asksForFrames)
    }

    @Test
    fun aStillPatternAsksForNoFrames() {
        // Dots don't move even with Gentle motion on (only fields, waves and ripples do).
        val r = run(dark.on("DOTS"))
        assertEquals(0, changed(r.early, r.late))
        assertFalse(r.asksForFrames)
    }

    @Test
    fun whileTheWindowIsMinimizedItHoldsStillThenCarriesOn() {
        var hidden by mutableStateOf(false)
        val scene = ImageComposeScene(320, 200, Density(1f)) { Page(dark.on("AURORA"), { hidden }) }
        try {
            var t = 0L
            while (t < 600) { scene.render(t * 1_000_000L).close(); t += 16 }
            hidden = true
            scene.render(616 * 1_000_000L).close()
            scene.render(632 * 1_000_000L).close()
            val held = scene.frame(648)
            t = 664
            while (t < 3_000) { scene.render(t * 1_000_000L).close(); t += 16 }
            assertEquals("minimized: no drift", 0, changed(held, scene.frame(3_000)))
            assertFalse("and no frames asked for", scene.hasInvalidations())
            hidden = false
            t = 3_016
            while (t < 5_000) { scene.render(t * 1_000_000L).close(); t += 16 }
            assertTrue("shown again, it moves on", changed(held, scene.frame(5_000)) > 1_000)
        } finally {
            scene.close()
        }
    }

    private fun meanLuma(px: IntArray): Double = px.sumOf { c ->
        0.2126 * ((c shr 16) and 0xFF) + 0.7152 * ((c shr 8) and 0xFF) + 0.0722 * (c and 0xFF)
    } / px.size

    @Test
    fun softnessWashesTheBackgroundTowardThePage() {
        val darkNone = meanLuma(run(dark.on("SUNSET").copy(backdropDim = 0f, backdropMotion = false)).late)
        val darkFull = meanLuma(run(dark.on("SUNSET").copy(backdropDim = 0.8f, backdropMotion = false)).late)
        assertTrue("dark: the wash darkens ($darkNone -> $darkFull)", darkFull < darkNone - 5)
        val lightNone = meanLuma(run(light.on("SUNSET").copy(backdropDim = 0f, backdropMotion = false)).late)
        val lightFull = meanLuma(run(light.on("SUNSET").copy(backdropDim = 0.8f, backdropMotion = false)).late)
        assertTrue("light: the wash lightens ($lightNone -> $lightFull)", lightFull > lightNone + 3)
    }

    // ------------------------------------------------------------------ The player's cover gradients

    @Test
    fun oneColorIsTheLeadColorAllTheWayDown() {
        val g = CoverGradient(0xFFE4572E.toInt(), 0xFF29335C.toInt())
        assertEquals(g.lead, g.oneColor().second)
        assertEquals(g.lead, g.oneColor().lead)
    }

    @Test
    fun theCoversTwoColorsAreFoundOnTheDesktop() {
        val bmp = coil3.Image(org.jetbrains.skia.Image.makeFromEncoded(PlayerTestKit.coverPng(PlayerTestKit.songA.thumbnail!!)).toComposeImageBitmap()).toBitmap()
        val g = com.prism.music.ui.player.coverGradientOf(bmp)!!
        assertTrue("two hues: ${Integer.toHexString(g.lead)} ${Integer.toHexString(g.second)}", hueApart(hue(g.lead), hue(g.second)) > 30f)
    }

    @Test
    fun theDesktopsColorUtilsMatchAndroidX() {
        val cu = androidx.core.graphics.ColorUtils
        assertEquals(21.0, cu.calculateContrast(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.01)
        assertEquals(0xFF7F7F7F.toInt(), cu.blendARGB(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.5f))
        assertEquals(0xFF808080.toInt(), cu.compositeColors(0x80FFFFFF.toInt(), 0xFF000000.toInt()))
    }

    private fun hue(c: Int): Float = FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(c, it) }[0]

    private fun hueApart(a: Float, b: Float) = kotlin.math.abs(a - b).let { if (it > 180f) 360f - it else it }

    /** The player's background alone for [pick], the cover loaded (real time passes for it). */
    private fun playerBackground(pick: PlayerBackground, settings: AppSettings = dark, name: String? = null): IntArray {
        val s = settings.copy(player = settings.player.copy(background = pick))
        val images = PlayerTestKit.imageLoader()
        val state = PlayerState(queue = listOf(PlayerTestKit.songA), index = 0)
        val scene = ImageComposeScene(640, 400, Density(1f)) {
            CompositionLocalProvider(LocalDesktopImageLoader provides images) {
                PrismDesktopTheme(settings = s, systemDark = true) {
                    SharedDrawing(state, { 0L }, {}) { PlayerBackground(PlayerTestKit.songA.thumbnail) }
                }
            }
        }
        try {
            var t = 0L
            var last: Image? = null
            // Real time for the cover to load (a retry waits 1.5 s), then scene time for its colors to fade in (900 ms).
            while (t < 6_000) { last?.close(); last = scene.render(t * 1_000_000L); Thread.sleep(25); t += 33 }
            if (name != null) File(shots, name).writeBytes(last!!.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            return last!!.pixels().also { last.close() }
        } finally {
            scene.close()
        }
    }

    @Test
    fun gradientAndOneColorAreTheCoversOwnColors() {
        val gradient = playerBackground(PlayerBackground.GRADIENT, name = "player-gradient-dark.png")
        val one = playerBackground(PlayerBackground.ONE_COLOR, name = "player-one-color-dark.png")
        val w = 640
        fun at(px: IntArray, x: Int, y: Int) = px[y * w + x]
        val fallback = PlayerFallbackBackdrop.toArgb()
        assertNotEquals("the cover's colors came in", fallback, at(gradient, 20, 10))
        // The cover is orange over navy: Gradient runs from one to the other, One color stays in the lead's hue.
        val gTop = hue(at(gradient, 60, 20)); val gMid = hue(at(gradient, 320, 190))
        val oTop = hue(at(one, 60, 20)); val oMid = hue(at(one, 320, 190))
        assertTrue("Gradient: two hues ($gTop, $gMid)", hueApart(gTop, gMid) > 40f)
        assertTrue("One color: one hue ($oTop, $oMid)", hueApart(oTop, oMid) < 20f)
        assertTrue("both start from the same lead color", hueApart(gTop, oTop) < 20f)
    }

    // ------------------------------------------------------------------ Pictures for a person to judge

    private fun shell(settings: AppSettings, name: String, route: Route = Route.Home, w: Int = 1200, h: Int = 760, cover: Boolean = false) {
        // With [cover], a song with a drawn cover plays (the ambient frost and Now playing are made from it).
        val player = if (cover) FakePlayer(PlayerState(queue = listOf(PlayerTestKit.songA, PlayerTestKit.songB), index = 0, durationMs = 200_000L))
            else FakePlayer.withDemoQueue()
        val images = PlayerTestKit.imageLoader()
        val scene = ImageComposeScene(w, h, Density(1f)) {
            CompositionLocalProvider(LocalDesktopImageLoader provides images.takeIf { cover }) {
                PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                    PrismDesktopShell(player = player, searchSource = desktop.ui.state.SearchSource { desktop.ui.state.SearchSections() }, navigator = DesktopNavigator(route), darkTheme = settings.themeMode == ThemeMode.DARK)
                }
            }
        }
        try {
            var t = 0L
            var last: Image? = null
            val until = if (cover) 5_000 else 1_200
            while (t < until) { last?.close(); last = scene.render(t * 1_000_000L); Thread.sleep(if (cover) 20 else 4); t += 33 }
            File(shots, name).writeBytes(last!!.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            last.close()
        } finally {
            scene.close()
        }
    }

    @Test
    fun picturesOfBackgroundsBehindHome() {
        shell(dark.on("AURORA"), "home-dark-aurora.png")
        shell(light.on("AURORA"), "home-light-aurora.png")
        shell(dark.on("CONSTELLATION"), "home-dark-constellation.png")
        shell(light.on("WAVES"), "home-light-waves.png")
        shell(light.on("SUNSET"), "home-light-sunset.png")
        shell(dark.on("COLOR|#1E3A5F"), "home-dark-solid-navy.png")
        shell(light.on("COLOR|#FFE600"), "home-light-solid-yellow.png")
        shell(dark, "home-dark-ambient.png")
        shell(dark.on("ARTWORK"), "home-dark-now-playing-cover.png", cover = true)
        shell(light.on("DIAMONDS").copy(backdropDim = 0.8f), "home-light-diamonds-softness-full.png")
        shell(dark.on("MOSAIC"), "settings-dark-mosaic.png", route = Route.Settings())
        listOf("home-dark-aurora.png", "home-light-solid-yellow.png").forEach { assertTrue(File(shots, it).length() > 10_000) }
    }

    @Test
    fun pictureOfTheEditor() {
        val repo = desktop.test.TestSettings.fresh()
        repo.setBackdrops(BackdropScreen.entries.associate { it.name to "AURORA" })
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(5_000) { repo.stored.first { it.backdrops.isNotEmpty() } } }
        val scene = ImageComposeScene(1000, 1500, Density(1f)) {
            val s = dark.on("AURORA")
            PrismDesktopTheme(settings = s, systemDark = true) {
                SharedDrawing(PlayerState(), { 0L }, {}) {
                    DesktopScreenBackdrop(BackdropScreen.SETTINGS) {
                        desktop.ui.settings.pages.ScreenBackgrounds(
                            desktop.ui.settings.PageContext(s, repo, null, desktop.ui.settings.SettingsActions()),
                            desktop.ui.settings.pages.BackdropWrites({}, {}, {}, {}), onBack = {},
                        )
                    }
                }
            }
        }
        try {
            var t = 0L
            var last: Image? = null
            while (t < 1_000) { last?.close(); last = scene.render(t * 1_000_000L); Thread.sleep(4); t += 33 }
            File(shots, "editor-dark-aurora-everywhere.png").writeBytes(last!!.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            last.close()
        } finally {
            scene.close()
        }
    }

    @Test
    fun picturesOfTheGradientsInLight() {
        playerBackground(PlayerBackground.GRADIENT, light, "player-gradient-light-theme.png")
        playerBackground(PlayerBackground.ONE_COLOR, light.copy(view = light.view.copy(gradientDepth = 1f)), "player-one-color-depth-full.png")
    }
}
