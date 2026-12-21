package desktop.ui.mini

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsAlign
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.ThemeMode
import desktop.player.PlayerState
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.player.PlayerTestKit
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Settings → Lyrics & Sing → "Floating lyrics" (off by default) gives the mini player window the line being sung, the
 * phone's current-lyric strip, as "The line on the player" sets it (lyrics_strip_align). Made-up lines only.
 */
class MiniPlayerLyricsTest {
    @get:Rule val rule = createComposeRule()

    private val images = PlayerTestKit.imageLoader()
    private val shots = File("build/shots/lyricslook").apply { mkdirs() }
    private val proofs = File("C:/Dev/Prism/.claude/desktop/proofs/lyricslook").takeIf { File("C:/Dev/Prism/.claude").isDirectory }?.apply { mkdirs() }

    /** The made-up lines, timed as a whole (the strip draws them as plain text). */
    private val lyrics = Lyrics(LyricsSource.LRCLIB, synced = true, lines = PlayerTestKit.lyrics.lines.map { it.copy(words = emptyList()) })
    private val loader = LyricsLoader { lyrics }
    private val state = PlayerState(queue = listOf(PlayerTestKit.songA), index = 0, playing = false, positionMs = 10_000, durationMs = 200_000L)

    @Composable
    private fun Mini(settings: AppSettings, shown: Boolean = true, onOpenPlayer: () -> Unit = {}) {
        CompositionLocalProvider(LocalDesktopImageLoader provides images) {
            PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                Box(Modifier.fillMaxSize().background(if (settings.themeMode == ThemeMode.DARK) Color(0xFF101014) else Color(0xFFF2F2F6))) {
                    MiniPlayerContent(
                        state = state, liked = false, onPrevious = {}, onTogglePlay = {}, onNext = {}, onToggleLike = {}, onClose = {},
                        modifier = Modifier.padding(10.dp), lyricsLoader = loader, positionNow = { 10_000 }, lyricsShown = shown, onOpenPlayer = onOpenPlayer,
                    )
                }
            }
        }
    }

    private fun floating(s: AppSettings, align: LyricsAlign = LyricsAlign.START) = s.copy(lyrics = s.lyrics.copy(floating = true, stripAlign = align))

    private fun draw(name: String, settings: AppSettings): IntArray {
        val scene = ImageComposeScene(360, 140, Density(1f)) { Mini(settings) }
        try {
            var t = 0L
            var last: org.jetbrains.skia.Image? = null
            while (t <= 1_200) { last?.close(); last = scene.render(t * 1_000_000L); Thread.sleep(3); t += 50 }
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
    fun theLineShowsOnlyWithFloatingLyricsOn() {
        var settings by androidx.compose.runtime.mutableStateOf(AppSettings().copy(themeMode = ThemeMode.DARK))
        var shown by androidx.compose.runtime.mutableStateOf(true)
        rule.setContent { Mini(settings, shown) }
        rule.waitForIdle()
        rule.onAllNodesWithTag("mini_lyric_line").assertCountEquals(0)
        settings = floating(settings)
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("mini_lyric_line", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        // 10 s in, the second made-up line is being sung.
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("currentLyricStrip", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(5_000) {
            rule.onAllNodes(androidx.compose.ui.test.hasText("We hum along to the slow tide"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        // A minimized window draws no line (and runs no lyric clock).
        shown = false
        rule.waitForIdle()
        rule.onAllNodesWithTag("mini_lyric_line", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun clickingTheLineOpensTheFullPlayer() {
        var opened = 0
        rule.setContent { Mini(floating(AppSettings().copy(themeMode = ThemeMode.DARK)), onOpenPlayer = { opened++ }) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("currentLyricStrip", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag("currentLyricStrip", useUnmergedTree = true)[0].performClick()
        rule.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun theLineFollowsFloatingLyricsAndTheStripsAlignment() {
        val dark = AppSettings().copy(themeMode = ThemeMode.DARK)
        val off = draw("mini-1-floating-off-dark", dark)
        val on = draw("mini-2-floating-on-dark", floating(dark))
        val centered = draw("mini-3-floating-centered-dark", floating(dark, LyricsAlign.CENTER))
        draw("mini-4-floating-on-light", floating(AppSettings().copy(themeMode = ThemeMode.LIGHT)))
        val a = off.indices.count { off[it] != on[it] }
        val b = on.indices.count { on[it] != centered[it] }
        assertTrue("the sung line appears ($a pixels)", a > 300)
        assertTrue("centered, it moves ($b pixels)", b > 300)
    }
}
