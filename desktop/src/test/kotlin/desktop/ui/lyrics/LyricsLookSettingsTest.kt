package desktop.ui.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsAhead
import com.prism.music.data.prefs.LyricsAlign
import com.prism.music.data.prefs.LyricsBackground
import com.prism.music.data.prefs.LyricsColor
import com.prism.music.data.prefs.LyricsExtraPlace
import com.prism.music.data.prefs.LyricsGapMark
import com.prism.music.data.prefs.LyricsPosition
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.LyricsStyle
import com.prism.music.data.prefs.LyricsWeight
import com.prism.music.data.prefs.RomanizeMode
import com.prism.music.data.prefs.ThemeMode
import desktop.player.PlayerState
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.player.PlayerTestKit
import desktop.ui.shared.SharedDrawing
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Settings → Lyrics & Sing reach the full player's lyrics on the desktop: each setting, changed on its own, changes the
 * drawn lyrics (the phone's renderer, shared, in the desktop's pane), with made-up lines only. Pictures of the looks,
 * light and dark, go to C:\Dev\Prism\.claude\desktop\proofs\lyricslook (and build/shots/lyricslook) for a person to judge.
 */
class LyricsLookSettingsTest {
    private val images = PlayerTestKit.imageLoader()
    private val dark = AppSettings().copy(themeMode = ThemeMode.DARK)
    private val shots = File("build/shots/lyricslook").apply { mkdirs() }
    private val proofs = File("C:/Dev/Prism/.claude/desktop/proofs/lyricslook").takeIf { File("C:/Dev/Prism/.claude").isDirectory }?.apply { mkdirs() }

    /** Made-up lines timed only as a whole (no words), for word by word. */
    private val lineTimed = Lyrics(
        source = LyricsSource.LRCLIB, synced = true,
        lines = PlayerTestKit.lyrics.lines.map { it.copy(words = emptyList()) },
    )

    /** Made-up lines in Cyrillic letters (no real lyrics), for romanizing. */
    private val cyrillic = Lyrics(
        source = LyricsSource.LRCLIB, synced = true,
        lines = listOf(
            LyricLine(5_000, "Тихо падает бумажный снег", 9_000),
            LyricLine(9_000, "Мы считаем окна до утра", 13_000),
            LyricLine(13_000, "Лампа помнит каждый шаг", 17_000),
        ),
    )

    /** A made-up song with an instrumental break being played now (5 to 11 s). */
    private val withGap = Lyrics(
        source = LyricsSource.LRCLIB, synced = true,
        lines = listOf(
            LyricLine(1_000, "Paper lanterns over the harbor", 5_000),
            LyricLine(5_000, "", 11_000, isGap = true),
            LyricLine(11_000, "We hum along to the slow tide", 15_000),
        ),
    )

