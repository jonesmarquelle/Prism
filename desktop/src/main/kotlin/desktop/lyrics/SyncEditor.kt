package desktop.lyrics

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricsSyncSession

/**
 * What a key does in the lyrics sync editor (B32: the phone's "Sync these lyrics", made for a keyboard and mouse).
 * The phone taps a big button as each line starts; here Space or Enter marks it.
 */
sealed interface SyncCommand {
    /** Space / Enter: the next line starts now (once every line is marked: the picked line starts now). */
    data object Mark : SyncCommand
    /** Backspace: the last mark taken back. */
    data object Undo : SyncCommand
    /** ↑ / ↓: the line above or below picked. */
    data class Pick(val by: Int) : SyncCommand
    /** ← / →: the picked line earlier or later (Shift: a bigger step). */
    data class NudgeLine(val ms: Long) : SyncCommand
    /** Alt + ← / →: every marked line earlier or later (Shift: a bigger step). */
    data class ShiftAll(val ms: Long) : SyncCommand
    /** Ctrl + ← / →: the song back or forward 5 seconds. */
    data class SeekBy(val ms: Long) : SyncCommand
    /** P: play or pause. */
    data object PlayPause : SyncCommand
    /** Home: the song from the start. */
    data object Restart : SyncCommand
    /** Ctrl + S: save. */
    data object Save : SyncCommand
    /** Esc: close (asking first when marks would be lost). */
    data object Close : SyncCommand
}

object SyncKeys {
    /** The phone's line steps (0.1 s, 0.25 s) and shift-all steps (0.25 s, 0.5 s). */
    const val LINE_STEP_MS = 100L
    const val LINE_BIG_STEP_MS = 250L
    const val ALL_STEP_MS = 250L
    const val ALL_BIG_STEP_MS = 500L
    const val SEEK_STEP_MS = 5_000L

    /** The command for [key] with the modifiers held, or null for a key the editor leaves alone. */
    fun commandFor(key: Key, shift: Boolean = false, alt: Boolean = false, ctrl: Boolean = false): SyncCommand? = when (key) {
        Key.Spacebar, Key.Enter, Key.NumPadEnter -> if (ctrl || alt) null else SyncCommand.Mark
        Key.Backspace -> SyncCommand.Undo
        Key.DirectionUp -> SyncCommand.Pick(-1)
        Key.DirectionDown -> SyncCommand.Pick(1)
        Key.DirectionLeft, Key.DirectionRight -> {
            val sign = if (key == Key.DirectionLeft) -1L else 1L
            when {
                ctrl -> SyncCommand.SeekBy(sign * SEEK_STEP_MS)
                alt -> SyncCommand.ShiftAll(sign * if (shift) ALL_BIG_STEP_MS else ALL_STEP_MS)
                else -> SyncCommand.NudgeLine(sign * if (shift) LINE_BIG_STEP_MS else LINE_STEP_MS)
            }
        }
        Key.P -> if (ctrl || alt) null else SyncCommand.PlayPause
        Key.MoveHome -> SyncCommand.Restart
        Key.S -> if (ctrl) SyncCommand.Save else null
        Key.Escape -> SyncCommand.Close
        else -> null
    }
}

/**
 * The editor's state: the phone's [LyricsSyncSession] (its taps, undo, nudges and LRC, shared as they are) plus the
 * desktop's picked line, which the arrows move and nudge. [sourceLines] are the lyrics shown; with [keepTimings] (the
 * phone's "Adjust" and "Report wrong lyrics") their timings are kept to fix rather than marked again.
 */
class SyncEditorState(private val sourceLines: List<LyricLine>, keepTimings: Boolean = false) {
    /** Whether the lyrics came with timings, so "Adjust" can start from them. */
    val hadTimings: Boolean = sourceLines.any { !it.isGap && it.timeMs >= 0L }

