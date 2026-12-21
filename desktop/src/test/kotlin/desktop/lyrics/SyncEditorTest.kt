package desktop.lyrics

import androidx.compose.ui.input.key.Key
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sync editor's keys and timing (B32): the phone's session, driven by a keyboard. Made-up lines only. */
class SyncEditorTest {
    private fun line(text: String, t: Long = -1L) = LyricLine(t, text)
    private val plain = listOf(line("First made-up line"), line("[Chorus]"), line("Second made-up line"), line(""), line("Third made-up line"))

    @Test fun keysMapAsTheEditorSays() {
        assertEquals(SyncCommand.Mark, SyncKeys.commandFor(Key.Spacebar))
        assertEquals(SyncCommand.Mark, SyncKeys.commandFor(Key.Enter))
        assertEquals(SyncCommand.Undo, SyncKeys.commandFor(Key.Backspace))
        assertEquals(SyncCommand.Pick(-1), SyncKeys.commandFor(Key.DirectionUp))
        assertEquals(SyncCommand.Pick(1), SyncKeys.commandFor(Key.DirectionDown))
        assertEquals(SyncCommand.NudgeLine(-100), SyncKeys.commandFor(Key.DirectionLeft))
        assertEquals(SyncCommand.NudgeLine(250), SyncKeys.commandFor(Key.DirectionRight, shift = true))
        assertEquals(SyncCommand.ShiftAll(-250), SyncKeys.commandFor(Key.DirectionLeft, alt = true))
        assertEquals(SyncCommand.ShiftAll(500), SyncKeys.commandFor(Key.DirectionRight, shift = true, alt = true))
        assertEquals(SyncCommand.SeekBy(-5_000), SyncKeys.commandFor(Key.DirectionLeft, ctrl = true))
        assertEquals(SyncCommand.PlayPause, SyncKeys.commandFor(Key.P))
        assertEquals(SyncCommand.Restart, SyncKeys.commandFor(Key.MoveHome))
        assertEquals(SyncCommand.Save, SyncKeys.commandFor(Key.S, ctrl = true))
        assertNull(SyncKeys.commandFor(Key.S))
        assertEquals(SyncCommand.Close, SyncKeys.commandFor(Key.Escape))
        assertNull(SyncKeys.commandFor(Key.Spacebar, ctrl = true))
        assertNull(SyncKeys.commandFor(Key.A))
    }

    @Test fun marksTakeTheLinesInOrderSkippingBlanksAndLabels() {
        val s = SyncEditorState(plain)
        assertEquals(3, s.lineCount)
        assertTrue(s.mark(1_000)); assertTrue(s.mark(4_500)); assertTrue(s.mark(9_250))
        assertEquals(listOf(1_000L, 4_500L, 9_250L), s.session.lines.map { it.timeMs })
        assertTrue(s.session.isComplete)
        assertEquals(2, s.picked)
        assertEquals("[00:01.00]First made-up line\n[00:04.50]Second made-up line\n[00:09.25]Third made-up line", s.lrc())
        assertTrue(s.wouldLoseMarks)
        s.saved()
        assertFalse(s.wouldLoseMarks)
    }

    @Test fun onceAllAreMarkedSpaceMarksThePickedLineAgain() {
        val s = SyncEditorState(plain)
        s.mark(1_000); s.mark(4_000); s.mark(9_000)
        s.pick(1)
        assertTrue(s.mark(5_200))
        assertEquals(5_200L, s.session.lines[1].timeMs)
        assertEquals(3, s.session.cursor)
    }

    @Test fun undoAndNudges() {
        val s = SyncEditorState(plain)
        s.mark(1_000); s.mark(4_000)
        s.undo()
        assertEquals(listOf(1_000L, null, null), s.session.lines.map { it.timeMs })
        assertEquals(0, s.picked)
        s.nudgePicked(-100); s.nudgePicked(250)
        assertEquals(1_150L, s.session.lines[0].timeMs)
        s.mark(4_000)
        s.shiftAll(-500)
        assertEquals(listOf(650L, 3_500L, null), s.session.lines.map { it.timeMs })
        assertEquals(-500L, s.shiftedMs)
        s.shiftAll(-5_000)
        assertEquals(listOf(0L, 0L, null), s.session.lines.map { it.timeMs })
        s.undo(); s.undo()
        assertFalse(s.dirty)
    }

    @Test fun pickingWithArrowsStaysInTheLyrics() {
        val s = SyncEditorState(plain)
        s.pickBy(1)
        assertEquals(0, s.picked)
        s.pickBy(1); s.pickBy(1); s.pickBy(1)
        assertEquals(2, s.picked)
        s.pickBy(-5)
        assertEquals(0, s.picked)
        s.nudgePicked(300)
        assertEquals(300L, s.session.lines[0].timeMs)
        s.stampPicked(2_000)
        assertEquals(2_000L, s.session.lines[0].timeMs)
        assertEquals(0, s.session.cursor)
    }

    @Test fun clickTargetsAndTheLivePreview() {
        val s = SyncEditorState(plain)
        assertNull(s.seekTargetOf(0))
        s.mark(1_000); s.mark(4_000)
        assertEquals(4_000L, s.seekTargetOf(1))
        assertEquals(-1, s.singingAt(500))
        assertEquals(0, s.singingAt(3_999))
        assertEquals(1, s.singingAt(4_000))
        assertEquals(1, s.singingAt(60_000))
    }

    @Test fun unmarkedLinesAreSavedBetweenTheirNeighbors() {
        val s = SyncEditorState(plain)
        s.mark(2_000)
        s.pick(2); s.stampPicked(10_000)
        val parsed = Lrc.parse(s.lrc())
        assertEquals(listOf(2_000L, 6_000L, 10_000L), parsed.filter { !it.isGap }.map { it.timeMs })
        assertEquals(1, s.session.untimedCount)
    }

    @Test fun adjustKeepsTheLyricsOwnTimingsAndStartOverClearsThem() {
        val synced = listOf(line("One made-up", 1_000), line("Two made-up", 3_000), line("Three made-up", 6_000))
        val fresh = SyncEditorState(synced)
        assertTrue(fresh.hadTimings)
        assertEquals(0, fresh.session.stampedCount)
        val adjusting = SyncEditorState(synced, keepTimings = true)
        assertEquals(listOf(1_000L, 3_000L, 6_000L), adjusting.session.lines.map { it.timeMs })
        assertTrue(adjusting.session.isComplete)
        fresh.adjustExisting()
        assertEquals(3, fresh.session.stampedCount)
        fresh.startOver()
        assertEquals(0, fresh.session.stampedCount)
        assertFalse(SyncEditorState(plain, keepTimings = true).hadTimings)
    }

    @Test fun undoAfterKeepTimingsMarksDirtyWhenMarksRemain() {
        val synced = listOf(line("One made-up", 1_000), line("Two made-up", 3_000))
        val adjusting = SyncEditorState(synced, keepTimings = true)
        assertFalse(adjusting.wouldLoseMarks)
        adjusting.undo()
        assertEquals(1, adjusting.session.stampedCount)
        assertTrue(adjusting.wouldLoseMarks)
        adjusting.undo()
        assertEquals(0, adjusting.session.stampedCount)
        assertFalse(adjusting.wouldLoseMarks)
    }
}
