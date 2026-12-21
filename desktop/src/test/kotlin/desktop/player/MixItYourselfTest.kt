package desktop.player

import com.prism.music.data.db.TransitionEntity
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.playback.Tempo
import com.prism.music.playback.Transition
import com.prism.music.playback.TransitionStyle
import desktop.ui.mix.TransitionEditing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mix it yourself (milestone 5, B21): the saved format, the editor's rules, Listen, and the player playing a saved transition. */
class MixItYourselfTest {
    /** The table as a list (the database's in the app). */
    class MemoryRows : TransitionBook.Rows {
        val rows = ArrayList<TransitionEntity>()
        override fun forPlaylist(playlistId: String) = synchronized(rows) { rows.filter { it.playlistId == playlistId } }
        override fun get(playlistId: String, from: String, to: String) = synchronized(rows) { rows.firstOrNull { it.playlistId == playlistId && it.fromId == from && it.toId == to } }
        override fun put(e: TransitionEntity) { synchronized(rows) { rows.removeAll { it.playlistId == e.playlistId && it.fromId == e.fromId && it.toId == e.toId }; rows += e } }
        override fun delete(playlistId: String, from: String, to: String) { synchronized(rows) { rows.removeAll { it.playlistId == playlistId && it.fromId == from && it.toId == to } } }
        override fun all() = synchronized(rows) { rows.toList() }
        override fun used(playlistId: String, from: String, to: String, at: Long) {
            synchronized(rows) { rows.replaceAll { if (it.playlistId == playlistId && it.fromId == from && it.toId == to) it.copy(usedAt = at) else it } }
        }
    }

    /** The phone's backup file of transitions (as its TransitionStore.exportJson writes it), made-up ids. */
    private val phoneFile = """{"rows":[{"playlistId":"PLmadeup1","fromId":"songAAAAAAA","toId":"songBBBBBBB","outMs":181500,"inMs":2250,"lengthMs":8000,"style":"bass_swap","snap":true,"changedAt":1765000000000},""" +
        """{"playlistId":"VLPLmadeup2","fromId":"songCCCCCCC","toId":"songDDDDDDD","outMs":200000,"inMs":0,"lengthMs":0,"style":"smooth","snap":false,"changedAt":1765000000001,"usedAt":1765000000500}]}"""

    @Test fun thePhonesFileRoundTrips() {
        val book = TransitionBook(MemoryRows()) { 1_765_000_009_999L }
        assertEquals(2, book.importJson(phoneFile))
        assertEquals(Transition(181_500, 2_250, 8_000, TransitionStyle.BASS_SWAP, snap = true), book.get("PLmadeup1", "songAAAAAAA", "songBBBBBBB"))
        // Known with or without "VL" (the phone keeps either).
        assertEquals(Transition(200_000, 0, 0, TransitionStyle.SMOOTH, false), book.cached("PLmadeup2", "songCCCCCCC", "songDDDDDDD"))
        // Written back the phone's way: the same file.
        assertEquals(phoneFile, book.exportJson())
    }

    @Test fun savedChangedAndReset() {
        var now = 1_000L
        val rows = MemoryRows()
        val book = TransitionBook(rows) { now }
        assertNull(book.cached("PL1", "a", "b"))
        book.save("PL1", "a", "b", Transition(100_000, 1_000, 6_000, TransitionStyle.ECHO_OUT))
        assertEquals(TransitionStyle.ECHO_OUT, book.cached("PL1", "a", "b")?.style)
        now = 2_000L
        book.save("PL1", "a", "b", Transition(100_000, 1_000, 12_000, TransitionStyle.GENTLE))
        assertEquals(12_000L, book.cached("PL1", "a", "b")?.lengthMs)
        assertEquals(2_000L, rows.rows.single().changedAt)
        assertEquals("not for another pair, or the other way round", null, book.cached("PL1", "b", "a"))
        book.reset("PL1", "a", "b")
        assertNull(book.cached("PL1", "a", "b"))
        assertTrue(rows.rows.isEmpty())
        // A style the phone no longer offers (or one this build doesn't know) plays as Automatic.
        book.importJson("""{"rows":[{"playlistId":"PL1","fromId":"a","toId":"b","outMs":1,"inMs":2,"lengthMs":3,"style":"made_up_style","snap":false,"changedAt":5}]}""")
        assertEquals(TransitionStyle.AUTOMATIC, book.cached("PL1", "a", "b")?.style)
    }