    var session by mutableStateOf(LyricsSyncSession.fromLines(sourceLines, keepTimings = keepTimings && hadTimings))
        private set
    /** The picked line (−1: none yet); the arrows nudge it and, once all are marked, Space marks it again. */
    var picked by mutableIntStateOf(-1)
        private set
    /** Marks not saved yet. */
    var dirty by mutableStateOf(false)
        private set
    /** How far "Shift all lines" has moved them, shown beside it. */
    var shiftedMs by mutableLongStateOf(0L)
        private set

    val lineCount: Int get() = session.total

    /** The next line [mark] stamps (past the end once every line is marked). */
    val next: Int get() = session.cursor

    /**
     * The song is at [nowMs]: the next line starts there (and becomes the picked one); once every line is marked, the
     * picked line starts there instead (the phone's "Set to now"). False when there was nothing to mark.
     */
    fun mark(nowMs: Long): Boolean {
        if (!session.isComplete) {
            val at = session.cursor
            session = session.tap(nowMs)
            picked = at
        } else if (picked in 0 until lineCount) {
            session = session.setLineTime(picked, nowMs)
        } else return false
        dirty = true
        return true
    }

    fun undo() {
        if (!session.canUndo) return
        session = session.undo()
        picked = (session.cursor - 1).coerceAtLeast(-1)
        dirty = session.stampedCount > 0
    }

    /** Picks line [index] (clamped to the lyrics). */
    fun pick(index: Int) {
        if (lineCount == 0) return
        picked = index.coerceIn(0, lineCount - 1)
    }

    /** Moves the pick [by] lines; with none picked yet, the line marked last is picked (the first before any mark). */
    fun pickBy(by: Int) {
        if (picked < 0) pick((session.cursor - 1).coerceAtLeast(0)) else pick(picked + by)
    }

    /** The picked line [ms] earlier or later; a line not marked yet starts from 0 as on the phone. Nothing picked: no change. */
    fun nudgePicked(ms: Long) {
        if (picked !in 0 until lineCount) return
        session = session.nudgeLine(picked, ms)
        dirty = true
    }

    /** The picked line starts at [nowMs] (the phone's "Set to now"); the next line to mark stays where it is. */
    fun stampPicked(nowMs: Long) {
        if (picked !in 0 until lineCount) return
        session = session.setLineTime(picked, nowMs)
        dirty = true
    }

    /** Every marked line [ms] earlier or later. */
    fun shiftAll(ms: Long) {
        if (session.stampedCount == 0) return
        session = session.nudgeAll(ms)
        shiftedMs += ms
        dirty = true
    }

    /** All marks cleared, from the first line again (the phone's "Tap again"). */
    fun startOver() {
        session = session.reset()
        picked = -1
        shiftedMs = 0L
        dirty = false
    }

    /** The lyrics' own timings back, to fix rather than mark again (the phone's "Adjust"). */
    fun adjustExisting() {
        session = LyricsSyncSession.fromLines(sourceLines, keepTimings = true)
        picked = -1
        shiftedMs = 0L
        dirty = false
    }

    /** Where a click on line [index] takes the song: the line's mark, or null while it has none. */
    fun seekTargetOf(index: Int): Long? = session.lines.getOrNull(index)?.timeMs

    /** The line being sung at [positionMs] by the marks so far (the live preview), or −1 before the first. */
    fun singingAt(positionMs: Long): Int {
        var best = -1
        var bestTime = Long.MIN_VALUE
        session.lines.forEachIndexed { i, l ->
            val t = l.timeMs ?: return@forEachIndexed
            if (t <= positionMs && t >= bestTime) { best = i; bestTime = t }
        }
        return best
    }

    val canSave: Boolean get() = session.canSave

    /** What is saved: the phone's LRC for the marks (lines left unmarked are placed between their neighbors). */
    fun lrc(): String = session.toLrc()

    /** After a save: nothing left to lose. */
    fun saved() { dirty = false }

    /** Whether closing now would lose marks (the phone's rule). */
    val wouldLoseMarks: Boolean get() = dirty && session.stampedCount > 0
}