    @Composable
    private fun Pane(settings: AppSettings, atMs: Long, lyrics: Lyrics) {
        val state = PlayerState(queue = listOf(PlayerTestKit.songA), index = 0, playing = false, positionMs = atMs, durationMs = 200_000L)
        CompositionLocalProvider(LocalDesktopImageLoader provides images) {
            PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                val ground = if (settings.themeMode == ThemeMode.DARK) Color(0xFF15131C) else Color(0xFF6E6A86)
                Box(Modifier.fillMaxSize().background(ground)) {
                    SharedDrawing(state, { atMs }, {}) {
                        FullPlayerLyricsPane(PlayerTestKit.songA, playing = false, lyricsLoader = { lyrics }, modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
    }

    private fun draw(name: String?, settings: AppSettings, atMs: Long = 7_500, lyrics: Lyrics = PlayerTestKit.lyrics): IntArray {
        val scene = ImageComposeScene(720, 560, Density(1f)) { Pane(settings, atMs, lyrics) }
        try {
            var t = 0L
            var last: Image? = null
            // Long enough for the lines to settle and the pictures behind them to load.
            while (t <= 1_400) {
                last?.close()
                last = scene.render(t * 1_000_000L)
                Thread.sleep(3)
                t += 50
            }
            val image = last!!
            if (name != null) {
                val png = image.encodeToData(EncodedImageFormat.PNG)!!.bytes
                File(shots, "$name.png").writeBytes(png)
                proofs?.let { File(it, "$name.png").writeBytes(png) }
            }
            val bmp = Bitmap.makeFromImage(image)
            val px = IntArray(image.width * image.height)
            for (y in 0 until image.height) for (x in 0 until image.width) px[y * image.width + x] = bmp.getColor(x, y)
            bmp.close()
            image.close()
            return px
        } finally {
            scene.close()
        }
    }

    private fun changed(a: IntArray, b: IntArray): Int = a.indices.count { a[it] != b[it] }

    /** [setting] changes the drawn lyrics against [base] by more than [atLeast] pixels. */
    private fun assertChanges(setting: String, base: AppSettings, changed: AppSettings, atMs: Long = 7_500, lyrics: Lyrics = PlayerTestKit.lyrics, atLeast: Int = 400) {
        val before = draw(null, base, atMs, lyrics)
        val after = draw("lyrics-$setting", changed, atMs, lyrics)
        val n = changed(before, after)
        assertTrue("$setting changes the lyrics ($n pixels changed)", n > atLeast)
    }

    private fun AppSettings.look(f: (com.prism.music.data.prefs.LyricsLookPrefs) -> com.prism.music.data.prefs.LyricsLookPrefs) = copy(lyricsLook = f(lyricsLook))

    @Test fun alignment() = assertChanges("align", dark, dark.copy(lyrics = dark.lyrics.copy(align = LyricsAlign.CENTER)))
    @Test fun style() = assertChanges("style", dark, dark.look { it.copy(style = LyricsStyle.KARAOKE) })
    @Test fun sungColor() = assertChanges("sung-color", dark, dark.look { it.copy(sungColor = LyricsColor.CUSTOM, sungCustom = 0xFFFF3030.toInt()) })
    @Test fun otherColor() = assertChanges("other-color", dark, dark.look { it.copy(otherColor = LyricsColor.CUSTOM, otherCustom = 0xFF30C0FF.toInt()) })
    @Test fun weight() = assertChanges("weight", dark, dark.look { it.copy(weight = LyricsWeight.BOLD) })
    @Test fun linesAhead() = assertChanges("ahead", dark, dark.look { it.copy(ahead = LyricsAhead.ONE) })
    @Test fun sungLinePosition() = assertChanges("position", dark, dark.look { it.copy(position = LyricsPosition.MIDDLE) })
    @Test fun boldLines() = assertChanges("bold-lines", dark, dark.look { it.copy(boldLines = true) })

    @Test fun wordByWord() = assertChanges("word-by-word", dark, dark.look { it.copy(wordByWord = true) }, lyrics = lineTimed)

    @Test fun gapMark() = assertChanges("gap-mark", dark, dark.look { it.copy(gapMark = LyricsGapMark.NOTE) }, atMs = 7_000, lyrics = withGap, atLeast = 40)

    @Test fun romanize() {
        val off = dark.copy(romanize = RomanizeMode.OFF)
        assertChanges("romanize-under", off, dark.copy(romanize = RomanizeMode.UNDER), lyrics = cyrillic)
        assertChanges("romanize-instead", off, dark.copy(romanize = RomanizeMode.INSTEAD), lyrics = cyrillic)
    }

    @Test fun extraColorAndPlace() {
        val under = dark.copy(romanize = RomanizeMode.UNDER)
        assertChanges("extra-color", under, under.look { it.copy(extraColor = LyricsColor.CUSTOM, otherCustom = 0xFFFFB020.toInt()) }, lyrics = cyrillic)
        assertChanges("extra-place", under, under.look { it.copy(extraPlace = LyricsExtraPlace.ABOVE) }, lyrics = cyrillic)
    }

    @Test fun backgroundAndItsTwoColors() {
        val color = dark.look { it.copy(background = LyricsBackground.COLOR) }
        // "Your colors" draws a ground of its own behind the lines (the player's own was all there was before).
        assertChanges("background-color", dark, color, atLeast = 50_000)
        assertChanges("bg-color", color, color.look { it.copy(bgColor = 0xFF0B6E4F.toInt()) }, atLeast = 50_000)
        assertChanges("bg-color2", color, color.look { it.copy(bgColor2 = 0xFFB0306A.toInt()) }, atLeast = 20_000)
    }

    @Test fun boldCardDrawsItsCard() = assertChanges("card", dark, dark.look { it.copy(style = LyricsStyle.CARD) }, atLeast = 50_000)

    @Test fun timingOffsetMovesTheSungLine() {
        // 7.5 s in, the first line is sung; 4 s ahead, the second one is.
        assertChanges("offset", dark, dark.copy(behavior = dark.behavior.copy(lyricsOffsetMs = 4_000)))
    }

    @Test fun sourceButton() = assertChanges("source-button", dark, dark.copy(lyrics = dark.lyrics.copy(sourceButton = true)), atLeast = 200)

    /** Pictures only (judged by eye): a few looks together, light and dark. */
    @Test fun proofPictures() {
        val light = AppSettings().copy(themeMode = ThemeMode.LIGHT)
        draw("look-1-default-dark", dark)
        draw("look-2-default-light", light)
        draw("look-3-karaoke-centered-your-colors-dark", dark.copy(lyrics = dark.lyrics.copy(align = LyricsAlign.CENTER, sourceButton = true)).look {
            it.copy(style = LyricsStyle.KARAOKE, background = LyricsBackground.COLOR, bgColor = 0xFF1B3A6B.toInt(), bgColor2 = 0xFF5A1B4E.toInt())
        })
        draw("look-4-bold-card-light", light.look { it.copy(style = LyricsStyle.CARD) })
        draw("look-5-romanized-above-light", light.copy(romanize = RomanizeMode.UNDER).look { it.copy(extraPlace = LyricsExtraPlace.ABOVE, extraColor = LyricsColor.SPECTRUM) }, lyrics = cyrillic)
        draw("look-6-plain-dark-middle-bold-dark", dark.look { it.copy(background = LyricsBackground.DARK, position = LyricsPosition.MIDDLE, weight = LyricsWeight.BOLD) })
    }
}
