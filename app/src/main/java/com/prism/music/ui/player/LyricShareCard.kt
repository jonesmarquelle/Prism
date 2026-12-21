package com.prism.music.ui.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.data.lyrics.LyricLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The two shapes of a shared lyric card (L4): a Story, or a square. */
enum class LyricCardShape(val width: Int, val height: Int) { STORY(1080, 1920), SQUARE(1080, 1080) }

/** What the card sits on: colors taken from the cover, or the cover itself, blurred. */
enum class LyricCardGround { COLORS, BLUR }

/**
 * Sharing a few lyric lines as a picture (L4, #744, #584). Everything happens on the phone: the card is drawn into a
 * bitmap only when Share is tapped, written to the app's cache, handed to Android's share sheet through the existing
 * `.share` FileProvider, and the bitmap is freed right after. Nothing is uploaded.
 */
object LyricShare {
    /** The most lines one card carries. */
    const val MAX_LINES = 5

    /**
     * [picked] with [index] added (kept in song order), or taken out when it is already in. Null when it would be a
     * sixth line: the pick is refused and nothing changes.
     */
    fun toggle(picked: List<Int>, index: Int): List<Int>? = when {
        index in picked -> picked - index
        picked.size >= MAX_LINES -> null
        else -> (picked + index).sorted()
    }

    /** A line that can be picked: real words, not an instrumental gap, not a "[Chorus]" label in plain lyrics. */
    fun canPick(line: LyricLine, synced: Boolean): Boolean {
        if (line.isGap || line.text.isBlank()) return false
        if (!synced && line.text.trim().let { it.startsWith("[") && it.endsWith("]") }) return false
        return true
    }

    /** The words of the picked lines, in song order (line-synced, word-synced and plain lyrics all carry their text). */
    fun texts(lines: List<LyricLine>, picked: List<Int>): List<String> =
        picked.sorted().mapNotNull { lines.getOrNull(it)?.text?.trim()?.takeIf { t -> t.isNotEmpty() } }

    /** Prism's own typeface (Outfit), always: never the optional Dyslexia-friendly one, whatever the app is set to. */
    fun typeface(context: Context, weight: Int): Typeface {
        val base = ResourcesCompat.getFont(context, R.font.outfit) ?: Typeface.DEFAULT
        return if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, weight, false) else Typeface.create(base, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun paint(context: Context, sizePx: Float, weight: Int, alpha: Int = 255) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(alpha, 255, 255, 255)
        textSize = sizePx
        typeface = typeface(context, weight)
    }

