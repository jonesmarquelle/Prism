package com.prism.music.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncPeer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The runner: the exchange over a transport, when it runs, the first sync's progress. Two devices in memory. */
class SyncRunnerTest {
    /** A device's own data: one map per kind name. */
    class MapKind(override val name: String, val data: MutableMap<String, String> = LinkedHashMap()) : RegisterKind {
        val scans = AtomicInteger()
        override fun rows(): Map<String, String> { scans.incrementAndGet(); synchronized(data) { return HashMap(data) } }
        override fun applyIncoming(changed: Map<String, String?>) = synchronized(data) {
            for ((k, v) in changed) if (v == null) data.remove(k) else data[k] = v
        }
    }

    /** Hands each request straight to the other runner's serve, as the real transport does after unsealing. */
    class Wire(private val from: SyncPeer, private val to: () -> SyncRunner) : SyncTransport {
        val requests = AtomicInteger()
        @Volatile var down = false
        override suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray {
            if (down) throw java.io.IOException("no route")
            requests.incrementAndGet()
            return to().serve(from, bytes)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun end() = scope.cancel()

    /** Sync pairings with [peers] marked, as the setup leaves them after a QR pairing. */
    private fun pairs(vararg peers: SyncPeer) = MemorySyncPairings().apply { peers.forEach { pair(it.id, "made-up-key"); mark(it) } }

    private val phonePeer = SyncPeer("phone", "Phone")
    private val pcPeer = SyncPeer("pc", "PC")

    inner class Device(val me: SyncPeer, other: SyncPeer, paired: Boolean = true, debounce: Long = 100) {
        val settings = MapKind(SyncKinds.SETTING)
        val albums = MapKind(SyncKinds.ALBUM)
        val peers = if (paired) pairs(other) else pairs()
        lateinit var wire: Wire
        val runner = SyncRunner(MemorySyncStorage(), listOf(albums, settings), peers, scope, debounceMs = debounce)
    }

    private fun pair(a: Device, b: Device) {
        a.wire = Wire(a.me) { b.runner }.also { a.runner.transport = it }
        b.wire = Wire(b.me) { a.runner }.also { b.runner.transport = it }
    }

    @Test
    fun anExchangeBringsBothSidesTogether() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.albums.data["MPREb_one"] = "{\"title\":\"One\"}"
        pc.albums.data["MPREb_two"] = "{\"title\":\"Two\"}"
        assertEquals(1, phone.runner.syncAll())
        assertEquals(phone.albums.data, pc.albums.data)
        assertEquals(setOf("MPREb_one", "MPREb_two"), phone.albums.data.keys)
        val done = phone.runner.status.value as SyncStatus.Done
        assertEquals(1, done.received[SyncKinds.ALBUM])
        assertEquals(1, done.sent)
        // A delete on one side goes to the other.
        pc.albums.data.remove("MPREb_one")
        pc.runner.syncAll()
        assertEquals(setOf("MPREb_two"), phone.albums.data.keys)
    }

    @Test
    fun nothingRunsWhileNoDeviceIsPaired() = runBlocking {
        val phone = Device(phonePeer, pcPeer, paired = false)
        val pc = Device(pcPeer, phonePeer, paired = false)
        pair(phone, pc)
        phone.albums.data["MPREb_one"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        phone.runner.changed()
        Thread.sleep(400)
        assertEquals(0, phone.albums.scans.get())
        assertEquals(0, phone.wire.requests.get())
        assertTrue(pc.albums.data.isEmpty())
    }

    @Test
    fun anUnpairedDeviceGetsNothing() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer, paired = false)
        pair(phone, pc)
        pc.albums.data["MPREb_secret"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        assertTrue(phone.albums.data.isEmpty())
        assertEquals(SyncFailure.NOT_PAIRED, (phone.runner.status.value as SyncStatus.Failed).reason)
    }

    @Test
    fun changesInARowWaitForTheLastAndScanOnce() = runBlocking {
        val phone = Device(phonePeer, pcPeer, debounce = 300)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        repeat(5) { i ->
            phone.albums.data["MPREb_$i"] = "{}"
            phone.runner.changed()
            Thread.sleep(30)
        }
        assertEquals("nothing before the wait", 0, phone.albums.scans.get())
        Thread.sleep(900)
        assertEquals(1, phone.albums.scans.get())
        assertEquals(5, pc.albums.data.size)
        // Nothing new: a scan, but no exchange.
        val before = phone.wire.requests.get()
        phone.runner.changed()
        Thread.sleep(700)
        assertEquals(before, phone.wire.requests.get())
    }

    @Test
    fun noExchangeOffWifiButTheScanStampsTheChange() = runBlocking {
        val peers = pairs(pcPeer)
        val kind = MapKind(SyncKinds.ALBUM)
        var wifi = false
        val wire = Wire(phonePeer) { error("never called") }
        val runner = SyncRunner(MemorySyncStorage(), listOf(kind), peers, scope, transport = wire, mayExchange = { wifi })
        kind.data["MPREb_one"] = "{}"
        assertEquals(0, runner.syncAll())
        assertEquals(1, kind.scans.get())
        assertEquals(0, wire.requests.get())
        assertEquals("{}", runner.engine()!!.store.value(SyncKinds.ALBUM, "MPREb_one"))
    }

