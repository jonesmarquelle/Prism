package com.prism.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.tr

// Desktop stand-ins for the few pieces of the phone's player files that the shared lyrics and player backgrounds reach
// (PlayerLyrics.kt, LyricStyles.kt) but that live in files the desktop doesn't share (PlayerControls.kt, CanvasPlayer.kt,
// LyricShareCard.kt). [scrubberFill] is the phone's own; the rest are the desktop's versions. For `:core-ui`: move
// scrubberFill out of PlayerControls.kt (it's plain Compose) and LyricShare's pick rules out of LyricShareCard.kt.

/**
 * The progress bar's played part in [color] (Settings → Player, 1.7.4); null keeps the split light. The phone's
 * PlayerControls.kt `scrubberFill`, unchanged.
 */
@Composable
fun scrubberFill(color: com.prism.music.data.prefs.ScrubberColor, cover: String?): Brush? = when (color) {
    com.prism.music.data.prefs.ScrubberColor.SPECTRUM -> null
    com.prism.music.data.prefs.ScrubberColor.WHITE -> androidx.compose.ui.graphics.SolidColor(Color.White.copy(alpha = 0.92f))
    com.prism.music.data.prefs.ScrubberColor.ACCENT -> androidx.compose.ui.graphics.SolidColor(onDark(MaterialTheme.colorScheme.primary))
    com.prism.music.data.prefs.ScrubberColor.COVER -> {
        val palette = com.prism.music.ui.components.rememberArtPalette(cover)
        androidx.compose.ui.graphics.SolidColor(onDark(palette?.vibrant ?: MaterialTheme.colorScheme.primary))
    }
}

/** [c] lightened until it reads on the player's dark background (the phone's own). */
private fun onDark(c: Color): Color {
    var out = c.copy(alpha = 1f)
    var n = 0
    while (out.luminance() < 0.28f && n++ < 6) out = androidx.compose.ui.graphics.lerp(out, Color.White, 0.18f)
    return out
}

/** A picture that couldn't be had: not the last song's for the whole of this one (the phone's NowPlaying.kt rule). */
internal fun <T> lastPictureWhile(last: T?, newFailed: Boolean): T? = if (newFailed) null else last

/** The in-app tests' window on the line a canvas shows (CanvasPlayer.kt); read by nothing on the desktop. */
internal object CanvasStats {
    @Volatile var lyricLine: String? = null
}

/**
 * The phone's canvas player, for the shared drawing that shows one (the lyrics' "Canvas" background): the desktop's
 * loop (desktop.canvas.CanvasLoop, FFmpeg through desktop.video) in the box it is given.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun CanvasPlayer(
    canvas: CanvasArtwork,
    saved: Boolean,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    bottomFade: Float = 0f,
    presentationAlpha: () -> Float = { 1f },
    onCoverChanged: (Float) -> Unit = {},
    hold: Boolean = false,
) = desktop.canvas.CanvasLoop(canvas, isPlaying, modifier, hold = hold)

/** The two shapes of a shared lyric card (L4): a Story, or a square. */
enum class LyricCardShape(val width: Int, val height: Int) { STORY(1080, 1920), SQUARE(1080, 1080) }

/** What the card sits on: colors taken from the cover, or the cover itself, blurred. */
enum class LyricCardGround { COLORS, BLUR }

/**
 * Picking lyric lines (hold a line, as on the phone: a long press with the mouse) and sharing them (B33). The phone's
 * pick rules, unchanged; the phone hands its card to Android's share sheet, the desktop draws the same card
 * (desktop.lyrics.ui.LyricCard) and saves it where the listener picks or copies it, or copies the lines as text. Which of
 * the three is [Action], set by the bar's button just before the shared lyrics page calls [share].
 */
object LyricShare {
    const val MAX_LINES = 5

    enum class Action { SAVE, COPY_PICTURE, COPY_TEXT }

    /** What the bar's last button asked for (read by [share], on the UI thread right after). */
    @Volatile var action: Action = Action.SAVE

    /** A cover's bytes for the card (desktop.app.Main sets it to Prism's connection; null: the card goes without). */
    @Volatile var cover: suspend (String) -> ByteArray? = { null }

    /** The last thing done ("Saved: …", "Picture copied"), shown under the lyrics for a moment (desktop.ui.lyrics). */
    val done = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    fun toggle(picked: List<Int>, index: Int): List<Int>? = when {
        index in picked -> picked - index
        picked.size >= MAX_LINES -> null
        else -> (picked + index).sorted()
    }

