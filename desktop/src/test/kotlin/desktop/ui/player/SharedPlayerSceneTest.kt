package desktop.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsAlign
import com.prism.music.data.prefs.LyricsColor
import com.prism.music.data.prefs.LyricsStyle
import com.prism.music.data.prefs.LyricsWeight
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.PlayerLayout
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.data.prefs.VisualizerStyle
import com.prism.music.playback.VisualizerTap
import com.prism.music.ui.theme.PLAYER_BACKDROP
import desktop.player.PlayerState
import desktop.player.VisualizerFeed
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.screens.FullPlayerView
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * The full player drawn into pictures (no window): the phone's lyric renderer redraws only the sung line as the song
 * plays, Lyrics' colors and the visualizer change the pixels, and a set of pictures of the player in several Player and
 * Lyrics settings, light and dark, for a person to look at (build/shots/player).
 */
class SharedPlayerSceneTest {
    private val shots = File("build/shots/player").apply { mkdirs() }
    private val images = PlayerTestKit.imageLoader()
    private val dark = AppSettings().copy(themeMode = ThemeMode.DARK)

    @Composable
    private fun Player(settings: AppSettings, state: PlayerState, positionNow: () -> Long, lyrics: LyricsLoader = LyricsLoader { PlayerTestKit.lyrics }) {
        CompositionLocalProvider(LocalDesktopImageLoader provides images) {
            PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                FullPlayerView(
                    state = state, liked = false, activeTab = FullPlayerTab.UP_NEXT, onSelectTab = {}, onClose = {}, onToggleLike = {},
                    onToggleShuffle = {}, onPrevious = {}, onTogglePlay = {}, onNext = {}, onSeek = {}, onSkipTo = {}, onRemoveAt = {},
                    onMove = { _, _ -> }, lyricsLoader = lyrics, positionNow = positionNow,
                )
            }
        }
    }

    private fun state(playing: Boolean, at: Long) = PlayerState(
        queue = listOf(PlayerTestKit.songA, PlayerTestKit.songB), index = 0, playing = playing, positionMs = at, durationMs = 200_000L,
    )

    /** Renders frames for [ms] of the scene's time from [fromMs], [between] each (real time passes too, for pictures to load). */
    private fun ImageComposeScene.run(fromMs: Long, ms: Long, stepMs: Long = 33, between: () -> Unit = {}): Image {
        var t = fromMs
        var last: Image? = null
        while (t <= fromMs + ms) {
            between()
            last?.close()
            last = render(t * 1_000_000L)
            Thread.sleep(4)
            t += stepMs
        }
        return last!!
    }

    private fun Image.pixels(): IntArray {
        val bmp = Bitmap.makeFromImage(this)
        val px = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) px[y * width + x] = bmp.getColor(x, y)
        bmp.close()
        return px
    }

    @OptIn(InternalComposeTracingApi::class)
    @Test
    fun onlyTheSungLineRedrawsAsTheSongPlays() {
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        val counting = java.util.concurrent.atomic.AtomicBoolean(false)
        Composer.setTracer(object : CompositionTracer {
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                if (counting.get()) counts.getOrPut(info.substringBefore(' ')) { AtomicInteger() }.incrementAndGet()
            }
            override fun traceEventEnd() {}
            override fun isTraceInProgress(): Boolean = true
        })
        // The player's place moves with the scene's clock: 5.6 s in, the first line being sung (it ends at 9 s).
        var nowMs = 0L
        val scene = ImageComposeScene(1280, 800, Density(1f)) { Player(dark, state(playing = true, at = 5_600), { 5_600 + nowMs }) }
        try {
            // Settled first (the lines found their places, the first line's fade in done).
            scene.run(0, 1_200) { }
            nowMs = 1_200
            counting.set(true)
            var t = 1_200L
            val before = scene.render(t * 1_000_000L).pixels()
            while (t < 2_700) { t += 33; nowMs = t; scene.render(t * 1_000_000L).close() }
            val after = scene.render(t * 1_000_000L).pixels()
            counting.set(false)
            val resting = counts["com.prism.music.ui.player.RestingLine"]?.get() ?: 0
            val panel = counts["com.prism.music.ui.player.LyricsPanel"]?.get() ?: 0
            assertEquals("the lines not being sung never redraw as the song plays", 0, resting)
            assertEquals("nor does the lyrics page around them", 0, panel)
            assertTrue("the sung line moves on (its sweep)", before.indices.count { before[it] != after[it] } > 50)
        } finally {
            counting.set(false)
            Composer.setTracer(object : CompositionTracer {
                override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {}
                override fun traceEventEnd() {}
                override fun isTraceInProgress(): Boolean = false
            })
            scene.close()
        }
    }

    /** How many pixels of [px] (a 1280 × 800 picture) in the lyrics' column are strongly red. */
    private fun redInLyrics(px: IntArray): Int {
        var n = 0
        for (y in 60 until 760) for (x in 440 until 940) {
            val c = px[y * 1280 + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r > 200 && g < 150 && b < 150) n++
        }
        return n
    }

    @Test
    fun theSungColorPaintsTheSungWords() {
        val black = dark.copy(player = dark.player.copy(background = PlayerBackground.BLACK))
        val red = black.copy(lyricsLook = black.lyricsLook.copy(sungColor = LyricsColor.CUSTOM, sungCustom = 0xFFFF2020.toInt()))
        fun drawn(s: AppSettings): IntArray {
            val scene = ImageComposeScene(1280, 800, Density(1f)) { Player(s, state(playing = false, at = 7_500), { 7_500 }) }
            return try { scene.run(0, 900).pixels() } finally { scene.close() }
        }
        // The prism underline under the sung line has a little red in it; the sung words in red have far more.
        val plain = redInLyrics(drawn(black))
        val sung = redInLyrics(drawn(red))
        assertTrue("Sung color: the sung words in red ($sung red pixels against $plain)", sung > plain + 1_000)
    }

    private fun sine(frames: Int) = FloatArray(frames * 2) { i -> (0.6 * sin(2 * PI * 110.0 * (i / 2) / 48_000)).toFloat() }

    @Test
    fun visualizerBarsRiseWithTheSound() {
        val black = dark.copy(player = dark.player.copy(background = PlayerBackground.BLACK))
        val feed = VisualizerFeed()
        val block = sine(1_600)
        fun lit(s: AppSettings): Int {
            val scene = ImageComposeScene(1280, 800, Density(1f)) { Player(s, state(playing = true, at = 1_000), { 1_000 }, LyricsLoader.None) }
            return try {
                val px = scene.run(0, 1_500) { feed.onSound(block, 1_600, 48_000) }.pixels()
                // Along the bottom, left of the Up next panel.
                (680 until 800).sumOf { y -> (0 until 940).count { x -> val c = px[y * 1280 + x]; ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF) > 90 } }
            } finally { scene.close() }
        }
        val off = lit(black)
        val bars = lit(black.copy(visualizer = VisualizerStyle.BARS))
        assertTrue("bars along the bottom ($bars lit against $off)", bars > off + 2_000)
        assertTrue("nothing listens once the player is gone", !VisualizerTap.listening)
    }

    private data class Shot(val name: String, val settings: (AppSettings) -> AppSettings, val playing: Boolean = false)

    private val shotList = listOf(
        Shot("1-standard-mesh-prism", { it }),
        Shot("2-vinyl-blur-karaoke", {
            it.copy(
                player = it.player.copy(layout = PlayerLayout.VINYL, background = PlayerBackground.BLUR),
                lyricsLook = it.lyricsLook.copy(style = LyricsStyle.KARAOKE, sungColor = LyricsColor.SPECTRUM),
            )
        }),
        Shot("3-cassette-theme-glow-centered", {
            it.copy(
                player = it.player.copy(layout = PlayerLayout.CASSETTE, background = PlayerBackground.THEME),
                lyricsLook = it.lyricsLook.copy(style = LyricsStyle.GLOW),
                lyrics = it.lyrics.copy(align = LyricsAlign.CENTER),
            )
        }),
        Shot("4-lyrics-layout-your-background-typewriter", {
            it.copy(
                player = it.player.copy(layout = PlayerLayout.LYRICS, background = PlayerBackground.APPEARANCE, backdropShow = 0.7f),
                backdrops = it.backdrops + (PLAYER_BACKDROP to "CONSTELLATION"),
                lyricsLook = it.lyricsLook.copy(style = LyricsStyle.TYPEWRITER, uppercase = true),
            )
        }),
        Shot("5-minimal-black-calm-bold-bars", {
            it.copy(
                player = it.player.copy(layout = PlayerLayout.MINIMAL, background = PlayerBackground.BLACK),
                lyricsLook = it.lyricsLook.copy(style = LyricsStyle.CALM, weight = LyricsWeight.BOLD, sungColor = LyricsColor.ACCENT),
                visualizer = VisualizerStyle.BARS,
            )
        }, playing = true),
    )

    @Test
    fun picturesOfThePlayerInItsSettings() {
        val feed = VisualizerFeed()
        val block = sine(1_600)
        for (shot in shotList) for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            val s = shot.settings(AppSettings().copy(themeMode = mode))
            val at = 7_600L
            val scene = ImageComposeScene(1280, 800, Density(1f)) { Player(s, state(shot.playing, at), { at }) }
            try {
                val image = scene.run(0, 2_400) { if (shot.playing) feed.onSound(block, 1_600, 48_000) }
                val file = File(shots, "${shot.name}-${mode.name.lowercase()}.png")
                file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                assertTrue(file.length() > 10_000)
            } finally {
                scene.close()
            }
        }
    }
}