    @Test fun theEditorsRules() {
        // The handles stay in their 90 s and a second from the end.
        assertEquals(110_000L..199_000L, TransitionEditing.outRange(200_000))
        assertEquals(0L..90_000L, TransitionEditing.inRange(200_000))
        assertEquals(199_000L, TransitionEditing.placeOut(250_000, 200_000, null, snap = true))
        // Snapped to the nearest beat (120 BPM, beats from 250 ms).
        val t = Tempo(120.0, 6.0, 0, 200_000, 250, 250)
        assertEquals(0L, (TransitionEditing.placeOut(150_130, 200_000, t, snap = true) - 250) % 500)
        assertEquals(150_130L, TransitionEditing.placeOut(150_130, 200_000, t, snap = false))
        assertTrue(TransitionEditing.canSnap(t, t))
        assertTrue(!TransitionEditing.canSnap(t, null))
        // The mouse: the time under the pointer, and the wheel zooming around it.
        assertEquals(155_000L, TransitionEditing.msAt(500f, 1000f, 110_000L..200_000L))
        val inView = TransitionEditing.zoom(110_000L..200_000L, 155_000, -1f, 110_000L..200_000L)
        assertEquals("zoomed in", 72_000L, inView.last - inView.first)
        assertEquals("the point under the mouse stays put", 155_000L, TransitionEditing.msAt(500f, 1000f, inView))
        val out = TransitionEditing.zoom(inView, 155_000, 10f, 110_000L..200_000L)
        assertEquals("never wider than the window", 110_000L..200_000L, out)
        var close = inView
        repeat(40) { close = TransitionEditing.zoom(close, 155_000, -4f, 110_000L..200_000L) }
        assertEquals("never closer than 2 s", TransitionEditing.MIN_SPAN_MS, close.last - close.first)
        assertEquals("12.5 s", TransitionEditing.seconds(12_500))
        assertEquals("8 s", TransitionEditing.seconds(8_000))
        // The waveform: bars from the outline, the tallest 1.
        val wave = TransitionEditing.wave(FloatArray(100) { it / 100f }, 100_000, 50_000, 100_000, 10)!!
        assertEquals(10, wave.size)
        assertEquals(1f, wave.max(), 1e-6f)
        assertTrue(wave[0] < wave[9])
    }

    private val closers = ArrayList<AutoCloseable>()
    @After fun close() = closers.forEach { runCatching { it.close() } }

    private fun await(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 40) = Song(id, "Made-up $id", durationSec = seconds)

    /** Listen: the first song alone for 6 s, the two together for the overlap, the second alone for 6 s, then it stops. */
    @Test fun listenPlaysTheTransitionThenStops() {
        val opener = CrossfadePlayerTest.SideOpener(mapOf("a" to Triple(0.5f, 0f, 40.0), "b" to Triple(0f, 0.5f, 40.0)))
        var cap: PlayerTest.Capture? = null
        val preview = TransitionPreview(opener, { NullOutput(paced = true, speed = 4.0) }, { 0f }) { e ->
            assertEquals("silent", 0f, e.volume)
            cap = PlayerTest.Capture(e).also { e.taps += it }
        }.also { closers += it }
        preview.play(song("a"), song("b"), Transition(30_000, 2_000, 4_000, TransitionStyle.STRAIGHT), 40_000, 40_000, 0.0, CrossfadeCurve.EQUAL_POWER)
        await("playing") { preview.phase.value == TransitionPreview.Phase.PLAYING }
        await("stopped by itself") { preview.phase.value == TransitionPreview.Phase.IDLE }
        assertEquals("opened at the lead-in and where it comes in", listOf("a@24000", "b@2000"), opener.opens.toList())
        val pcm = cap!!.samples()
        val frames = pcm.size / 2
        val both = (0 until frames).filter { pcm[2 * it] > 1e-4f && pcm[2 * it + 1] > 1e-4f }
        println("Listen: ${frames * 1000 / 48000} ms, together ${both.size * 1000 / 48000} ms from ${both.first() * 1000 / 48000} ms")
        assertEquals("the first song alone for 6 s", 288_000.0, both.first().toDouble(), 960.0)
        assertEquals("together for the overlap", 192_000.0, both.size.toDouble(), 960.0)
        assertEquals("then the second alone for 6 s, to the frame", 288_000.0 + 192_000 + 288_000, frames.toDouble(), 1.0)
    }

