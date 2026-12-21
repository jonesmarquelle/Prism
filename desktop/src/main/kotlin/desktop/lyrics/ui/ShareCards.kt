package desktop.lyrics.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.prism.music.ui.player.LyricCardGround
import com.prism.music.ui.player.LyricCardShape
import desktop.replay.ui.SharePicture
import desktop.ui.theme.PrismDesktopFonts

/**
 * The phone's share cards on a computer (B33): a few lyric lines as a picture (the phone's LyricShareCard.kt, L4) and
 * a song's story card (its ShareSheet.kt card). The drawing is the phone's, in the same proportions; the picture is
 * then saved where the listener picks or copied (Replay's [SharePicture]), since a computer has no share sheet.
 * Nothing is uploaded.
 */
object ShareCards {
    /** The lyric card is drawn at half its pixels in dp, at twice the density: 1080 × 1920 (Story) or 1080 × 1080. */
    const val LYRIC_SCALE = 2f

    /** The song card: the phone's 212 dp wide preview, recorded 1080 px wide (9:16), so every size matches. */
    const val SONG_WIDTH_DP = 212
    const val SONG_HEIGHT_DP = 377
    const val SONG_SCALE = 1080f / SONG_WIDTH_DP

    /** A cover's bytes as a picture, or null when they aren't one. */
    fun decode(bytes: ByteArray?): ImageBitmap? = bytes?.let {
        runCatching { org.jetbrains.skia.Image.makeFromEncoded(it).use { img -> img.toComposeImageBitmap() } }.getOrNull()
    }

    /** [lines] of [title] by [artist] on a card of [shape] and [ground], as PNG bytes (1080 px wide). */
    fun lyricPng(lines: List<String>, title: String, artist: String, cover: ImageBitmap?, shape: LyricCardShape, ground: LyricCardGround): ByteArray =
        SharePicture.render((shape.width / LYRIC_SCALE).toInt(), (shape.height / LYRIC_SCALE).toInt(), LYRIC_SCALE) {
            LyricCard(lines, title, artist, cover, shape, ground)
        }

    /** A song's story card as PNG bytes, 1080 × 1920. */
    fun songPng(card: SongCard, cover: ImageBitmap?): ByteArray =
        SharePicture.render(SONG_WIDTH_DP, SONG_HEIGHT_DP, SONG_SCALE) { SongStoryCard(card, cover) }