    fun canPick(line: LyricLine, synced: Boolean): Boolean {
        if (line.isGap || line.text.isBlank()) return false
        if (!synced && line.text.trim().let { it.startsWith("[") && it.endsWith("]") }) return false
        return true
    }

    /** The words of the picked lines, in song order (the phone's). */
    fun texts(lines: List<LyricLine>, picked: List<Int>): List<String> =
        picked.sorted().mapNotNull { lines.getOrNull(it)?.text?.trim()?.takeIf { t -> t.isNotEmpty() } }

    /**
     * Does [action] with [texts]: the card saved (Windows' save dialog) or copied, or the lines copied as text. True when
     * done (the picks are let go); a save dialog closed without saving keeps the picks (the coroutine just ends).
     */
    @Suppress("UNUSED_PARAMETER", "LongParameterList")
    suspend fun share(
        context: android.content.Context, texts: List<String>, title: String, artist: String, art: String?,
        shape: LyricCardShape, ground: LyricCardGround, chooser: String,
    ): Boolean {
        val asked = action
        if (asked == Action.COPY_TEXT) return runCatching {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(texts.joinToString("\n")), null)
            done.value = tr(R.string.d_lyric_lines_copied)
        }.isSuccess
        val bytes = art?.let {
            runCatching { cover(it) }.onFailure { e -> if (e is kotlinx.coroutines.CancellationException) throw e }.getOrNull()
        }
        val png = runCatching { desktop.lyrics.ui.ShareCards.lyricPng(texts, title, artist, desktop.lyrics.ui.ShareCards.decode(bytes), shape, ground) }.getOrNull()
            ?: run { done.value = tr(R.string.d_share_failed); return false }
        return runCatching {
            if (asked == Action.SAVE) {
                val file = desktop.replay.ui.SharePicture.saveAs(png, listOf(title, artist).filter { it.isNotBlank() }.joinToString(" - "))
                    ?: throw kotlinx.coroutines.CancellationException("not saved")
                done.value = tr(R.string.d_share_saved, file.name)
            } else {
                desktop.replay.ui.SharePicture.copy(png)
                done.value = tr(R.string.d_share_copied)
            }
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            done.value = tr(R.string.d_share_failed)
        }.isSuccess
    }
}

/**
 * The bar at the bottom of the lyrics while lines are picked: how many, the card's shape (Story, Square) and ground
 * (cover colors, blurred cover), then Save as a picture…, Copy the picture, Copy (the words) and Cancel.
 */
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
    val white = Color.White
    @Composable
    fun Pill(label: String, tag: String, on: Boolean = false, strong: Boolean = false, onClick: () -> Unit) = Text(
        label, color = if (strong) Color.Black else white, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (strong) white else white.copy(alpha = if (on) 0.30f else 0.12f))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
    )
    fun go(a: LyricShare.Action) { LyricShare.action = a; onShare() }
    androidx.compose.foundation.layout.Column(
        modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.82f)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.lyric_share_count, count, LyricShare.MAX_LINES), color = white, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Pill(tr(R.string.lyric_share_story), "lyric_pick_story", shape == LyricCardShape.STORY) { onShape(LyricCardShape.STORY) }
            Pill(tr(R.string.lyric_share_square), "lyric_pick_square", shape == LyricCardShape.SQUARE) { onShape(LyricCardShape.SQUARE) }
            Pill(tr(R.string.lyric_share_colors), "lyric_pick_colors", ground == LyricCardGround.COLORS) { onGround(LyricCardGround.COLORS) }
            Pill(tr(R.string.lyric_share_blur), "lyric_pick_blur", ground == LyricCardGround.BLUR) { onGround(LyricCardGround.BLUR) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(tr(R.string.d_share_save), "lyric_pick_save", strong = true) { go(LyricShare.Action.SAVE) }
            Pill(tr(R.string.d_share_copy), "lyric_pick_copy_picture") { go(LyricShare.Action.COPY_PICTURE) }
            Pill(tr(R.string.copy), "lyric_pick_copy") { go(LyricShare.Action.COPY_TEXT) }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Pill(tr(R.string.cancel), "lyric_pick_cancel", onClick = onCancel)
        }
    }
}
