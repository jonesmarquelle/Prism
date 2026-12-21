package desktop.ui.lyrics

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord

/**
 * Index of the current lyric line at [positionMs], or `-1` before the first timed line (or when empty/plain).
 * Matches the phone player's `indexAt` rule: the last line whose `timeMs` is in `0..positionMs`.
 */
fun activeLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty() || positionMs < 0L) return -1
    var idx = -1
    for (i in lines.indices) {
        val t = lines[i].timeMs
        if (t in 0L..positionMs) {
            idx = i
        } else if (t > positionMs) {
            break
        }
    }
    return idx
}

/**
 * Progress of a single timed [word] at [positionMs], in `0f..1f`.
 * Returns `0f` before [LyricWord.startMs], `1f` at or after [LyricWord.endMs] (or when `endMs <= startMs`
 * once `positionMs >= startMs`), and linear interpolation in between.
 */
fun wordProgress(word: LyricWord, positionMs: Long): Float {
    if (positionMs < word.startMs) return 0f
    if (word.endMs <= word.startMs || positionMs >= word.endMs) return 1f
    val span = (word.endMs - word.startMs).toFloat()
    return ((positionMs - word.startMs).toFloat() / span).coerceIn(0f, 1f)
}

/**
 * Progress through the active line at [index] in `0f..1f`, for the subtle underline bar.
 */
fun lineProgress(lines: List<LyricLine>, index: Int, positionMs: Long): Float {
    val line = lines.getOrNull(index) ?: return 0f
    if (line.timeMs < 0L || positionMs < line.timeMs) return 0f
    val endMs = when {
        line.endMs > line.timeMs -> line.endMs
        line.words.isNotEmpty() && line.words.last().endMs > line.timeMs -> line.words.last().endMs
        else -> lines.getOrNull(index + 1)?.timeMs?.takeIf { it > line.timeMs } ?: -1L
    }
    if (endMs <= line.timeMs) return 1f
    return ((positionMs - line.timeMs).toFloat() / (endMs - line.timeMs).toFloat()).coerceIn(0f, 1f)
}

/**
 * Seek target in milliseconds when clicking [line], or `null` if the line cannot be seeked to
 * (plain lyrics, instrumental gaps, or untimed lines).
 */
fun seekTargetForLine(line: LyricLine, synced: Boolean): Long? =
    if (synced && !line.isGap && line.timeMs >= 0L) line.timeMs else null
