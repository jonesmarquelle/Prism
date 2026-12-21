package desktop.signin.connect

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.Closeable

/** Stopping the phone listener while a link ends on its own (seen once in the full test run as NoSuchElementException). */
class CloseAllTest {
    /** A set that has just lost its last link: it still counted one, but there's nothing left to read. */
    private class JustEmptied : AbstractMutableSet<Closeable>() {
        override val size = 1
        override fun add(element: Closeable) = false
        override fun iterator(): MutableIterator<Closeable> = mutableListOf<Closeable>().iterator()
    }

    @Test
    fun aLinkThatEndedMeanwhileIsSkipped() {
        // The old way (a copy with toList()) fails on exactly this.
        val old = runCatching { JustEmptied().toList() }
        assertEquals(NoSuchElementException::class, old.exceptionOrNull()?.let { it::class })
        ConnectReceiver.closeAll(JustEmptied())
    }

    @Test
    fun oneLinkFailingToCloseDoesntStopTheRest() {
        val closed = mutableListOf<String>()
        ConnectReceiver.closeAll(listOf(
            Closeable { closed += "a" },
            Closeable { throw java.io.IOException("made-up failure") },
            Closeable { closed += "c" },
        ))
        assertEquals(listOf("a", "c"), closed)
    }
}
