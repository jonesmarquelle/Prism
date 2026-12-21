package desktop.ui.backdrops

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MiniPlayerStyle
import com.prism.music.data.prefs.NavBarStyle
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.theme.BackdropScreen
import desktop.player.PlayerState
import desktop.ui.PrismDesktopShell
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.debug.FakePlayer
import desktop.ui.player.PlayerTestKit
import desktop.ui.shared.DesktopAmbientFrost
import desktop.ui.shared.SharedDrawing
import desktop.ui.shared.desktopGrainAlpha
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Ambient background on the desktop (the phone's frost of the playing cover) and the glass over page backgrounds:
 * the floating sidebar, the docked one and the player bar frost what's behind them, as the phone's bars do. Pictures for
 * a person to judge go to build/shots/ambient.
 */
class AmbientFrostSceneTest {
    private val shots = File("build/shots/ambient").apply { mkdirs() }
    private val dark = AppSettings().copy(themeMode = ThemeMode.DARK)
    private val light = AppSettings().copy(themeMode = ThemeMode.LIGHT)

    private fun Image.pixels(): IntArray {
        val bmp = Bitmap.makeFromImage(this)
        val px = IntArray(width * height) { bmp.getColor(it % width, it / width) }
        bmp.close()
        return px
    }

    /** Renders [w]x[h] with real time for the cover to load, keeps the last frame as [name] and returns its pixels. */
    private fun render(w: Int, h: Int, name: String, ms: Long = 4_000, content: @androidx.compose.runtime.Composable () -> Unit): IntArray {
        val scene = ImageComposeScene(w, h, Density(1f)) { content() }
        try {
            var t = 0L
            var last: Image? = null
            while (t < ms) { last?.close(); last = scene.render(t * 1_000_000L); Thread.sleep(20); t += 33 }
            File(shots, name).writeBytes(last!!.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            return last.pixels().also { last.close() }
        } finally {
            scene.close()
        }
    }

    private fun frost(settings: AppSettings, name: String, playing: Boolean = true, lastPlayed: Boolean = false): IntArray {
        val images = PlayerTestKit.imageLoader()
        val state = if (playing) PlayerState(queue = listOf(PlayerTestKit.songA), index = 0) else PlayerState()
        return render(600, 400, name) {
            CompositionLocalProvider(LocalDesktopImageLoader provides images) {
                PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                    SharedDrawing(state, { 0L }, {}, lastPlayed = PlayerTestKit.songA.takeIf { lastPlayed }) {
                        DesktopAmbientFrost(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    private fun rgb(c: Int) = Triple((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
    private fun luma(c: Int) = rgb(c).let { (r, g, b) -> 0.2126 * r + 0.7152 * g + 0.0722 * b }
    private fun chroma(c: Int) = rgb(c).let { (r, g, b) -> maxOf(r, g, b) - minOf(r, g, b) }

    /** The average color of a box (so the grain doesn't decide it). */
    private fun avg(px: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { val (cr, cg, cb) = rgb(px[y * w + x]); r += cr; g += cg; b += cb; n++ }
        return (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }

    @Test
    fun theFrostTakesThePlayingCoversColorsAndStaysDeepBehindText() {
        val withCover = frost(dark, "frost-dark.png")
        val none = frost(dark, "frost-dark-nothing-playing.png", playing = false)
        val top = avg(withCover, 600, 100, 10, 500, 120)
        val plain = avg(none, 600, 100, 10, 500, 120)
        assertTrue("the cover's color comes in at the top (${Integer.toHexString(top)})", chroma(top) > chroma(plain) + 6)
        // The phone's Ambient tone: a dark page stays deep wherever the cover is bright, so white text reads on it.
        assertTrue("and stays deep (${luma(top)})", luma(top) < 60)
        val lightTop = avg(frost(light, "frost-light.png"), 600, 100, 10, 500, 120)
        assertTrue("light: pale (${luma(lightTop)})", luma(lightTop) > 200)
    }

    @Test
    fun withNothingPlayingItIsTheSongPlayedLast() {
        val last = avg(frost(dark, "frost-dark-last-played.png", playing = false, lastPlayed = true), 600, 100, 10, 500, 120)
        val none = avg(frost(dark, "frost-dark-nothing.png", playing = false), 600, 100, 10, 500, 120)
        assertTrue("the last song's cover colors it", chroma(last) > chroma(none) + 6)
    }

    @Test
    fun theGrainIsLighterOnAComputersBiggerPixels() {
        assertEquals("a phone's density: the phone's own strength", 0.5f, desktopGrainAlpha(dark = true, density = 2.75f), 0.001f)
        assertEquals(0.35f, desktopGrainAlpha(dark = false, density = 3f), 0.001f)
        assertTrue("100 % scaling: much lighter", desktopGrainAlpha(dark = true, density = 1f) < 0.2f)
        assertTrue("150 %: between", desktopGrainAlpha(dark = true, density = 1.5f) in 0.2f..0.3f)
        assertTrue("never gone", desktopGrainAlpha(dark = true, density = 0.5f) > 0.15f)
        // In the picture: neighboring pixels of the frost differ by a few levels, not the phone's 17.
        val px = frost(dark, "frost-dark-grain.png")
        var biggest = 0
        for (x in 200 until 400) biggest = maxOf(biggest, kotlin.math.abs(luma(px[300 * 600 + x]) - luma(px[300 * 600 + x + 1])).toInt())
        assertTrue("grain step $biggest", biggest in 1..9)
    }

    // ------------------------------------------------------------------ Glass over the page's background

    private fun shell(settings: AppSettings, name: String): IntArray {
        val player = FakePlayer(PlayerState(queue = listOf(PlayerTestKit.songA, PlayerTestKit.songB), index = 0, durationMs = 200_000L))
        val images = PlayerTestKit.imageLoader()
        return render(1200, 760, name, ms = 4_500) {
            CompositionLocalProvider(LocalDesktopImageLoader provides images) {
                PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                    PrismDesktopShell(
                        player = player, searchSource = desktop.ui.state.SearchSource { desktop.ui.state.SearchSections() },
                        navigator = DesktopNavigator(Route.Home), darkTheme = settings.themeMode == ThemeMode.DARK,
                    )
                }
            }
        }
    }

    private fun AppSettings.on(style: String) = copy(backdrops = BackdropScreen.entries.associate { it.name to style })

    /** How much a box's average color changes between two pictures (0-765). */
    private fun moved(a: IntArray, b: IntArray, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val (r1, g1, b1) = rgb(avg(a, 1200, x0, y0, x1, y1)); val (r2, g2, b2) = rgb(avg(b, 1200, x0, y0, x1, y1))
        return kotlin.math.abs(r1 - r2) + kotlin.math.abs(g1 - g2) + kotlin.math.abs(b1 - b2)
    }

    @Test
    fun theFloatingSidebarAndTheBarFrostTheBackgroundBehindThem() {
        val still = dark.copy(backdropMotion = false)
        val sunset = shell(still.on("SUNSET"), "home-dark-sunset-glass.png")
        val navy = shell(still.on("COLOR|#1E3A5F"), "home-dark-navy-glass.png")
        val solidChrome = shell(still.on("SUNSET").copy(frostedGlass = false, liquidGlass = false), "home-dark-sunset-glass-off.png")
        // An empty stretch of the sidebar (between its items and its foot) and of the bar (left of its controls).
        val sidebar = intArrayOf(30, 300, 220, 500)
        val bar = intArrayOf(320, 690, 480, 740)
        fun m(a: IntArray, b: IntArray, box: IntArray) = moved(a, b, box[0], box[1], box[2], box[3])
        assertTrue("the sidebar shows the background through it (${m(sunset, navy, sidebar)})", m(sunset, navy, sidebar) > 24)
        assertTrue("so does the bar (${m(sunset, navy, bar)})", m(sunset, navy, bar) > 24)
        assertTrue("with glass off they stay solid (${m(sunset, solidChrome, sidebar)})", m(sunset, solidChrome, sidebar) > 24)
        shell(still.on("SUNSET").copy(navStyle = NavBarStyle.DOCKED), "home-dark-sunset-docked.png")
        shell(still.on("SUNSET").copy(miniPlayerStyle = MiniPlayerStyle.PILL), "home-dark-sunset-pill.png")
        shell(dark, "home-dark-ambient-frost.png")
        shell(light, "home-light-ambient-frost.png")
        shell(light.on("AURORA").copy(backdropMotion = false), "home-light-aurora-glass.png")
    }
}