    /** A strong color of the cover (the most saturated of a 12 × 12 sample), or Prism's violet with no cover (the phone's). */
    fun coverColor(cover: ImageBitmap?): Int {
        if (cover == null || cover.width <= 0 || cover.height <= 0) return VIOLET
        val map = cover.toPixelMap()
        var best = 0
        var bestScore = -1f
        val hsv = FloatArray(3)
        for (x in 0 until 12) for (y in 0 until 12) {
            val c = map[(x * cover.width / 12).coerceAtMost(cover.width - 1), (y * cover.height / 12).coerceAtMost(cover.height - 1)].toArgb()
            java.awt.Color.RGBtoHSB((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF, hsv)
            val score = hsv[1] * minOf(hsv[2], 0.9f) + 0.02f * hsv[2]
            if (score > bestScore) { bestScore = score; best = c }
        }
        return best or 0xFF000000.toInt()
    }

    /** [color] darkened until white words on it read (relative luminance at most 0.18, about 4.5:1), the phone's rule. */
    fun readable(color: Int): Int {
        val hsv = FloatArray(3)
        java.awt.Color.RGBtoHSB((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF, hsv)
        var c = color
        while (Color(c).luminance() > 0.18f && hsv[2] > 0.05f) {
            hsv[2] *= 0.9f
            c = java.awt.Color.HSBtoRGB(hsv[0], hsv[1], hsv[2])
        }
        return c or 0xFF000000.toInt()
    }

    private fun shade(color: Int, v: Float): Int {
        val hsv = FloatArray(3)
        java.awt.Color.RGBtoHSB((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF, hsv)
        return java.awt.Color.HSBtoRGB(hsv[0], minOf(1f, hsv[1] * 1.05f), (hsv[2] * v).coerceIn(0.12f, 0.8f))
    }

    /** The card's two colors, top and bottom, from the cover: dark enough for white words whatever the cover. */
    fun groundColors(cover: ImageBitmap?): Pair<Color, Color> {
        val base = coverColor(cover)
        return Color(readable(shade(base, 0.62f))) to Color(readable(shade(base, 0.22f)))
    }

    /**
     * The biggest size (from [startSp] down in 1 sp steps, never under [minSp]) at which [lines], each wrapped to
     * [widthPx], fit [roomPx] with [gapPx] between them: the phone's fitting, in the card's own units.
     */
    fun fitSize(measure: (String, Float) -> Int, lines: List<String>, roomPx: Int, gapPx: Int, startSp: Float, minSp: Float): Float {
        var size = startSp
        while (true) {
            val total = lines.sumOf { measure(it, size) } + gapPx * (lines.size - 1).coerceAtLeast(0)
            if (total <= roomPx || size <= minSp) return size
            size -= 1f
        }
    }

    private const val VIOLET = 0xFF6C4BD8.toInt()
}

/**
 * The lyric card, as the phone draws it (in dp at half the phone's pixels): the lines as big as fit between the top
 * margin and the song's footer, the cover and the song at the foot, on the cover's colors or the cover blurred. Always
 * in Outfit, Prism's own typeface, never the optional dyslexia-friendly one.
 */
@Composable
fun LyricCard(lines: List<String>, title: String, artist: String, cover: ImageBitmap?, shape: LyricCardShape, ground: LyricCardGround) {
    val story = shape == LyricCardShape.STORY
    val font = PrismDesktopFonts.outfit
    val measurer = rememberTextMeasurer()
    Box(Modifier.fillMaxSize()) {
        // The ground.
        if (ground == LyricCardGround.BLUR && cover != null) {
            Image(cover, null, Modifier.fillMaxSize().blur(36.dp), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 150f / 255f)))
        } else {
            val (top, bottom) = ShareCards.groundColors(cover)
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Brush.linearGradient(listOf(top, bottom), start = Offset.Zero, end = Offset(size.width * 0.35f, size.height)))
            }
        }
        // The lines (the phone's px halved: margin 96 → 48, footer 190 → 95, Story's top 280 → 140, gap 34 → 17).
        Canvas(Modifier.fillMaxSize()) {
            val margin = 48.dp.toPx()
            val textW = (size.width - 2 * margin).toInt().coerceAtLeast(1)
            val footerH = 95.dp.toPx()
            val top = if (story) 140.dp.toPx() else margin
            val bottom = size.height - margin - footerH - 20.dp.toPx()
            val room = (bottom - top).toInt()
            val gap = 17.dp.toPx().toInt()
            fun style(sp: Float) = TextStyle(color = Color.White, fontSize = sp.sp, fontFamily = font, fontWeight = FontWeight.Bold, lineHeight = (sp * 1.08f * 1.2f).sp, textDirection = TextDirection.Content)
            fun layout(text: String, sp: Float): TextLayoutResult = measurer.measure(text, style(sp), constraints = Constraints(minWidth = textW, maxWidth = textW))
            val sp = ShareCards.fitSize({ t, s -> layout(t, s).size.height }, lines, room, gap, if (story) 42f else 34f, 15f)
            val layouts = lines.map { layout(it, sp) }
            val total = layouts.sumOf { it.size.height } + gap * (layouts.size - 1).coerceAtLeast(0)
            var y = top + ((room - total) / 2).coerceAtLeast(0)
            for (l in layouts) {
                // Past the room (one very long line at the smallest size), the rest is cut, not drawn over the footer.
                clipRect(margin, y, margin + textW, maxOf(y, bottom)) { drawText(l, topLeft = Offset(margin, y)) }
                y += l.size.height + gap
            }
        }
        // The footer: the cover (rounded) and the song.
        LyricFooter(title, artist, cover, measurer, font)
    }
}

