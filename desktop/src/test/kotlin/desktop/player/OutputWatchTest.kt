package desktop.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * The watch that opens the sound output again when it stalls, after the computer slept, or when the devices change.
 * A real device change and real sleep can't happen in a test: these drive the same paths with a stand-in output, a
 * clock that jumps, and a device list that changes (the human checks are in the player's report).
 */
class OutputWatchTest {
    /** An output whose writes hang (a device that stopped taking sound) until it's closed; after reopening it works. */
    class HangingOutput : AudioOutput {
        override val rate = 48000
        @Volatile var hang = false
        @Volatile override var isOpen = false; private set
        @Volatile var opens = 0
        @Volatile private var written = 0L
        private val lock = Object()
        override val deviceName = "hanging"
        override fun open() { isOpen = true; opens++ }
        override fun write(data: FloatArray, frames: Int) {
            synchronized(lock) { while (hang && isOpen) lock.wait(20) }
            if (!isOpen) throw IllegalStateException("closed")
            written += frames
            Thread.sleep(frames * 1000L / rate / 4)
        }
        override fun framesPlayed() = written
        override fun queuedFrames() = 0
        override fun flush() {}
        override fun pause() {}
        override fun resume() {}
        override fun close() { synchronized(lock) { isOpen = false; hang = false; lock.notifyAll() } }
    }

    private val out = HangingOutput()
    private val engine = AudioEngine(out).apply { volume = 0f }
    private val logs = ArrayList<String>()
    private var watch: OutputWatch? = null

    @After fun stop() { watch?.close(); engine.close() }

    private fun playSomething() {
        val f = TestMedia.sine("watch_a", 48000, 0.0, 10.0, "opus")
        engine.decks[0].load(Track(1, TestMedia.open(f)))
        engine.play()
        await { engine.framesRendered > 4800 }
    }

    private fun await(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) { check(System.currentTimeMillis() < until) { "timed out; log: $logs" }; Thread.sleep(10) }
    }

    @Test fun aStalledOutputIsOpenedAgain() {
        playSomething()
        watch = OutputWatch(engine, { synchronized(logs) { logs += it } }, periodMs = 50, stallMs = 300, devices = { "same" })
        out.hang = true
        await { engine.reopens >= 1 }
        assertEquals(1, watch!!.stalls)
        val after = engine.framesRendered
        await { engine.framesRendered > after + 4800 } // and sound goes on
        assertEquals(2, out.opens)
    }

    @Test fun afterSleepTheOutputIsOpenedAgain() {
        playSomething()
        val clock = AtomicLong(System.currentTimeMillis())
        watch = OutputWatch(engine, { synchronized(logs) { logs += it } }, periodMs = 50, devices = { "same" }, wallClock = { clock.addAndGet(50) })
        Thread.sleep(200)
        clock.addAndGet(60_000) // the computer slept a minute
        await { engine.reopens >= 1 }
        assertEquals(1, watch!!.sleeps)
        assertTrue(logs.any { it.contains("asleep") })
    }

    @Test fun aChangeOfDevicesOpensTheDefaultAgain() {
        playSomething()
        val list = java.util.concurrent.atomic.AtomicReference("Speakers|Headphones")
        watch = OutputWatch(engine, { synchronized(logs) { logs += it } }, periodMs = 50, devicesEveryMs = 50, devices = { list.get() })
        Thread.sleep(200)
        assertEquals(0, engine.reopens)
        list.set("Speakers") // headphones unplugged
        await { engine.reopens >= 1 }
        assertEquals(1, watch!!.deviceChanges)
    }

    /** Paused when the device goes: nothing reopens until Play, which opens it again. */
    @Test fun whilePausedItReopensOnPlay() {
        playSomething()
        engine.pause()
        engine.dropOutput()
        Thread.sleep(100)
        assertEquals(1, out.opens)
        engine.play()
        await { out.opens == 2 }
        val after = engine.framesRendered
        await { engine.framesRendered > after + 4800 }
    }
}
