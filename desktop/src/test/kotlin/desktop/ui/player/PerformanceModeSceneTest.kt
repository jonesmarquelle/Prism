package desktop.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PerformancePart
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.data.prefs.VisualizerStyle
import com.prism.music.playback.VisualizerTap
import com.prism.music.ui.theme.glassSamplesThePage
import desktop.player.PlayerState
import desktop.player.VisualizerFeed
import desktop.test.TestSettings
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.screens.FullPlayerView
import desktop.ui.settings.desktopPauses
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Performance mode on the desktop: the settings the windows draw with (the shared flow's `effective()`) pause every part
 * the phone pauses that a computer has (the moving backgrounds, the visualizer, the player's motion, glass), and the
 * parts kept running (performance_keeps) stay. Drawn through the full player; pictures for a person to judge.
 */
class PerformanceModeSceneTest {
    private val images = PlayerTestKit.imageLoader()
    private val shots = File("build/shots/lyricslook").apply { mkdirs() }
    private val proofs = File("C:/Dev/Prism/.claude/desktop/proofs/lyricslook").takeIf { File("C:/Dev/Prism/.claude").isDirectory }?.apply { mkdirs() }

    private fun SettingsRepository.now(ok: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    /** Settings as the desktop draws with them: busy looks picked, Performance mode on or off, keeping [keeps]. */
    private fun drawnWith(performance: Boolean, keeps: Set<PerformancePart> = emptySet(), dark: Boolean = true): AppSettings {
        val repo = TestSettings.fresh()
        // One at a time, each read back before the next (the store writes in the background).
        val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        repo.setThemeMode(mode); repo.now { it.themeMode == mode }
        repo.setVisualizer(VisualizerStyle.BARS); repo.now { it.visualizer == VisualizerStyle.BARS }
        repo.setPlayerBackground(PlayerBackground.MESH); repo.setMeshSpeed(1.5f); repo.now { it.meshSpeed == 1.5f && it.player.background == PlayerBackground.MESH }
        repo.setBackdropMotion(true); repo.now { it.backdropMotion }
        repo.setFrostedGlass(true); repo.now { it.frostedGlass }
        keeps.forEach { repo.setPerformanceKeeps(it, true) }
        repo.now { it.behavior.performanceKeeps == keeps }
        repo.setPerformanceMode(performance)
        return repo.now { it.performanceMode == performance }
    }

    @Composable
    private fun Player(settings: AppSettings, playing: Boolean) {
        val state = PlayerState(queue = listOf(PlayerTestKit.songA, PlayerTestKit.songB), index = 0, playing = playing, positionMs = 1_000, durationMs = 200_000L)
        CompositionLocalProvider(LocalDesktopImageLoader provides images) {
            PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                FullPlayerView(
                    state = state, liked = false, activeTab = FullPlayerTab.UP_NEXT, onSelectTab = {}, onClose = {}, onToggleLike = {},
                    onToggleShuffle = {}, onPrevious = {}, onTogglePlay = {}, onNext = {}, onSeek = {}, onSkipTo = {}, onRemoveAt = {},
                    onMove = { _, _ -> }, lyricsLoader = LyricsLoader { PlayerTestKit.lyrics }, positionNow = { 1_000 },
                )
            }
        }
    }

    private val block = FloatArray(1_600 * 2) { i -> (0.6 * sin(2 * PI * 110.0 * (i / 2) / 48_000)).toFloat() }

    /** The player drawn for 1.5 s of sound; [name] saves the last picture. */
    private fun draw(name: String, settings: AppSettings): IntArray {
        val feed = VisualizerFeed()
        val scene = ImageComposeScene(1280, 800, Density(1f)) { Player(settings, playing = true) }
        try {
            var t = 0L
            var last: Image? = null
            while (t <= 1_500) { feed.onSound(block, 1_600, 48_000); last?.close(); last = scene.render(t * 1_000_000L); Thread.sleep(4); t += 33 }
            val image = last!!
            val png = image.encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(shots, "$name.png").writeBytes(png)
            proofs?.let { File(it, "$name.png").writeBytes(png) }
            val bmp = Bitmap.makeFromImage(image)
            val px = IntArray(image.width * image.height) { bmp.getColor(it % image.width, it / image.width) }
            bmp.close(); image.close()
            return px
        } finally {
            scene.close()
        }
    }

    @Test
    fun theDesktopsPartsPauseAsOnThePhone() {
        val busy = drawnWith(performance = false)
        val light = drawnWith(performance = true)
        // The visualizer, the player's moving background, your moving backgrounds and glass all pause...
        assertEquals(VisualizerStyle.BARS, busy.visualizer)
        assertEquals(VisualizerStyle.OFF, light.visualizer)
        assertTrue(busy.meshSpeed > 0f && light.meshSpeed == 0f)
        assertTrue(busy.backdropMotion && !light.backdropMotion)
        assertTrue("the desktop's glass samples the page", glassSamplesThePage(99, busy.liquidGlass, busy.frostedGlass))
        assertFalse("and doesn't under Performance mode", glassSamplesThePage(99, light.liquidGlass, light.frostedGlass))
        assertTrue("the player's motion stops", light.reduceMotion && !busy.reduceMotion)
        assertEquals(0f, light.lyricsLook.blurAmount)
        // ...and what is kept running stays.
        val keeps = drawnWith(performance = true, keeps = setOf(PerformancePart.VISUALIZER, PerformancePart.GLASS))
        assertEquals(VisualizerStyle.BARS, keeps.visualizer)
        assertTrue(glassSamplesThePage(99, keeps.liquidGlass, keeps.frostedGlass))
        assertEquals(0f, keeps.meshSpeed)
        // The desktop offers the phone's parts a computer has.
        assertEquals(listOf(PerformancePart.CANVAS, PerformancePart.BACKGROUNDS, PerformancePart.GLASS, PerformancePart.VISUALIZER), desktopPauses())
    }

    /** How many pixels along the player's bottom (left of Up next) are lit: the Bars visualizer's place. */
    private fun barsLit(px: IntArray): Int =
        (680 until 800).sumOf { y -> (0 until 940).count { x -> val c = px[y * 1280 + x]; ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF) > 90 } }

    @Test
    fun theFullPlayerDrawsNoVisualizerUnderPerformanceMode() {
        val busy = drawnWith(performance = false).let { it.copy(player = it.player.copy(background = PlayerBackground.BLACK)) }
        val light = drawnWith(performance = true).let { it.copy(player = it.player.copy(background = PlayerBackground.BLACK)) }
        val kept = drawnWith(performance = true, keeps = setOf(PerformancePart.VISUALIZER)).let { it.copy(player = it.player.copy(background = PlayerBackground.BLACK)) }
        val on = barsLit(draw("performance-0-bars-off-mode-dark", busy))
        val off = barsLit(draw("performance-1-mode-on-bars-paused-dark", light))
        val stays = barsLit(draw("performance-2-mode-on-visualizer-kept-dark", kept))
        assertTrue("bars without Performance mode ($on against $off)", on > off + 2_000)
        assertTrue("bars kept running ($stays against $off)", stays > off + 2_000)
        assertFalse("nothing listens once the player is gone", VisualizerTap.listening)
    }

    /** Pictures only: the player with its moving background and glass, Performance mode off and on, light and dark. */
    @Test
    fun proofPictures() {
        draw("performance-3-off-mesh-light", drawnWith(performance = false, dark = false))
        draw("performance-4-on-light", drawnWith(performance = true, dark = false))
        draw("performance-5-on-dark", drawnWith(performance = true, dark = true))
    }
}