    /** One line, wrapped to [widthPx]; a right-to-left line is laid out from the right. */
    internal fun layoutOf(text: String, paint: TextPaint, widthPx: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setLineSpacing(0f, 1.08f)
            .setIncludePad(false)
            .build()

    /**
     * Draws the card. [cover] is only read (the caller frees it). The lines get the biggest size that fits the room
     * between the top margin and the song's footer.
     */
    fun render(context: Context, lines: List<String>, title: String, artist: String, cover: Bitmap?, shape: LyricCardShape, ground: LyricCardGround): Bitmap {
        val w = shape.width
        val h = shape.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        drawGround(canvas, cover, w, h, ground)

        val margin = 96
        val textW = w - 2 * margin
        val footerH = 190
        val top = if (shape == LyricCardShape.STORY) 280 else margin
        val bottom = h - margin - footerH - 40
        val room = bottom - top
        val gap = 34
        // The biggest size where every line (wrapped) fits the room.
        var size = if (shape == LyricCardShape.STORY) 84f else 68f
        var layouts: List<StaticLayout>
        while (true) {
            val p = paint(context, size, 700)
            layouts = lines.map { layoutOf(it, p, textW) }
            val total = layouts.sumOf { it.height } + gap * (layouts.size - 1)
            if (total <= room || size <= 30f) break
            size -= 2f
        }
        val total = layouts.sumOf { it.height } + gap * max(layouts.size - 1, 0)
        var y = top + max(0, (room - total) / 2).toFloat()
        for (l in layouts) {
            canvas.save()
            canvas.translate(margin.toFloat(), y)
            // Past the room (a very long single line at the smallest size) the rest is cut, not drawn over the footer.
            canvas.clipRect(0f, 0f, textW.toFloat(), max(0f, bottom - y))
            l.draw(canvas)
            canvas.restore()
            y += l.height + gap
        }
        drawFooter(context, canvas, cover, title, artist, margin, h - margin - footerH, textW, footerH)
        return out
    }

    private fun drawFooter(context: Context, canvas: Canvas, cover: Bitmap?, title: String, artist: String, left: Int, top: Int, width: Int, height: Int) {
        val art = 150
        val artTop = top + (height - art) / 2f
        val rtl = isRtl(title)
        val artLeft = if (rtl) left + width - art.toFloat() else left.toFloat()
        val box = RectF(artLeft, artTop, artLeft + art, artTop + art)
        val clip = Path().apply { addRoundRect(box, 22f, 22f, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        if (cover != null) canvas.drawBitmap(cover, null, box, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        else canvas.drawRect(box, Paint().apply { color = Color.argb(60, 255, 255, 255) })
        canvas.restore()
        val textLeft = if (rtl) left else (box.right + 32).roundToInt()
        val textW = width - art - 32
        val tp = paint(context, 46f, 700)
        val ap = paint(context, 36f, 400, 190)
        val tl = StaticLayout.Builder.obtain(title, 0, title.length, tp, textW).setMaxLines(1).setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setIncludePad(false).build()
        val al = StaticLayout.Builder.obtain(artist, 0, artist.length, ap, textW).setMaxLines(1).setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setIncludePad(false).build()
        val blockH = tl.height + 10 + al.height
        var ty = artTop + (art - blockH) / 2f
        for (l in listOf(tl, al)) {
            canvas.save(); canvas.translate(textLeft.toFloat(), ty); l.draw(canvas); canvas.restore()
            ty += l.height + 10
        }
    }

    private fun drawGround(canvas: Canvas, cover: Bitmap?, w: Int, h: Int, ground: LyricCardGround) {
        val base = coverColor(cover)
        if (ground == LyricCardGround.BLUR && cover != null) {
            // Cheap blur: a tiny copy stretched over the card (bilinear), then a dark scrim so the words always read.
            val tiny = Bitmap.createScaledBitmap(cover, 24, 24, true)
            canvas.drawBitmap(tiny, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            if (tiny !== cover) tiny.recycle()
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.argb(150, 0, 0, 0) })
        } else {
            // Dark enough for white words whatever the cover (a white or yellow one too).
            val top = readable(shade(base, 0.62f))
            val bottom = readable(shade(base, 0.22f))
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w * 0.35f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP) })
        }
    }

    /** A strong color of the cover (the most saturated of a small sample), or Prism's violet with no cover. */
    internal fun coverColor(cover: Bitmap?): Int {
        if (cover == null) return 0xFF6C4BD8.toInt()
        val s = Bitmap.createScaledBitmap(cover, 12, 12, true)
        var best = 0
        var bestScore = -1f
        val hsv = FloatArray(3)
        for (x in 0 until 12) for (y in 0 until 12) {
            val c = s.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            val score = hsv[1] * min(hsv[2], 0.9f) + 0.02f * hsv[2]
            if (score > bestScore) { bestScore = score; best = c }
        }
        if (s !== cover) s.recycle()
        return best or 0xFF000000.toInt()
    }

    /** [color] darkened until white text on it reads (relative luminance at most 0.18, about 4.5:1 with white). */
    internal fun readable(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        var c = color
        while (androidx.core.graphics.ColorUtils.calculateLuminance(c) > 0.18 && hsv[2] > 0.05f) {
            hsv[2] *= 0.9f
            c = Color.HSVToColor(hsv)
        }
        return c
    }

    private fun shade(color: Int, v: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = min(1f, hsv[1] * 1.05f)
        hsv[2] = (hsv[2] * v).coerceIn(0.12f, 0.8f)
        return Color.HSVToColor(hsv)
    }

