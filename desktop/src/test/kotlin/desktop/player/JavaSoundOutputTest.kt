package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.SourceDataLine

/**
 * Java's sound output over a stand-in line that behaves like the JDK's Windows one (DirectAudioDevice): stopped, a
 * write puts in what fits once and returns, 0 when the buffer is full; started, it takes everything. No device is used.
 */
class JavaSoundOutputTest {
    class FakeLine(private val capacity: Int = 23040) {
        @Volatile var started = false
        @Volatile var open = false
        @Volatile var queued = 0
        val writes = AtomicInteger()
        val bytesAfterFlush = AtomicLong(-1)
        val line: SourceDataLine = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SourceDataLine::class.java)) { _, m, args ->
            when (m.name) {
                "open" -> { open = true; null }
                "start" -> { started = true; null }
                "stop" -> { started = false; null }
                "close" -> { open = false; null }
                "isOpen" -> open
                "flush" -> { synchronized(this) { queued = 0; bytesAfterFlush.set(0) }; null }
                "write" -> synchronized(this) {
                    writes.incrementAndGet()
                    val len = args!![2] as Int
                    val n = if (started) len else minOf(len, capacity - queued)
                    if (!started) queued += n
                    if (bytesAfterFlush.get() >= 0) bytesAfterFlush.addAndGet(n.toLong())
                    n
                }
                "getLongFramePosition" -> 0L
                "getBufferSize" -> capacity
                "available" -> capacity - queued
                "hashCode" -> 1
                "equals" -> false
                "toString" -> "FakeLine"
                else -> null
            }
        } as SourceDataLine
    }

    private val block = FloatArray(480 * 2)

    /** Paused with the buffer full, a write used to call the line in a tight loop (a whole core) until Play. */
    @Test fun aWriteWhilePausedWaitsInsteadOfSpinning() {
        val fake = FakeLine()
        val out = JavaSoundOutput(lineFactory = { fake.line }).apply { open() }
        out.pause()
        val done = AtomicInteger()
        val t = Thread { repeat(20) { out.write(block, 480) }; done.set(1) }.apply { isDaemon = true; start() }
        Thread.sleep(300)
        val calls = fake.writes.get()
        println("line writes in 300 ms while paused: $calls")
        assertTrue("the write spun: $calls calls", calls < 200)
        assertEquals(0, done.get())
        out.resume()
        t.join(2000)
        assertEquals("finishes after Play", 1, done.get())
    }

    /** A seek while paused flushes: the old block waiting to go out must not be written after the flush. */
    @Test fun aFlushWhilePausedDropsTheWaitingBlock() {
        val fake = FakeLine()
        val out = JavaSoundOutput(lineFactory = { fake.line }).apply { open() }
        out.pause()
        val flushed = java.util.concurrent.atomic.AtomicBoolean()
        // As the engine: after a flush the render thread goes back for the new sound (it doesn't write the old blocks).
        val t = Thread { runCatching { for (i in 0 until 20) { if (flushed.get()) break; out.write(block, 480) } } }.apply { isDaemon = true; start() }
        Thread.sleep(200)
        flushed.set(true)
        out.flush()
        Thread.sleep(200)
        println("bytes written after the flush while still paused: ${fake.bytesAfterFlush.get()}")
        assertEquals(0L, fake.bytesAfterFlush.get())
        out.close(); t.join(2000)
    }
}
