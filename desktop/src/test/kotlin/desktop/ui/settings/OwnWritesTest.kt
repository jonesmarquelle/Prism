package desktop.ui.settings

import desktop.ui.settings.pages.OwnWrites
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The equalizer page's guard against its own writes coming back late during a drag (bands snapping back). */
class OwnWritesTest {
    @Test fun anOlderWriteComingBackIsNotFollowed() {
        val w = OwnWrites<List<Int>>()
        w.wrote(listOf(1, 0, 0)); w.wrote(listOf(1, 1, 0)); w.wrote(listOf(1, 1, 1))
        // The store catches up one write at a time: each is the page's own, so the page keeps its newest bands.
        assertTrue(w.isEcho(listOf(1, 0, 0)))
        assertTrue(w.isEcho(listOf(1, 1, 0)))
        assertTrue(w.isEcho(listOf(1, 1, 1)))
    }

    @Test fun aSkippedEchoAlsoForgetsTheOlderOnes() {
        val w = OwnWrites<Int>()
        w.wrote(1); w.wrote(2); w.wrote(3)
        assertTrue(w.isEcho(2))
        // 1 was passed over: it isn't the page's any more, so it counts as a change from elsewhere.
        assertFalse(w.isEcho(1))
    }

    @Test fun aChangeFromElsewhereIsFollowed() {
        val w = OwnWrites<Int>()
        w.wrote(1)
        assertFalse(w.isEcho(7))
        // and the page's old writes are forgotten then.
        assertFalse(w.isEcho(1))
    }
}
