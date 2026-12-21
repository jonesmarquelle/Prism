package com.prism.music.sync.control

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** The phone's sync controls as screens get them: nothing is built until a pairing or an action needs it (review item 4). */
class DeferredSyncControlTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pairings = MemorySyncPairings()
    private val made = AtomicInteger()
    private val mainThread = Thread.currentThread()
    @Volatile private var madeOn: Thread? = null
    private val real = PendingSyncControl(pairings)
    private val control = DeferredSyncControl(pairings, scope) { madeOn = Thread.currentThread(); made.incrementAndGet(); real }

    @After fun end() { scope.cancel() }

    private fun until(cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    @Test fun nothingPairedBuildsNothing() {
        // What Settings → Sync reads, with nothing paired.
        assertTrue(control.pairedPeers.value.isEmpty())
        assertEquals(SyncState.Idle, control.state.value)
        assertEquals(null, control.lastSynced(SyncPeer("x", "X")))
        Thread.sleep(200)
        assertEquals(0, made.get())
        assertFalse(control.made)
    }

    @Test fun aPairingBuildsItOnceOffTheCallersThread() {
        val pc = SyncPeer("pc", "Made-up PC")
        pairings.pair(pc.id, "made-up-key")
        pairings.mark(pc)
        assertTrue(until { control.made })
        control.syncNow()
        control.firstSync(pc)
        assertTrue(until { real.syncNows == 1 && real.firstSyncs == listOf(pc) })
        assertEquals(1, made.get())
        assertTrue(madeOn != mainThread)
        // Its state follows the real one's.
        real.setState(SyncState.Done(pc))
        assertTrue(until { control.state.value == SyncState.Done(pc) })
    }

    @Test fun anActionBuildsItWhenNeeded() {
        control.syncNow()
        assertTrue(until { real.syncNows == 1 })
        assertEquals(1, made.get())
    }

    @Test fun aBuildThatThrowsShowsFailedAndTheNextActionTriesAgain() {
        // Fix round 2, item 4: a sync folder that can't be read must not crash the app.
        val errors = CopyOnWriteArrayList<Throwable>()
        val guarded = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> errors += e })
        val tries = AtomicInteger()
        val logged = CopyOnWriteArrayList<String>()
        try {
            val c = DeferredSyncControl(pairings, guarded, log = { logged += it }) {
                if (tries.incrementAndGet() == 1) throw java.io.IOException("made-up: sync folder unreadable")
                real
            }
            c.syncNow()
            assertTrue(until { c.state.value is SyncState.Failed })
            Thread.sleep(100)
            assertEquals(emptyList<Throwable>(), errors.toList())
            assertFalse(c.made)
            assertTrue(logged.single().contains("IOException"))
            assertFalse(logged.single().contains("made-up"))   // the kind of error only, never its message
            // The next action builds it again, and works.
            c.syncNow()
            assertTrue(until { c.made && real.syncNows == 1 })
            assertEquals(2, tries.get())
            assertEquals(emptyList<Throwable>(), errors.toList())
        } finally { guarded.cancel() }
    }

    @Test fun simultaneousFirstCallsBuildItOnce() {
        val count = AtomicInteger()
        val c = DeferredSyncControl(MemorySyncPairings(), scope) { count.incrementAndGet(); Thread.sleep(150); real }
        val go = CountDownLatch(1)
        val threads = (1..8).map { Thread { go.await(); c.realNow() }.apply { start() } }
        go.countDown()
        threads.forEach { it.join(5_000) }
        assertEquals(1, count.get())
        assertTrue(c.made)
    }
}