    @Test
    fun anUnreachablePeerIsReportedInPlainWords() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.wire.down = true
        assertFalse(phone.runner.runFirstSync(pcPeer))
        val failed = phone.runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.UNREACHABLE, failed.reason)
        assertTrue(failed.words.contains("same Wi-Fi"))
        // It comes back: the next exchange carries everything.
        phone.wire.down = false
        phone.albums.data["MPREb_one"] = "{}"
        assertTrue(phone.runner.runFirstSync(pcPeer))
        assertEquals(phone.albums.data, pc.albums.data)
    }

    @Test
    fun theFirstSyncOfTheDeviceBeingSetUpTakesTheOthersLookAndSettings() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.settings.data["accent"] = "s:BLUE"
        phone.albums.data["MPREb_phone"] = "{}"
        phone.runner.engine()!!.scan()
        // The computer's settings were touched after the phone's (its stamps are later), and it has one the phone hasn't.
        Thread.sleep(5)
        pc.settings.data["accent"] = "s:RED"
        pc.settings.data["corners"] = "i:3"
        pc.albums.data["MPREb_pc"] = "{}"
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertEquals("s:BLUE", pc.settings.data["accent"])
        assertEquals("s:BLUE", phone.settings.data["accent"])
        assertEquals("i:3", phone.settings.data["corners"])
        assertEquals(setOf("MPREb_phone", "MPREb_pc"), phone.albums.data.keys)
        assertEquals(phone.albums.data.keys, pc.albums.data.keys)
        val done = pc.runner.status.value as SyncStatus.Done
        assertEquals(1, done.received[SyncKinds.SETTING])
        assertEquals(1, done.received[SyncKinds.ALBUM])
    }

    @Test
    fun aNewerPrismOnTheOtherSideIsSaidSo() = runBlocking {
        val peers = pairs(pcPeer)
        // The other device answers with a hello of a newer format: update Prism here.
        val newer = SyncTransport { _, _ -> SyncRunner.encode(SyncReply(hello = SyncHello("made-up-pc", emptyMap(), protocol = SyncHello.PROTOCOL + 1))) }
        val runner = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), peers, scope, transport = newer)
        assertFalse(runner.exchangeWith(pcPeer))
        assertEquals(SyncFailure.NEWER_PRISM, (runner.status.value as SyncStatus.Failed).reason)
    }

    @Test
    fun anOlderPrismOnTheOtherSideIsSaidSo() = runBlocking {
        // An older Prism gets this device's newer request and answers "newer": update Prism over there, not here.
        val older = SyncTransport { _, _ -> SyncRunner.encode(SyncReply(error = SyncRunner.ERR_NEWER)) }
        val runner = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(pcPeer), scope, transport = older)
        assertFalse(runner.exchangeWith(pcPeer))
        val failed = runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.OLDER_PRISM, failed.reason)
        assertEquals("Update Prism on the other device to keep syncing.", failed.words)
        // What a newer request gets from serve: "newer", so the asker says the right thing.
        val pc = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(phonePeer), scope)
        val ask = SyncRequest("made-up-phone", hello = SyncHello("made-up-phone", emptyMap(), protocol = SyncHello.PROTOCOL + 1))
        assertEquals(SyncRunner.ERR_NEWER, SyncRunner.decodeReply(pc.serve(phonePeer, SyncRunner.encode(ask))).error)
    }

    @Test
    fun aKindThatFailsToApplyLosesNothing() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val failing = object : RegisterKind {
            override val name = SyncKinds.ALBUM
            val data = HashMap<String, String>()
            var broken = true
            override fun rows(): Map<String, String> = HashMap(data)
            override fun applyIncoming(changed: Map<String, String?>) {
                if (broken) throw IllegalStateException("disk full")
                for ((k, v) in changed) if (v == null) data.remove(k) else data[k] = v
            }
        }
        val peers = pairs(phonePeer)
        val pc = SyncRunner(MemorySyncStorage(), listOf(failing), peers, scope)
        phone.wire = Wire(phonePeer) { pc }.also { phone.runner.transport = it }
        pc.transport = Wire(pcPeer) { phone.runner }
        phone.albums.data["MPREb_one"] = "{}"
        // The computer pulls: the page lands in its sync store, but the app's store fails, so the change waits there
        // (the engine's quarantine) and the state says so in plain words.
        assertTrue(pc.exchangeWith(phonePeer))
        assertTrue(failing.data.isEmpty())
        val stuck = pc.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.STUCK, stuck.reason)
        assertEquals(listOf(SyncKinds.ALBUM), stuck.kinds)
        val state = pc.state.value as com.prism.music.sync.control.SyncState.Failed
        assertTrue(state.reason, "albums" in state.reason)
        failing.broken = false
        assertTrue(pc.exchangeWith(phonePeer))
        assertEquals(setOf("MPREb_one"), failing.data.keys)
        assertTrue(pc.status.value is SyncStatus.Done)
    }

    @Test
    fun aKindThatSuddenlyReadsEmptyDeletesNothingElsewhere() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        repeat(12) { phone.albums.data["MPREb_$it"] = "{}" }
        phone.runner.syncAll()
        assertEquals(12, pc.albums.data.size)
        // The phone's file didn't read this time: its rows are empty.
        phone.albums.data.clear()
        phone.runner.syncAll()
        assertEquals(12, pc.albums.data.size)
        // A few taken off by hand still go across.
        repeat(12) { phone.albums.data["MPREb_$it"] = "{}" }
        phone.albums.data.remove("MPREb_0")
        phone.runner.syncAll()
        assertEquals(11, pc.albums.data.size)
    }

    /** A playlist's songs as an ordered list kind, for the first-exchange tests. */
    class ListOf(override val name: String, override val parent: String?) : ListKind {
        val data = LinkedHashMap<String, List<String>>()
        override fun lists(): Map<String, List<Member>> = synchronized(data) { data.mapValues { (_, ids) -> ids.map { Member(it, "{\"id\":\"$it\"}") } } }
        override fun applyIncoming(changed: Map<String, List<Member>>) = synchronized(data) { for ((k, v) in changed) data[k] = v.map { it.id } }
    }

    @Test
    fun aFirstExchangeOnlyAdds() = runBlocking {
        val peers = pairs(pcPeer)
        val phonePeers = pairs(phonePeer)
        val phoneAlbums = MapKind(SyncKinds.PLAYLIST)
        val phoneSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val pcAlbums = MapKind(SyncKinds.PLAYLIST)
        val pcSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneAlbums, phoneSongs), peers, scope, debounceMs = 50)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcAlbums, pcSongs), phonePeers, scope, debounceMs = 50)
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        // Both had the same library from Bring. The computer then took a song and a playlist out, before they ever synced.
        phoneAlbums.data["prism:mix"] = "{}"; phoneAlbums.data["prism:old"] = "{}"
        phoneSongs.data["prism:mix"] = listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC")
        phone.engine()!!.scan()
        Thread.sleep(5)
        pcAlbums.data["prism:mix"] = "{}"; pcAlbums.data["prism:old"] = "{}"
        pcSongs.data["prism:mix"] = listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC")
        pc.engine()!!.scan()
        pcAlbums.data.remove("prism:old")
        pcSongs.data["prism:mix"] = listOf("songAAAAAAA", "songBBBBBBB")
        pc.engine()!!.scan()
        // The first exchange: nothing goes on either side.
        assertTrue(pc.exchangeWith(phonePeer))
        Thread.sleep(400)
        assertEquals(setOf("prism:mix", "prism:old"), phoneAlbums.data.keys)
        assertEquals(listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC"), phoneSongs.data["prism:mix"])
        assertEquals(setOf("prism:mix", "prism:old"), pcAlbums.data.keys)
        assertEquals(listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC"), pcSongs.data["prism:mix"])
        // From then on, a deletion syncs as usual.
        pcSongs.data["prism:mix"] = listOf("songAAAAAAA")
        pc.syncAll()
        assertEquals(listOf("songAAAAAAA"), phoneSongs.data["prism:mix"])
    }

    @Test
    fun aFirstExchangeSettlesBothCopiesByTheKindsRule() = runBlocking {
        // A rule like the playlists': the copy changed last ("t" in the value) wins, whatever was scanned last.
        class Timed(name: String) : RegisterKind, SeedRule {
            val inner = MapKind(name)
            override val name = name
            override fun rows() = inner.rows()
            override fun applyIncoming(changed: Map<String, String?>) = inner.applyIncoming(changed)
            override fun keepOurs(id: String, ours: String, theirs: String): Boolean? =
                ours.substringAfter("t=").toLong().compareTo(theirs.substringAfter("t=").toLong()).takeIf { it != 0 }?.let { it > 0 }
        }
        val phoneKind = Timed(SyncKinds.PLAYLIST)
        val pcKind = Timed(SyncKinds.PLAYLIST)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneKind), pairs(pcPeer), scope)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcKind), pairs(phonePeer), scope)
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        phoneKind.inner.data["prism:a"] = "Road trip t=200"
        pcKind.inner.data["prism:a"] = "Roadtrip t=100"
        phone.engine()!!.scan()
        Thread.sleep(5)
        pc.engine()!!.scan()
        assertTrue(pc.exchangeWith(phonePeer))
        assertEquals("Road trip t=200", pcKind.inner.data["prism:a"])
        assertEquals("Road trip t=200", phoneKind.inner.data["prism:a"])
        // The same the other way round (the phone starting it).
        phoneKind.inner.data["prism:b"] = "B t=1"
        pcKind.inner.data["prism:b"] = "B, newer t=2"
        val phone2 = SyncRunner(MemorySyncStorage(), listOf(phoneKind), pairs(pcPeer), scope)
        val pc2 = SyncRunner(MemorySyncStorage(), listOf(pcKind), pairs(phonePeer), scope)
        phone2.transport = Wire(phonePeer) { pc2 }
        pc2.engine()!!.scan()
        Thread.sleep(5)
        assertTrue(phone2.exchangeWith(pcPeer))
        assertEquals("B, newer t=2", phoneKind.inner.data["prism:b"])
        assertEquals("B, newer t=2", pcKind.inner.data["prism:b"])
    }

    @Test
    fun aBigExchangeGoesPageByPageBothWays() = runBlocking {
        val phoneAlbums = MapKind(SyncKinds.ALBUM)
        val pcAlbums = MapKind(SyncKinds.ALBUM)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneAlbums), pairs(pcPeer), scope, pageChanges = 3)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcAlbums), pairs(phonePeer), scope, pageChanges = 3)
        val toPc = Wire(phonePeer) { pc }.also { phone.transport = it }
        pc.transport = Wire(pcPeer) { phone }
        repeat(20) { phoneAlbums.data["MPREb_p$it"] = "{\"n\":$it}" }
        repeat(11) { pcAlbums.data["MPREb_c$it"] = "{}" }
        // A first exchange (seeded) and a later one, each needing several pages either way.
        assertTrue(phone.runFirstSync(pcPeer))
        assertEquals(31, phoneAlbums.data.size)
        assertEquals(31, pcAlbums.data.size)
        assertTrue("several pages went", toPc.requests.get() > 8)
        repeat(20) { phoneAlbums.data.remove("MPREb_p$it") }
        repeat(7) { phoneAlbums.data["MPREb_n$it"] = "{}" }
        // Twenty of thirty-one gone at once: held back until the listener says so ("Sync now").
        assertEquals(1, phone.syncAll(force = true))
        assertEquals(phoneAlbums.data, pcAlbums.data)
        assertEquals(18, pcAlbums.data.size)
    }

    @Test
    fun aResetDropsAFirstExchangeHalfAnswered() = runBlocking {
        // Fix round 2, item 5: pages of a first exchange taken in before a library swap never settle into the new store.
        val phoneAlbums = MapKind(SyncKinds.ALBUM)
        val pcAlbums = MapKind(SyncKinds.ALBUM)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneAlbums), pairs(pcPeer), scope, pageChanges = 3)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcAlbums), pairs(phonePeer), scope, pageChanges = 3)
        val toPc = Wire(phonePeer) { pc }.also { phone.transport = it }
        pc.transport = Wire(pcPeer) { phone }
        repeat(20) { phoneAlbums.data["MPREb_p$it"] = "{\"n\":$it}" }
        // The link drops after the hello and two of the phone's pages.
        phone.transport = object : SyncTransport {
            override suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray {
                if (toPc.requests.get() >= 3) throw java.io.IOException("made-up: link dropped")
                return toPc.exchange(peer, bytes)
            }
        }
        assertFalse(phone.runFirstSync(pcPeer))
        assertEquals("half answered", 1, pc.servingCount())
        pc.reset { }
        assertEquals(0, pc.servingCount())
    }

    /** Fix round 3, item 3: an exchange the other device ran settles this one's "didn't answer". */
    @Test
    fun anExchangeTheOtherDeviceRanSettlesThisOnesDidntAnswer() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        pc.wire.down = true
        pc.albums.data["MPREb_pc"] = "{}"
        assertEquals(0, pc.runner.syncAll())
        assertEquals(SyncFailure.UNREACHABLE, (pc.runner.status.value as SyncStatus.Failed).reason)
        phone.albums.data["MPREb_phone"] = "{}"
        assertEquals(1, phone.runner.syncAll())
        val done = pc.runner.status.value as SyncStatus.Done
        assertEquals(phonePeer.id, done.peer.id)
        assertTrue("${done.received}", (done.received[SyncKinds.ALBUM] ?: 0) >= 1)
        assertTrue(pc.runner.state.value is com.prism.music.sync.control.SyncState.Done)
    }

    /** Fix round 3, item 3: a first sync that failed stays a first sync on the next try, until one finishes. */
    @Test
    fun aFirstSyncStaysFirstUntilOneFinishes() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        pc.wire.down = true
        assertFalse(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertTrue((pc.runner.state.value as com.prism.music.sync.control.SyncState.Failed).first)
        pc.wire.down = false
        assertEquals(1, pc.runner.syncAll())
        assertTrue("still the first sync", (pc.runner.state.value as com.prism.music.sync.control.SyncState.Done).first)
        // Finished: the next one is an ordinary sync.
        pc.albums.data["MPREb_later"] = "{}"
        assertEquals(1, pc.runner.syncAll())
        assertFalse((pc.runner.state.value as com.prism.music.sync.control.SyncState.Done).first)
    }

    /**
     * Fix round 3, item 4: a change that couldn't go (the other device away) goes by itself once the transport's wait
     * after the failure is over, with nothing else asking for it.
     */
    @Test
    fun aPendingChangeGoesWhenTheWaitEnds() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        val wire = phone.wire
        val waits = AtomicInteger()
        phone.runner.transport = object : SyncTransport {
            @Volatile var waitUntil = 0L
            override suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray {
                if (System.currentTimeMillis() < waitUntil) throw SyncWaitException("waiting")
                if (wire.down) { waitUntil = System.currentTimeMillis() + 300; waits.incrementAndGet(); throw java.io.IOException("made-up: away") }
                return wire.exchange(peer, bytes)
            }
            override fun waitMs(peer: SyncPeer): Long = (waitUntil - System.currentTimeMillis()).coerceAtLeast(0)
        }
        wire.down = true
        phone.albums.data["MPREb_while_away"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        // Back again; nothing else asks for a sync.
        wire.down = false
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end && "MPREb_while_away" !in pc.albums.data) Thread.sleep(20)
        assertTrue("arrived when the wait ended", "MPREb_while_away" in pc.albums.data)
        assertEquals(1, waits.get())
    }

    /**
     * Review of fix round 3: the try after a wait is one try. With the other device away for good, a failed retry sets
     * up no further retry (before, it went on every 30 s, doubling to 30 min, for as long as the app was alive).
     */
    @Test
    fun aFailedRetrySetsUpNoMoreTries() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        val tries = AtomicInteger()
        phone.runner.transport = object : SyncTransport {
            @Volatile var waitUntil = 0L
            override suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray {
                if (System.currentTimeMillis() < waitUntil) throw SyncWaitException("waiting")
                waitUntil = System.currentTimeMillis() + 300; tries.incrementAndGet(); throw java.io.IOException("made-up: away")
            }
            override fun waitMs(peer: SyncPeer): Long = (waitUntil - System.currentTimeMillis()).coerceAtLeast(0)
        }
        phone.albums.data["MPREb_never_goes"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        // The one retry comes after the 300 ms wait plus the slack; then nothing more, however long the device stays away.
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end && tries.get() < 2) Thread.sleep(20)
        assertEquals("the one retry", 2, tries.get())
        Thread.sleep(4 * (300 + SyncRunner.RETRY_SLACK_MS))
        assertEquals("no further tries", 2, tries.get())
    }

    /**
     * A16 retest on d5598115 (C): a cached phone's own tries can't reach the network. A try that failed with something
     * still to send sets up ONE background try; more failures don't, nor does the background try's own failure; only
     * after an exchange finished can the next failure set one up again. Nothing unsent: none.
     */
    /**
     * Review of round 4: in a process started for the background try, that try's failure and the retries it leaves
     * behind (which run after the worker returned) queue no further background try until an exchange finishes.
     */
    @Test
    fun aBackgroundTrysFailureQueuesNothingLaterInThatRun() {
        var queued = 0
        val b = BackgroundRetry { queued++ }
        b.inBackground = true
        b.failed()
        b.inBackground = false
        b.failed()
        assertEquals("nothing queued after a background failure", 0, queued)
        b.succeeded()
        b.failed()
        assertEquals("a failure after a finished exchange queues one", 1, queued)
        b.failed()
        assertEquals(1, queued)
    }

    /**
     * Likes off (signed in) in one run and back on in a later one: the store's likes missing here go back into the app
     * before the first scan, so none is read as unliked; while off, the kind isn't scanned at all.
     */
    @Test
    fun likesBackOnAfterARestartTakeInWhatTheStoreHoldsFirst() {
        val storage = MemorySyncStorage()
        var signedIn = false
        val likes = FakeRegisters(SyncKinds.LIKE)
        val first = SyncRunner(storage, listOf(likes), pairs(pcPeer), scope, likesGate = { !signedIn })
        likes.rows["madeup0001"] = """{"at":1}"""
        likes.rows["madeup0002"] = """{"at":2}"""
        first.engine()!!.scan()
        assertEquals(setOf("madeup0001", "madeup0002"), first.engine()!!.store.live(SyncKinds.LIKE).keys)
        // Signed in: the account's pull drops one, and likes another. Nothing of it is scanned.
        signedIn = true
        likes.rows.remove("madeup0001")
        likes.rows["madeup0003"] = """{"at":3}"""
        first.engine()!!.scan()
        assertEquals(setOf("madeup0001", "madeup0002"), first.engine()!!.store.live(SyncKinds.LIKE).keys)
        assertTrue(storage.flag(SyncRunner.LIKES_OFF))
        // A later start, signed out: the store's like comes back first, then the scan adds the new one and drops none.
        signedIn = false
        val second = SyncRunner(storage, listOf(likes), pairs(pcPeer), scope, likesGate = { !signedIn })
        second.engine()!!.scan()
        assertEquals(setOf("madeup0001", "madeup0002", "madeup0003"), likes.rows.keys)
        assertEquals(setOf("madeup0001", "madeup0002", "madeup0003"), second.engine()!!.store.live(SyncKinds.LIKE).keys)
        assertFalse(storage.flag(SyncRunner.LIKES_OFF))
        // From then on an unlike here is an unlike.
        likes.rows.remove("madeup0002")
        second.engine()!!.scan()
        assertEquals(setOf("madeup0001", "madeup0003"), second.engine()!!.store.live(SyncKinds.LIKE).keys)
    }

    /** Review of 7bfa0534 (1): likes off on the sign-in itself, with no use of the engine until signed out again. */
    @Test
    fun likesOffAtTheSignInKeepsWhatTheAccountDroppedFromGoingAsUnlikes() {
        val storage = MemorySyncStorage()
        var signedIn = false
        val likes = FakeRegisters(SyncKinds.LIKE)
        val runner = SyncRunner(storage, listOf(likes), pairs(pcPeer), scope, likesGate = { !signedIn })
        likes.rows["madeup0001"] = """{"at":1}"""
        runner.engine()!!.scan()
        // Signed in (likes off at once), the account's pull drops it, signed out: no engine in between.
        signedIn = true
        runner.likesOff()
        likes.rows.remove("madeup0001")
        signedIn = false
        runner.engine()!!.scan()
        assertEquals(setOf("madeup0001"), likes.rows.keys)
        assertEquals(setOf("madeup0001"), runner.engine()!!.store.live(SyncKinds.LIKE).keys)
    }

    /**
     * Review of af8a74a7 (1): a sign-in while the stored likes go back in (signed out) keeps likes off and the flag set,
     * so what the account's pull drops after it is never sent as an unlike.
     */
    @Test
    fun aSignInWhileTheLikesGoBackInKeepsLikesOff() {
        val storage = MemorySyncStorage()
        var signedIn = false
        val inner = FakeRegisters(SyncKinds.LIKE)
        lateinit var runner: SyncRunner
        var signInDuringTakeIn = false
        val likes = object : RegisterKind by inner {
            override fun applyIncoming(changed: Map<String, String?>) {
                inner.applyIncoming(changed)
                if (signInDuringTakeIn) { signInDuringTakeIn = false; signedIn = true; runner.likesOff() }
            }
        }
        runner = SyncRunner(storage, listOf(likes), pairs(pcPeer), scope, likesGate = { !signedIn })
        inner.rows["madeup0001"] = """{"at":1}"""
        runner.engine()!!.scan()
        // Signed in and out once (the account drops it), then signed in again just as the stored like goes back in.
        signedIn = true
        runner.likesOff()
        inner.rows.remove("madeup0001")
        signedIn = false
        signInDuringTakeIn = true
        runner.engine()
        assertTrue("likes stay off after a sign-in during the take-in", storage.flag(SyncRunner.LIKES_OFF))
        // The account's pull drops it again; signed out with no exchange between: no unlike.
        inner.rows.remove("madeup0001")
        signedIn = false
        runner.engine()!!.scan()
        assertEquals(setOf("madeup0001"), runner.engine()!!.store.live(SyncKinds.LIKE).keys)
        assertEquals(setOf("madeup0001"), inner.rows.keys)
    }

    /** Review of 7bfa0534 (4): likes that can't go back in are tried once per exchange, not at every use of the engine. */
    @Test
    fun takingTheLikesInIsTriedOncePerExchange() = runBlocking {
        val storage = MemorySyncStorage()
        var signedIn = false
        val inner = FakeRegisters(SyncKinds.LIKE)
        var tries = 0
        val likes = object : RegisterKind by inner {
            override fun applyIncoming(changed: Map<String, String?>) { tries++; inner.applyIncoming(changed) }
        }
        val runner = SyncRunner(storage, listOf(likes), pairs(pcPeer), scope, likesGate = { !signedIn })
        inner.rows["madeup0001"] = """{"at":1}"""
        runner.engine()!!.scan()
        signedIn = true
        runner.likesOff()
        inner.rows.remove("madeup0001")
        signedIn = false
        inner.failAlways = true
        repeat(5) { runner.engine() }
        assertEquals(1, tries)
        // Still off meanwhile: nothing reads as unliked.
        runner.engine()!!.scan()
        assertEquals(setOf("madeup0001"), runner.engine()!!.store.live(SyncKinds.LIKE).keys)
        // The next exchange tries again, once.
        runner.transport = SyncTransport { _, _ -> throw java.io.IOException("made-up: not reached") }
        runner.syncAll()
        assertEquals(2, tries)
        inner.failAlways = false
        runner.syncAll()
        assertEquals(setOf("madeup0001"), inner.rows.keys)
        assertFalse(storage.flag(SyncRunner.LIKES_OFF))
    }

    @Test
    fun aFailedTryWithSomethingUnsentSetsUpOneBackgroundTry() = runBlocking {
        val enqueued = AtomicInteger()
        val background = BackgroundRetry { enqueued.incrementAndGet() }
        val albums = MapKind(SyncKinds.ALBUM)
        val pc = Device(pcPeer, phonePeer)
        val phone = SyncRunner(MemorySyncStorage(), listOf(albums), pairs(pcPeer), scope, backgroundRetry = background)
        val wire = Wire(phonePeer) { pc.runner }.also { phone.transport = it }
        pc.runner.transport = Wire(pcPeer) { phone }
        wire.down = true
        albums.data["MPREb_one"] = "{}"
        assertEquals(0, phone.syncAll())
        assertEquals(1, enqueued.get())
        assertEquals(0, phone.syncAll())
        assertEquals("once per run of failures", 1, enqueued.get())
        // The background try itself fails: nothing more.
        background.inBackground = true
        assertEquals(0, phone.syncAll())
        background.inBackground = false
        assertEquals(1, enqueued.get())
        // It went through: the next failure with something unsent sets one up again.
        wire.down = false
        assertEquals(1, phone.syncAll())
        wire.down = true
        assertEquals(0, phone.syncAll())
        assertEquals("nothing unsent: none", 1, enqueued.get())
        albums.data["MPREb_two"] = "{}"
        assertEquals(0, phone.syncAll())
        assertEquals(2, enqueued.get())
    }

    @Test
    fun theRunnerIsTheSyncControl() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        val control: com.prism.music.sync.control.SyncControl = phone.runner
        assertEquals(listOf(pcPeer), control.pairedPeers.value)
        assertEquals(null, control.lastSynced(pcPeer))
        phone.albums.data["MPREb_one"] = "{}"
        // firstSync returns at once; the state follows it to Done, marked as the first sync, with what came in.
        pc.settings.data["accent"] = "i:3"
        control.firstSync(pcPeer)
        val done = kotlinx.coroutines.withTimeout(5_000) {
            control.state.first { it is com.prism.music.sync.control.SyncState.Done } as com.prism.music.sync.control.SyncState.Done
        }
        assertTrue(done.first)
        assertEquals(pcPeer, done.peer)
        assertEquals(setOf("MPREb_one"), pc.albums.data.keys)
        assertTrue((control.lastSynced(pcPeer) ?: 0) > 0)
        // The answering side knows when it last synced too.
        assertTrue((pc.runner.lastSynced(phonePeer) ?: 0) > 0)
        // Sync now runs off Wi-Fi as well (the listener asked).
        phone.albums.data["MPREb_two"] = "{}"
        control.syncNow()
        kotlinx.coroutines.withTimeout(5_000) { while ("MPREb_two" !in pc.albums.data) kotlinx.coroutines.delay(20) }
        // Forgetting: the pairing goes, and so does its last sync; nothing goes to it any more.
        control.forget(pcPeer)
        assertTrue(control.pairedPeers.value.isEmpty())
        assertEquals(null, control.lastSynced(pcPeer))
        phone.albums.data["MPREb_three"] = "{}"
        assertEquals(0, phone.runner.syncAll())
        assertFalse("MPREb_three" in pc.albums.data)
    }

    @Test
    fun metDevicesAreKeptWithTheirPairingAndForgotten() {
        val f = java.io.File.createTempFile("met", ".txt").apply { delete() }
        try {
            val met = MetPeers(f)
            met.add("dev-a", "pc", 1000)
            met.add("dev-b", "pc", 2000)
            met.add("dev-c", "tablet", 500)
            val again = MetPeers(f)
            assertTrue("dev-a" in again && "dev-c" in again)
            assertEquals(2000L, again.lastSynced("pc"))
            again.forget("pc")
            val third = MetPeers(f)
            assertFalse("dev-a" in third || "dev-b" in third)
            assertTrue("dev-c" in third)
            assertEquals(null, third.lastSynced("pc"))
        } finally {
            f.delete()
        }
    }

    // ------------------------------------------------------------------------------------------------ Fix round 2

    /** A store that takes its time to open (a big first open seeds every play), to see that nothing waits on it. */
    class SlowStorage(private val inner: MemorySyncStorage = MemorySyncStorage()) : SyncStorage by inner {
        val opening = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        override fun readSnapshot(): ByteArray? { opening.countDown(); release.await(); return inner.readSnapshot() }
        override fun openSnapshot(): java.io.InputStream? { opening.countDown(); release.await(); return inner.openSnapshot() }
    }

    @Test
    fun changedReturnsAtOnceWhileTheStoreOpens() {
        val slow = SlowStorage()
        val runner = SyncRunner(slow, listOf(MapKind(SyncKinds.ALBUM)), pairs(pcPeer), scope, debounceMs = 50)
        val opener = Thread { runner.engine() }.apply { start() }
        assertTrue(slow.opening.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val t0 = System.nanoTime()
        repeat(20) { runner.changed() }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("changed() waited ${ms} ms on the open", ms < 200)
        slow.release.countDown()
        opener.join(5_000)
    }

    @Test
    fun halfAKindGoneAtOnceIsHeldUntilSyncNow() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        repeat(12) { phone.albums.data["MPREb_$it"] = "{}" }
        phone.runner.syncAll()
        assertEquals(12, pc.albums.data.size)
        // Eight of twelve gone at once here (a file that read short): nothing goes, and the state says why.
        repeat(8) { phone.albums.data.remove("MPREb_$it") }
        phone.runner.syncAll()
        assertEquals(12, pc.albums.data.size)
        val held = phone.runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.MASS, held.reason)
        assertEquals(listOf(SyncKinds.ALBUM), held.kinds)
        // A few at a time is the listener's doing and goes as usual.
        phone.albums.data["MPREb_0"] = "{}"
        // "Sync now": the listener means it.
        phone.runner.syncAll(force = true)
        assertEquals(phone.albums.data.keys, pc.albums.data.keys)
        assertEquals(5, pc.albums.data.size)
    }

    /**
     * Review S-3: the guard per list. A playlist of 20 songs that reads back with 2 (a short read) sends no member
     * deletions until "Sync now"; a small list's edits, and the big list's other playlists, go as usual meanwhile.
     */
    @Test
    fun halfAListGoneAtOnceIsHeldUntilSyncNow() = runBlocking {
        val phoneLists = MapKind(SyncKinds.PLAYLIST)
        val phoneSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val pcLists = MapKind(SyncKinds.PLAYLIST)
        val pcSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneLists, phoneSongs), pairs(pcPeer), scope, debounceMs = 60_000)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcLists, pcSongs), pairs(phonePeer), scope, debounceMs = 60_000)
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        val big = (0 until 20).map { "song%07d".format(it) }
        phoneLists.data["prism:big"] = "{}"; phoneLists.data["prism:small"] = "{}"
        phoneSongs.data["prism:big"] = big
        phoneSongs.data["prism:small"] = listOf("songAAAAAAA", "songBBBBBBB", "songCCCCCCC")
        phone.syncAll()
        assertEquals(big, pcSongs.data["prism:big"])
        // The big list reads back with 2 of its 20; the small one loses 2 of 3 by the listener's hand.
        phoneSongs.data["prism:big"] = big.take(2)
        phoneSongs.data["prism:small"] = listOf("songAAAAAAA")
        phone.syncAll()
        assertEquals("no member deletions for the big list", big, pcSongs.data["prism:big"])
        assertEquals("a small list goes as usual", listOf("songAAAAAAA"), pcSongs.data["prism:small"])
        val held = phone.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.MASS, held.reason)
        assertEquals(listOf(SyncKinds.PLAYLIST_SONG), held.kinds)
        assertTrue(held.words.contains("playlists"))
        // Still held on the next ordinary sync.
        phone.syncAll()
        assertEquals(big, pcSongs.data["prism:big"])
        // "Sync now": the listener means it.
        phone.syncAll(force = true)
        assertEquals(big.take(2), pcSongs.data["prism:big"])
        assertTrue(phone.status.value is SyncStatus.Done)
    }

    /**
     * The per-list guard leaves a list's incoming members out of its count (0a7ebb57's rule): 30 songs on their way into
     * a list of 10 are not "30 of 40 gone" while the delivery reads the list.
     */
    @Test
    fun aListComingInIsNotGoneAtOnce() = runBlocking {
        val phoneLists = MapKind(SyncKinds.PLAYLIST)
        val phoneSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val pcLists = MapKind(SyncKinds.PLAYLIST)
        val pcSongs = ListOf(SyncKinds.PLAYLIST_SONG, SyncKinds.PLAYLIST)
        val pcLog = java.util.Collections.synchronizedList(ArrayList<String>())
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneLists, phoneSongs), pairs(pcPeer), scope, debounceMs = 60_000)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcLists, pcSongs), pairs(phonePeer), scope, debounceMs = 60_000, log = { pcLog += it })
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        val ten = (0 until 10).map { "song%07d".format(it) }
        phoneLists.data["prism:big"] = "{}"
        phoneSongs.data["prism:big"] = ten
        phone.syncAll()
        assertEquals(ten, pcSongs.data["prism:big"])
        val forty = ten + (10 until 40).map { "song%07d".format(it) }
        phoneSongs.data["prism:big"] = forty
        phone.syncAll()
        assertEquals(forty, pcSongs.data["prism:big"])
        assertTrue("logged: $pcLog", pcLog.none { "gone at once" in it })
        pc.syncAll()
        assertTrue(pc.status.value is SyncStatus.Done)
    }

    @Test
    fun aFirstExchangeYieldsHoweverItStarts() = runBlocking {
        // The computer yields (D3); the phone starts with an ordinary syncAll, not firstSync.
        val phoneSettings = MapKind(SyncKinds.SETTING)
        val pcSettings = MapKind(SyncKinds.SETTING)
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneSettings), pairs(pcPeer), scope)
        val pc = SyncRunner(MemorySyncStorage(), listOf(pcSettings), pairs(phonePeer), scope, firstSyncYields = true)
        phone.transport = Wire(phonePeer) { pc }
        pc.transport = Wire(pcPeer) { phone }
        phoneSettings.data["accent"] = "i:1"
        phone.engine()!!.scan()
        Thread.sleep(5)
        pcSettings.data["accent"] = "i:2"
        pc.engine()!!.scan()
        assertEquals(1, phone.syncAll())
        assertEquals("the phone's Look wins on the computer", "i:1", pcSettings.data["accent"])
        assertEquals("i:1", phoneSettings.data["accent"])
        // And the other way: a second computer starting the first exchange itself.
        val pc2Settings = MapKind(SyncKinds.SETTING)
        val pc2 = SyncRunner(MemorySyncStorage(), listOf(pc2Settings), pairs(phonePeer), scope, firstSyncYields = true)
        pc2.transport = Wire(pcPeer) { phone }
        Thread.sleep(5)
        pc2Settings.data["accent"] = "i:3"
        assertEquals(1, pc2.syncAll())
        assertEquals("i:1", pc2Settings.data["accent"])
    }

    @Test
    fun aChangeWrittenStraightToTheStoreGoesWithoutAScan() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.runner.syncAll()
        val scans = phone.albums.scans.get()
        // A play writes its own change; then an exchange with no scan of the app's stores.
        phone.runner.engine()!!.store.put(SyncKinds.ALBUM, "MPREb_direct", "{}")
        phone.runner.changed(scan = false)
        kotlinx.coroutines.withTimeout(5_000) { while ("MPREb_direct" !in pc.albums.data) kotlinx.coroutines.delay(20) }
        assertEquals(scans, phone.albums.scans.get())
        // Nothing new since: no exchange at all.
        val before = phone.wire.requests.get()
        assertEquals(0, phone.runner.syncAll(onlyIfChanged = true, scan = false))
        assertEquals(before, phone.wire.requests.get())
    }

    @Test
    fun anExchangeOutOfTimeSaysStillSyncingAndCarriesOn() = runBlocking {
        val phoneAlbums = MapKind(SyncKinds.ALBUM)
        val pcAlbums = MapKind(SyncKinds.ALBUM)
        lateinit var pc: SyncRunner
        val phone = SyncRunner(MemorySyncStorage(), listOf(phoneAlbums), pairs(pcPeer), scope, pageChanges = 3,
            exchangeTimeoutMs = 400, requestTimeoutMs = 300, carryOnMs = 50)
        pc = SyncRunner(MemorySyncStorage(), listOf(pcAlbums), pairs(phonePeer), scope, pageChanges = 3)
        // A slow link: each request takes 60 ms, so one exchange of 40 albums (14 pages) can't finish in 400 ms.
        phone.transport = SyncTransport { _, b -> kotlinx.coroutines.delay(60); pc.serve(phonePeer, b) }
        pc.transport = SyncTransport { _, b -> phone.serve(pcPeer, b) }
        repeat(40) { pcAlbums.data["MPREb_$it"] = "{}" }
        val seen = java.util.Collections.synchronizedList(ArrayList<com.prism.music.sync.control.SyncState>())
        val watch = scope.launch { phone.state.collect { seen += it } }
        phone.firstSync(pcPeer)
        kotlinx.coroutines.withTimeout(20_000) { while (phoneAlbums.data.size < 40) kotlinx.coroutines.delay(20) }
        kotlinx.coroutines.withTimeout(5_000) { phone.state.first { it is com.prism.music.sync.control.SyncState.Done } }
        watch.cancel()
        assertTrue("never 'didn't answer'", seen.none { it is com.prism.music.sync.control.SyncState.Failed })
        assertTrue((phone.status.value as SyncStatus.Done).peer == pcPeer)
    }

    @Test
    fun aResetStartsWithANewIdentityAndMeetsEveryoneAfresh() = runBlocking {
        val storage = MemorySyncStorage()
        val phoneAlbums = MapKind(SyncKinds.ALBUM)
        val phone = SyncRunner(storage, listOf(phoneAlbums), pairs(pcPeer), scope)
        val pc = Device(pcPeer, phonePeer)
        phone.transport = Wire(phonePeer) { pc.runner }
        pc.runner.transport = Wire(pcPeer) { phone }
        phoneAlbums.data["MPREb_one"] = "{}"
        phone.syncAll()
        val old = phone.deviceId
        // Another library was put in place here: the sync folder is wiped, as the desktop does after the swap.
        phone.reset { storage.snapshot = null; storage.clearLog() }
        phoneAlbums.data.clear()
        phoneAlbums.data["MPREb_two"] = "{}"
        assertTrue("a new identity", phone.deviceId != null && phone.deviceId != old)
        // The first exchange of the new identity only adds: nothing the old store had is deleted anywhere.
        phone.syncAll()
        assertEquals(setOf("MPREb_one", "MPREb_two"), pc.albums.data.keys)
        assertEquals(setOf("MPREb_one", "MPREb_two"), phoneAlbums.data.keys)
    }

    @Test
    fun aRefusalIsReadByItsReasonNotItsWords() {
        val r = SyncRefusedException.Reason.values()
        assertEquals(SyncFailure.FULL, SyncRunner.refusal(SyncRefusedException("made-up words", SyncRefusedException.Reason.STORE_FULL)))
        assertEquals(SyncFailure.TIMEOUT, SyncRunner.refusal(SyncRefusedException("made-up words", SyncRefusedException.Reason.TOO_MANY_PAGES)))
        // Words that once meant "full" don't, without the reason.
        assertEquals(SyncFailure.OTHER, SyncRunner.refusal(SyncRefusedException("the sync store is full of pages")))
        for (x in r) SyncRunner.refusal(SyncRefusedException("x", x))
    }

    @Test
    fun rowsThatDontFitTheStoreSayItIsFullInPlainWords() = runBlocking {
        val albums = MapKind(SyncKinds.ALBUM)
        val phone = SyncRunner(MemorySyncStorage(), listOf(albums), pairs(pcPeer), scope, limits = SyncLimits(maxStoreBytes = 40_000))
        val pc = Device(pcPeer, phonePeer)
        phone.transport = Wire(phonePeer) { pc.runner }
        pc.runner.transport = Wire(pcPeer) { phone }
        for (n in 1..100) albums.data["MPREb_made_up_$n"] = "\"" + "x".repeat(1_000) + "\""
        phone.syncAll()
        val held = phone.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.FULL, held.reason)
        assertEquals(SyncRunner.words(SyncFailure.FULL), held.words)
        // What fit went; nothing here was lost.
        assertTrue(pc.albums.data.size in 1..99)
        assertEquals(100, albums.data.size)
    }

    @Test
    fun aNewerPrismsChangeTooBigHereIsKeptAndSaidSo() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.albums.data["MPREb_one"] = "{}"
        phone.runner.syncAll()
        // The PC holds a change from a newer Prism's tablet, bigger than this build takes.
        val store = pc.runner.engine()!!.store
        val t = System.currentTimeMillis()
        val h = store.hello("tablet-key")
        store.apply(SyncBatch("tablet", listOf(Change(1, SyncKinds.ALBUM, "MPREb_big", Stamp(t, 0, "tablet"), "\"" + "x".repeat(3_000_000) + "\"")), mapOf("tablet" to 1L), answers = h.fingerprint()), "tablet-key")
        phone.runner.syncNow()
        val said = kotlinx.coroutines.withTimeout(10_000) {
            phone.runner.status.first { it is SyncStatus.Failed && it.reason == SyncFailure.NEWER_ITEMS }
        } as SyncStatus.Failed
        assertEquals(SyncRunner.words(SyncFailure.NEWER_ITEMS), said.words)
        assertFalse("not handed to the app", "MPREb_big" in phone.albums.data)
        assertNotNull("kept, to pass on", phone.runner.engine()!!.store.get(SyncKinds.ALBUM, "MPREb_big"))
        assertEquals(HeldReason.TOO_BIG_FOR_THIS_BUILD, phone.runner.engine()!!.heldItems().getValue(ItemKey(SyncKinds.ALBUM, "MPREb_big")).reason)
    }

    @Test
    fun aPlayHeldBackStaysOnScreenAfterAnExchange() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.runner.held(SyncFailure.FULL)
        phone.albums.data["MPREb_one"] = "{}"
        phone.runner.syncAll()
        assertEquals(SyncFailure.FULL, (phone.runner.status.value as SyncStatus.Failed).reason)
        assertTrue("MPREb_one" in pc.albums.data)
        phone.runner.release(SyncFailure.FULL)
        phone.albums.data["MPREb_two"] = "{}"
        phone.runner.syncAll()
        assertTrue(phone.runner.status.value is SyncStatus.Done)
    }

    @Test
    fun anItemTooBigToSyncStaysHereAndIsSaidSo() = runBlocking {
        val phone = Device(phonePeer, pcPeer)
        val pc = Device(pcPeer, phonePeer)
        pair(phone, pc)
        phone.albums.data["MPREb_one"] = "{}"
        phone.albums.data["MPREb_huge"] = "\"" + "x".repeat(1_100_000) + "\""
        phone.runner.syncAll()
        val said = phone.runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.TOO_BIG, said.reason)
        assertEquals(SyncRunner.words(SyncFailure.TOO_BIG), said.words)
        assertTrue("MPREb_one" in pc.albums.data)
        assertFalse("MPREb_huge" in pc.albums.data)
        assertTrue("stays here", "MPREb_huge" in phone.albums.data)
    }

    @Test
    fun anOlderFormatOnEitherSideSaysWhereToUpdate() = runBlocking {
        // This device asks in an older format: the other answers "older", and this one shows "update Prism here".
        val pc = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(phonePeer), scope)
        val ask = SyncRequest("made-up-phone", hello = SyncHello("made-up-phone", emptyMap(), protocol = SyncHello.PROTOCOL - 1))
        assertEquals(SyncRunner.ERR_OLDER, SyncRunner.decodeReply(pc.serve(phonePeer, SyncRunner.encode(ask))).error)
        val older = SyncTransport { _, _ -> SyncRunner.encode(SyncReply(error = SyncRunner.ERR_OLDER)) }
        val asker = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(pcPeer), scope, transport = older)
        assertFalse(asker.exchangeWith(pcPeer))
        assertEquals(SyncFailure.NEWER_PRISM, (asker.status.value as SyncStatus.Failed).reason)
        // The other device answers in an older format: update Prism over there.
        val oldHello = SyncTransport { _, _ -> SyncRunner.encode(SyncReply(hello = SyncHello("made-up-pc", emptyMap(), protocol = SyncHello.PROTOCOL - 1))) }
        val newer = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(pcPeer), scope, transport = oldHello)
        assertFalse(newer.exchangeWith(pcPeer))
        assertEquals(SyncFailure.OLDER_PRISM, (newer.status.value as SyncStatus.Failed).reason)
        // A page refused here as newer than this build reads: this device is the older one.
        assertEquals(SyncFailure.NEWER_PRISM, SyncRunner.refusal(SyncRefusedException("made-up", SyncRefusedException.Reason.NEWER_PROTOCOL)))
    }

    @Test
    fun noPairingKeyMeansNoExchange() = runBlocking {
        val pc = Device(pcPeer, phonePeer)
        // Marked as a sync device, but its key is gone: nothing is sent or taken without it.
        val keyless = object : com.prism.music.sync.control.SyncPairings by pairs(pcPeer) {
            override fun keyFor(id: String): String? = null
        }
        val albums = MapKind(SyncKinds.ALBUM).apply { data["MPREb_one"] = "{}" }
        val phone = SyncRunner(MemorySyncStorage(), listOf(albums), keyless, scope, transport = Wire(phonePeer) { pc.runner })
        assertFalse(phone.exchangeWith(pcPeer))
        assertEquals(SyncFailure.NOT_PAIRED, (phone.status.value as SyncStatus.Failed).reason)
        assertTrue(pc.albums.data.isEmpty())
    }

    /** The four ways a protocol mismatch ends: refused here or by the other device, on a newer or an older page. */
    @Test
    fun aProtocolRefusalNamesTheDeviceToUpdateWhicheverSideRefused() = runBlocking {
        val newerReason = SyncRefusedException.Reason.NEWER_PROTOCOL
        val olderReason = SyncRefusedException.Reason.OLDER_PROTOCOL
        // 1 and 2, refused HERE: the core's refusal of a page this device received.
        assertEquals(SyncFailure.NEWER_PRISM, SyncRunner.refusal(SyncRefusedException("made-up", newerReason)))
        assertEquals(SyncFailure.OLDER_PRISM, SyncRunner.refusal(SyncRefusedException("made-up", olderReason)))
        // The same from a real exchange: the other device's page is newer / older than this build.
        for ((protocol, said) in listOf(SyncHello.PROTOCOL + 1 to SyncFailure.NEWER_PRISM, SyncHello.PROTOCOL - 1 to SyncFailure.OLDER_PRISM)) {
            val other = SyncTransport { _, _ ->
                SyncRunner.encode(SyncReply(batch = SyncBatch("made-up-pc", emptyList(), emptyMap(), protocol = protocol), hello = SyncHello("made-up-pc", emptyMap())))
            }
            val runner = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(pcPeer), scope, transport = other)
            assertFalse(runner.exchangeWith(pcPeer))
            assertEquals("page protocol $protocol", said, (runner.status.value as SyncStatus.Failed).reason)
        }
        // 3 and 4, refused by the OTHER device on this one's page: its reply says so the other way round.
        assertEquals(SyncFailure.OLDER_PRISM, SyncRunner.failureOf(SyncRunner.errorFor(SyncRefusedException("made-up", newerReason))))
        assertEquals(SyncFailure.NEWER_PRISM, SyncRunner.failureOf(SyncRunner.errorFor(SyncRefusedException("made-up", olderReason))))
        // The same through serve and a real asker: a pushed page newer / older than the answerer reads.
        for ((protocol, said) in listOf(SyncHello.PROTOCOL + 1 to SyncFailure.OLDER_PRISM, SyncHello.PROTOCOL - 1 to SyncFailure.NEWER_PRISM)) {
            val pc = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(phonePeer), scope)
            val push = SyncRequest("made-up-phone", batch = SyncBatch("made-up-phone", emptyList(), emptyMap(), protocol = protocol))
            val error = SyncRunner.decodeReply(pc.serve(phonePeer, SyncRunner.encode(push))).error!!
            val asker = SyncRunner(MemorySyncStorage(), listOf(MapKind(SyncKinds.ALBUM)), pairs(pcPeer), scope,
                transport = SyncTransport { _, _ -> SyncRunner.encode(SyncReply(error = error)) })
            assertFalse(asker.exchangeWith(pcPeer))
            assertEquals("pushed protocol $protocol", said, (asker.status.value as SyncStatus.Failed).reason)
        }
        assertEquals("Update Prism on the other device to keep syncing.", SyncRunner.words(SyncFailure.OLDER_PRISM))
    }
}