    /**
     * Makes the picture and opens Android's share sheet. Runs the drawing off the main thread, frees the bitmaps when
     * done. Returns false when the picture couldn't be made.
     */
    suspend fun share(context: Context, lines: List<String>, title: String, artist: String, coverUrl: String?, shape: LyricCardShape, ground: LyricCardGround, chooserTitle: String): Boolean {
        val file = runCatching {
            withContext(Dispatchers.IO) {
                val cover = coverUrl?.let { runCatching { decodeSmall(context, it, 256) }.getOrNull() }
                val card = render(context, lines, title, artist, cover, shape, ground)
                try {
                    File(context.cacheDir, "share").apply { mkdirs() }.resolve("lyrics.png").also { f -> f.outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                } finally {
                    // The cover is the image loader's own (it may be in its memory cache): not ours to free.
                    card.recycle()
                }
            }
        }.getOrNull() ?: return false
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", file)
            val send = Intent(Intent.ACTION_SEND).setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(null, uri)
            val chooser = Intent.createChooser(send, chooserTitle)
            if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        }.isSuccess
    }
}

/** The bar at the bottom of the lyrics while lines are picked: how many, the card's shape and ground, Share. */
@Composable
internal fun LyricShareBar(
    count: Int,
    shape: LyricCardShape,
    onShape: (LyricCardShape) -> Unit,
    ground: LyricCardGround,
    onGround: (LyricCardGround) -> Unit,
    onShare: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val white = androidx.compose.ui.graphics.Color.White
    @Composable
    fun Pill(label: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, reachUp: Boolean = false) {
        val shape = RoundedCornerShape(50)
        if (!reachUp) {
            Text(
                label, color = white, style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                modifier = modifier.clip(shape).background(white.copy(alpha = if (on) 0.28f else 0.1f)).selectable(selected = on, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
            )
            return
        }
        // Row 1's 48 dp touch area reaches upward so Row 2 (10 dp below) doesn't clip 4 dp off its bottom (C47).
        val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        Box(
            modifier
                .layout { measurable, constraints ->
                    val drawnH = measurable.minIntrinsicHeight(constraints.maxWidth)
                    val drawnW = measurable.maxIntrinsicWidth(drawnH).coerceIn(constraints.minWidth, constraints.maxWidth)
                    val touch = 48.dp.roundToPx()
                    val touchW = maxOf(drawnW, touch).coerceAtMost(constraints.maxWidth)
                    val touchH = maxOf(drawnH, touch).coerceAtMost(constraints.maxHeight)
                    val placeable = measurable.measure(constraints.copy(minWidth = touchW, minHeight = touchH))
                    layout(drawnW, drawnH) { placeable.placeRelative((drawnW - placeable.width) / 2, drawnH - placeable.height) }
                }
                .selectable(selected = on, interactionSource = press, indication = null, onClick = onClick),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Text(
                label, color = white, style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(shape).background(white.copy(alpha = if (on) 0.28f else 0.1f))
                    .indication(press, androidx.compose.material3.ripple()).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
    Column(
        modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(20.dp)).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.82f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr(R.string.lyric_share_count, count, LyricShare.MAX_LINES), color = white, style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
            Text(tr(R.string.lyric_share_cancel), color = white.copy(alpha = 0.75f), style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onCancel).padding(horizontal = 10.dp, vertical = 6.dp))
        }
        Row(Modifier.testTag("lyricShareShapeRow"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(tr(R.string.lyric_share_story), shape == LyricCardShape.STORY, { onShape(LyricCardShape.STORY) }, reachUp = true)
            Pill(tr(R.string.lyric_share_square), shape == LyricCardShape.SQUARE, { onShape(LyricCardShape.SQUARE) }, reachUp = true)
        }
        Row(Modifier.testTag("lyricShareGroundRow"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(tr(R.string.lyric_share_colors), ground == LyricCardGround.COLORS, { onGround(LyricCardGround.COLORS) })
            Pill(tr(R.string.lyric_share_blur), ground == LyricCardGround.BLUR, { onGround(LyricCardGround.BLUR) })
        }
        Text(tr(R.string.lyric_share_button), color = androidx.compose.ui.graphics.Color.Black, style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(white).clickable(onClick = onShare).padding(vertical = 12.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