@Composable
private fun LyricFooter(title: String, artist: String, cover: ImageBitmap?, measurer: TextMeasurer, font: androidx.compose.ui.text.font.FontFamily) {
    Canvas(Modifier.fillMaxSize()) {
        val margin = 48.dp.toPx()
        val footerH = 95.dp.toPx()
        val width = size.width - 2 * margin
        val top = size.height - margin - footerH
        val art = 75.dp.toPx()
        val artTop = top + (footerH - art) / 2f
        val rtl = isRtl(title)
        val artLeft = if (rtl) margin + width - art else margin
        val corner = 11.dp.toPx()
        val clip = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(artLeft, artTop, artLeft + art, artTop + art, corner, corner))
        }
        clipPath(clip) {
            if (cover != null) drawImage(
                cover, srcOffset = androidx.compose.ui.unit.IntOffset.Zero, srcSize = androidx.compose.ui.unit.IntSize(cover.width, cover.height),
                dstOffset = androidx.compose.ui.unit.IntOffset(artLeft.toInt(), artTop.toInt()), dstSize = androidx.compose.ui.unit.IntSize(art.toInt(), art.toInt()),
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
            ) else drawRect(Color.White.copy(alpha = 60f / 255f), Offset(artLeft, artTop), Size(art, art))
        }
        val textLeft = if (rtl) margin else artLeft + art + 16.dp.toPx()
        val textW = (width - art - 16.dp.toPx()).toInt().coerceAtLeast(1)
        val t = measurer.measure(title, TextStyle(color = Color.White, fontSize = 23.sp, fontFamily = font, fontWeight = FontWeight.Bold, textDirection = TextDirection.Content),
            overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(minWidth = textW, maxWidth = textW))
        val a = measurer.measure(artist, TextStyle(color = Color.White.copy(alpha = 190f / 255f), fontSize = 18.sp, fontFamily = font, textDirection = TextDirection.Content),
            overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(minWidth = textW, maxWidth = textW))
        val gap = 5.dp.toPx()
        var y = artTop + (art - (t.size.height + gap + a.size.height)) / 2f
        drawText(t, topLeft = Offset(textLeft, y))
        y += t.size.height + gap
        drawText(a, topLeft = Offset(textLeft, y))
    }
}

/** Whether [text] starts in a right-to-left script (its first strong letter), as the phone's text direction picks. */
internal fun isRtl(text: String): Boolean {
    for (ch in text) {
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
        }
    }
    return false
}

/** What a song's story card shows: its kind ("Song"), title and artist, its cover, and where to listen. */
data class SongCard(val kind: String, val title: String, val subtitle: String, val footer: String, val round: Boolean = false)

/**
 * The phone's story card (ShareSheet.kt): the cover on its own frost, what it is, its title and artist, and where to
 * listen, light on dark. [cover] is drawn as given (the caller fetches it first: an off-screen picture can't wait).
 */
@Composable
fun SongStoryCard(card: SongCard, cover: ImageBitmap?) {
    val font = PrismDesktopFonts.outfit
    MaterialTheme(colorScheme = darkColorScheme()) {
        val settle = Color(ShareCards.readable(ShareCards.coverColor(cover)))
        Box(Modifier.fillMaxSize().background(if (cover != null) settle else Color(0xFF16161C))) {
            if (cover != null) Image(
                cover, null, Modifier.fillMaxSize().blur(28.dp), contentScale = ContentScale.Crop,
                colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.4f) }),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.18f), 0.55f to Color.Black.copy(alpha = 0.32f), 1f to Color.Black.copy(alpha = 0.66f))))
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.weight(1f))
                val shape = if (card.round) CircleShape else RoundedCornerShape(10.dp)
                Box(Modifier.fillMaxWidth(0.72f).aspectRatio(1f).shadow(16.dp, shape).clip(shape).background(Color.White.copy(alpha = 0.08f))) {
                    if (cover != null) Image(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Spacer(Modifier.height(16.dp))
                Text(card.kind.uppercase(), color = Color.White.copy(alpha = 0.7f),
                    style = TextStyle(fontFamily = font, letterSpacing = 0.18.em, fontWeight = FontWeight.Bold, fontSize = 8.sp))
                Spacer(Modifier.height(3.dp))
                Text(card.title, color = Color.White, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontFamily = font, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, lineHeight = 20.sp))
                if (card.subtitle.isNotBlank()) Text(card.subtitle, color = Color.White.copy(alpha = 0.78f), textAlign = TextAlign.Center, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = TextStyle(fontFamily = font, fontSize = 11.sp))
                Spacer(Modifier.weight(1f))
                Text(card.footer, color = Color.White.copy(alpha = 0.7f), style = TextStyle(fontFamily = font, fontSize = 8.sp))
                Spacer(Modifier.height(2.dp))
                Text("PRISM", color = Color.White, style = TextStyle(fontFamily = font, letterSpacing = 0.4.em, fontWeight = FontWeight.Black, fontSize = 9.sp))
            }
        }
    }
}