    /** A playlist's pair with a transition of its own plays it, Crossfade off: from its point, for its overlap. */
    @Test fun aSavedTransitionPlaysInItsPlaylist() {
        val book = TransitionBook(MemoryRows())
        book.save("PLmine", "a", "b", Transition(32_000, 0, 3_000, TransitionStyle.STRAIGHT))
        val p = DesktopPlayer(
            CrossfadePlayerTest.SideOpener(mapOf("a" to Triple(0.5f, 0f, 40.0), "b" to Triple(0f, 0.5f, 40.0))), NullOutput(paced = true, speed = 4.0),
            initialVolume = 0f, tickMs = 50, watch = false, prefs = { PlayerPrefs(spatial = false) }, transitions = book,
        ).also { closers += it; assertEquals("tests are silent", 0f, it.engine.volume) }
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playList(listOf(song("a"), song("b")), 0, QueueSource(QueueSource.Kind.PLAYLIST, "PLmine"), shuffle = false)
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(28_000)
        await("its transition planned") { p.state.value.crossfadeAtMs == 32_000L }
        await("on the next song") { p.state.value.index == 1 }
        await("blended") { p.state.value.blendProgress < 0 && p.positionNow() > 4_000 }
        val pcm = cap.samples()
        val both = (0 until pcm.size / 2).count { pcm[2 * it] > 1e-4f && pcm[2 * it + 1] > 1e-4f }
        assertEquals("together for its 3 s", 144_000.0, both.toDouble(), 960.0)
    }

    /**
     * The player's thread never reads the database: with a reader of its own, a playlist's transitions are read there
     * and the player has none until they're in. A playlist known with and without "VL" is one playlist when saving,
     * resetting and marking a transition used.
     */
    @Test fun readOffThePlayersThreadAndBothIds() {
        val readOn = java.util.concurrent.CopyOnWriteArrayList<String>()
        val rows = object : TransitionBook.Rows by MemoryRows() {
            val inner = MemoryRows()
            override fun forPlaylist(playlistId: String) = inner.forPlaylist(playlistId).also { readOn += Thread.currentThread().name }
            override fun get(playlistId: String, from: String, to: String) = inner.get(playlistId, from, to)
            override fun put(e: TransitionEntity) = inner.put(e)
            override fun delete(playlistId: String, from: String, to: String) = inner.delete(playlistId, from, to)
            override fun used(playlistId: String, from: String, to: String, at: Long) = inner.used(playlistId, from, to, at)
            override fun all() = inner.all()
        }
        val reader = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "made-up-reader").apply { isDaemon = true } }
        try {
            rows.inner.put(TransitionEntity("VLPL9", "a", "b", 100_000, 0, 4_000, TransitionStyle.SMOOTH.key, false, 1, 0))
            val book = TransitionBook(rows, loadOn = reader) { 77L }
            assertNull("not read yet: none for now", book.cached("VLPL9", "a", "b"))
            await("read on its own thread") { book.cached("VLPL9", "a", "b") != null }
            assertTrue("only ever there: $readOn", readOn.all { it == "made-up-reader" })
            assertEquals("by the other id too, from memory", TransitionStyle.SMOOTH, book.cached("PL9", "a", "b")?.style)
            // Saved under the id without "VL" while the playlist was read with it: what's in memory follows.
            book.save("PL9", "a", "b", Transition(110_000, 0, 6_000, TransitionStyle.ECHO_OUT))
            assertEquals(TransitionStyle.ECHO_OUT, book.cached("VLPL9", "a", "b")?.style)
            book.used("PL9", "a", "b")
            assertTrue("marked used where it's kept", rows.inner.all().all { it.usedAt == 77L })
            book.reset("VLPL9", "a", "b")
            assertNull(book.cached("PL9", "a", "b"))
        } finally { reader.shutdownNow() }
    }

    /**
     * A saved quick blend (200 ms, over before it's heard) into the next song: the song that came in is at its start, not
     * where the one before it was, so the song after it isn't opened at once (the device holds a second of sound, so
     * what's heard lags the blend).
     */
    @Test fun afterAQuickBlendTheSongAfterWaitsForItsTime() {
        val book = TransitionBook(MemoryRows())
        book.save("PLmine", "a", "b", Transition(30_000, 0, 200, TransitionStyle.STRAIGHT))
        val opener = CrossfadePlayerTest.SideOpener(mapOf("a" to Triple(0.5f, 0f, 40.0), "b" to Triple(0f, 0.5f, 40.0), "c" to Triple(0.5f, 0f, 40.0)))
        val p = DesktopPlayer(
            opener, NullOutput(paced = true, bufferFrames = 48_000, speed = 4.0),
            initialVolume = 0f, tickMs = 50, watch = false, prefs = { PlayerPrefs(spatial = false) }, transitions = book,
        ).also { closers += it; assertEquals("tests are silent", 0f, it.engine.volume) }
        p.playList(listOf(song("a"), song("b"), song("c")), 0, QueueSource(QueueSource.Kind.PLAYLIST, "PLmine"), shuffle = false)
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(27_000)
        await("on the next song") { p.state.value.index == 1 }
        await("a few seconds into it") { p.positionNow() > 4_000 }
        assertTrue("the third song isn't opened 35 s before its time: ${opener.opens}", opener.opens.none { it.startsWith("c@") })
    }
}
