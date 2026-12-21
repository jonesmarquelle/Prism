package com.prism.music.sync.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Section Q's setup steps: the sync mark, the once-only playlists offer, the first sync with the right device. */
class SyncSetupTest {
    private val phone = SyncPeer("phone-1", "Test Pixel")

    private class Once : OnceFlag {
        var taken = false
        override fun take(): Boolean = !taken.also { taken = true }
    }

    @Test
    fun aPairingIsMarkedAndTheFirstSyncStartsOnceWithThatDevice() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        SyncSetup(pairings, { control }).paired(phone)
        assertEquals(listOf(phone), pairings.peers.value)
        assertEquals(listOf(phone), control.pairedPeers.value)
        assertEquals(listOf(phone), control.firstSyncs)
        assertEquals("aa", pairings.keyFor(phone.id))
    }

    @Test
    fun theOfferIsAskedOnceAndNeverAgain() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa"); pair("pc-2", "bb") }
        val control = PendingSyncControl(pairings)
        var asked = 0
        val setup = SyncSetup(pairings, { control }, { MirrorOffer { asked++ } }, Once())
        setup.paired(phone)
        setup.paired(SyncPeer("pc-2", "Prism on DESK"))
        setup.paired(phone)
        assertEquals(1, asked)
        // Every pairing still starts its own first sync.
        assertEquals(listOf(phone, SyncPeer("pc-2", "Prism on DESK"), phone), control.firstSyncs)
    }

    @Test
    fun withoutAnOfferNothingIsAsked() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val once = Once()
        SyncSetup(pairings, { PendingSyncControl(pairings) }, offerOnce = null).paired(phone)
        assertFalse(once.taken)
    }

    @Test
    fun aDeviceThatIsNotPairedIsNeverMarked() {
        val pairings = MemorySyncPairings()
        pairings.mark(phone)
        assertTrue(pairings.peers.value.isEmpty())
        assertNull(pairings.keyFor(phone.id))
    }

    @Test
    fun forgettingRemovesTheSyncPairingAndItsLastSync() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        SyncSetup(pairings, { control }).paired(phone)
        control.setLastSynced(phone, 1_000)
        assertEquals(1_000L, control.lastSynced(phone))
        control.forget(phone)
        assertTrue(control.pairedPeers.value.isEmpty())
        assertNull(control.lastSynced(phone))
        assertFalse(pairings.isPaired(phone.id))
    }

    @Test
    fun aFailingRunnerOrOfferDoesNotStopTheMark() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val setup = SyncSetup(pairings, { error("not wired") }, { MirrorOffer { error("no sheet") } }, Once())
        setup.paired(phone)
        assertEquals(listOf(phone), pairings.peers.value)
    }
}
