package desktop.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.player.LyricCardGround
import com.prism.music.ui.player.LyricCardShape
import com.prism.music.ui.player.LyricShare
import com.prism.music.ui.player.LyricShareBar
import desktop.lyrics.ui.LrclibShareContent
import desktop.lyrics.ui.LyricsSyncEditor
import desktop.lyrics.ui.ShareCards
import desktop.lyrics.ui.SongShareDialog
import desktop.lyrics.ui.SongShareTags
import desktop.lyrics.ui.SyncPlayer
import desktop.lyrics.ui.songCardOf
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

/**
 * The share cards (B33): the lyric card in both shapes and grounds and the song's story card, drawn as PNG at the
 * phone's sizes, their colors' rules, and the buttons that save or copy them (through fakes: no dialog, no clipboard).
 * Pictures of the cards and the sync editor go to `desktop/build/shots/lyric-tools/` for judging by eye. Made-up lines.
 */
@OptIn(ExperimentalTestApi::class)
class ShareCardsTest {
    @get:Rule val rule = createComposeRule()
    private val dir = File("build/shots/lyric-tools").apply { mkdirs() }

    /** A made-up cover: a warm orange square with a teal band, as PNG bytes. */
    private fun coverBytes(): ByteArray {
        val img = BufferedImage(120, 120, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 120) for (y in 0 until 120) img.setRGB(x, y, if (y in 40..70) 0x1C8C8C else 0xE8772E)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private val cover: ImageBitmap get() = ShareCards.decode(coverBytes())!!
    private val lines = listOf("A made-up line that sings about the night", "and another one, made up to fill the card", "a third, short")

    private fun size(png: ByteArray): Pair<Int, Int> = ImageIO.read(ByteArrayInputStream(png)).let { it.width to it.height }

    @Test fun lyricCardsAreThePhonesSizes() {
        for (shape in LyricCardShape.entries) for (ground in LyricCardGround.entries) {
            val png = ShareCards.lyricPng(lines, "Made-up Song", "Made-up Artist", cover, shape, ground)
            assertEquals(shape.width to shape.height, size(png))
            File(dir, "lyric-${shape.name.lowercase()}-${ground.name.lowercase()}.png").writeBytes(png)
        }
        // No cover: Prism's violet, still a full card; a right-to-left title, and one long line cut rather than spilling.
        val bare = ShareCards.lyricPng(listOf("ש".repeat(3) + " a made-up line"), "שיר", "Made-up Artist", null, LyricCardShape.SQUARE, LyricCardGround.BLUR)
        assertEquals(1080 to 1080, size(bare))
        File(dir, "lyric-square-no-cover.png").writeBytes(bare)
        val long = ShareCards.lyricPng(List(5) { "made up words ".repeat(14) }, "Made-up Song", "Made-up Artist", cover, LyricCardShape.SQUARE, LyricCardGround.COLORS)
        assertEquals(1080 to 1080, size(long))
        File(dir, "lyric-square-long.png").writeBytes(long)
    }

    @Test fun songCardIsAStoryPicture() {
        val song = Song("v1", "Made-up Song", listOf(ArtistRef("Made-up Artist")), durationSec = 200)
        val png = ShareCards.songPng(songCardOf(song, youtubeLinks = false), cover)
        assertEquals(1080 to 1920, size(png))
        File(dir, "song-card.png").writeBytes(png)
        assertEquals("Listen on YouTube", songCardOf(song, youtubeLinks = true).footer)
        assertEquals("Video", songCardOf(song.copy(isVideo = true), false).kind)
    }

    @Test fun groundColorsAlwaysCarryWhiteWords() {
        assertEquals(0xFF6C4BD8.toInt(), ShareCards.coverColor(null))
        // The cover's strongest color is picked (the orange, not a gray).
        val c = ShareCards.coverColor(cover)
        assertEquals(0xE8, (c shr 16) and 0xFF)
        for (base in listOf(0xFFFFFFFF.toInt(), 0xFFFFEE00.toInt(), 0xFF00FF66.toInt(), 0xFF101010.toInt())) {
            assertTrue(Color(ShareCards.readable(base)).luminance() <= 0.18f)
        }
        val (top, bottom) = ShareCards.groundColors(cover)
        assertTrue(top.luminance() <= 0.18f && bottom.luminance() <= 0.18f)
    }

    @Test fun linesShrinkUntilTheyFit() {
        // A made-up measure: each line is as tall as its size, twice over for a long one.
        val measure = { t: String, sp: Float -> (sp * if (t.length > 20) 2 else 1).toInt() }
        assertEquals(42f, ShareCards.fitSize(measure, listOf("short"), 100, 10, 42f, 15f))
        assertEquals(30f, ShareCards.fitSize(measure, listOf("a much longer made-up line", "short"), 100, 10, 42f, 15f))
        assertEquals(15f, ShareCards.fitSize(measure, List(5) { "a much longer made-up line" }, 100, 10, 42f, 15f))
    }

    @Test fun theLyricBarsButtonsPickWhatShareDoes() {
        var shares = 0
        var cancelled = false
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings()) {
                LyricShareBar(2, LyricCardShape.STORY, {}, LyricCardGround.COLORS, {}, onShare = { shares++ }, onCancel = { cancelled = true })
            }
        }
        rule.onNodeWithTag("lyric_pick_copy_picture").performClick()
        assertEquals(LyricShare.Action.COPY_PICTURE, LyricShare.action)
        rule.onNodeWithTag("lyric_pick_copy").performClick()
        assertEquals(LyricShare.Action.COPY_TEXT, LyricShare.action)
        rule.onNodeWithTag("lyric_pick_save").performClick()
        assertEquals(LyricShare.Action.SAVE, LyricShare.action)
        assertEquals(3, shares)
        rule.onNodeWithTag("lyric_pick_cancel").performClick()
        assertTrue(cancelled)
        assertEquals(listOf("one made-up", "two made-up"), LyricShare.texts(listOf(LyricLine(0, " one made-up "), LyricLine(1, "x"), LyricLine(2, "two made-up")), listOf(2, 0)))
    }

    @Test fun theSongDialogSavesAndCopiesThePicture() {
        val song = Song("v1", "Made-up Song", listOf(ArtistRef("Made-up Artist")), thumbnail = "https://example.test/cover.jpg", durationSec = 200)
        val saved = ArrayList<Pair<ByteArray, String>>()
        val copied = ArrayList<ByteArray>()
        val links = ArrayList<String>()
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings()) {
                SongShareDialog(song, "https://music.youtube.com/watch?v=v1", false, cover = { coverBytes() }, onCopyLink = { links += it }, onDismiss = {},
                    save = { png, title -> saved += png to title; "Made-up Song.png" }, copy = { copied += it })
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(SongShareTags.SAVE).performClick()
        rule.onNodeWithTag(SongShareTags.DONE).assertExists()
        rule.onNodeWithTag(SongShareTags.COPY_PICTURE).performClick()
        rule.onNodeWithTag(SongShareTags.COPY_LINK).performClick()
        assertEquals(1, saved.size)
        assertEquals("Made-up Song - Made-up Artist", saved[0].second)
        assertEquals(1080 to 1920, size(saved[0].first))
        assertEquals(1080 to 1920, size(copied.single()))
        assertEquals(listOf("https://music.youtube.com/watch?v=v1"), links)
    }

    @Test fun lyricShareRethrowsCancellationDuringCoverFetch() {
        val prevCover = com.prism.music.ui.player.LyricShare.cover
        val prevAction = com.prism.music.ui.player.LyricShare.action
        try {
            com.prism.music.ui.player.LyricShare.action = com.prism.music.ui.player.LyricShare.Action.COPY_PICTURE
            com.prism.music.ui.player.LyricShare.cover = { throw kotlinx.coroutines.CancellationException("closed") }
            var cancelled = false
            try {
                kotlinx.coroutines.runBlocking {
                    com.prism.music.ui.player.LyricShare.share(
                        android.content.Context(), listOf("A made-up line"), "Made-up Song", "Made-up Artist",
                        "https://example.invalid/cover.png", LyricCardShape.STORY, LyricCardGround.COLORS, "Share",
                    )
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                cancelled = true
            }
            org.junit.Assert.assertTrue("CancellationException during cover fetch must propagate", cancelled)
        } finally {
            com.prism.music.ui.player.LyricShare.cover = prevCover
            com.prism.music.ui.player.LyricShare.action = prevAction
        }
    }

    /** The sync editor and the LRCLIB screen, light and dark, as pictures. */
    @Test fun pictures() {
        val song = Song("s", "Made-up Song", listOf(ArtistRef("Made-up Artist")), durationSec = 200)
        val src = listOf("A made-up opening line", "Then a made-up middle", "[Chorus]", "A made-up chorus to sing along", "And a made-up ending").map { LyricLine(-1, it) }
        val player = SyncPlayer({ "s" }, { true }, { 9_300L }, { 200_000L }, {}, {})
        for (dark in listOf(false, true)) {
            val mode = if (dark) "dark" else "light"
            shot("sync-editor-$mode", dark) {
                LyricsSyncEditor(song, src, player, { true }, null, {}, startOnAdjust = false)
            }
            shot("lrclib-$mode", dark, width = 620, height = 720) {
                LrclibShareContent(LrclibPayload.from(song, "[00:01.00]A made-up opening line\n[00:04.20]Then a made-up middle"), justSaved = true, onPublish = { _, _ -> error("not in a picture") }, onClose = {})
            }
        }
        assertNotNull(File(dir, "sync-editor-dark.png").takeIf { it.length() > 0 })
    }

    private fun shot(name: String, dark: Boolean, width: Int = 780, height: Int = 820, content: @Composable () -> Unit) {
        val s = AppSettings().copy(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
        val scene = ImageComposeScene(width, height, Density(1f)) {
            PrismDesktopTheme(settings = s, systemDark = dark) { Box(Modifier.fillMaxSize().background(PrismDesktopTheme.colors.material.background)) { content() } }
        }
        try {
            var t = 0L
            repeat(10) { scene.render(t).close(); t += 50_000_000L }
            scene.render(t).use { img ->
                img.encodeToData(EncodedImageFormat.PNG)!!.use { data ->
                    File(dir, "$name.png").writeBytes(data.bytes)
                }
            }
        } finally {
            scene.close()
        }
    }
}
