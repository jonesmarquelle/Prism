package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.stream.StreamException
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * The whole player (queue → opener → decks → engine → output) on test sound, at volume 0 into a clock-paced stand-in
 * output running 4× real time. What was played is checked from the mixed samples (a tap) and the player's state.
 */
class PlayerTest {
    /** Opens test files by song id; songs in [failing] can't be opened (as a song YouTube won't give). */
    class FileOpener(private val files: Map<String, File>) : TrackOpener {
        val opens = CopyOnWriteArrayList<String>()
        val forgets = CopyOnWriteArrayList<String>()
        @Volatile var failing: Set<String> = emptySet()
        /** Wraps each opened decoder (song id, how many times that song was opened before): a network drop and the like. */
        @Volatile var wrap: (String, Int, Decoder) -> Decoder = { _, _, d -> d }
        override fun open(song: Song, startMs: Long, key: Long): Track {
            val before = opens.count { it.startsWith("${song.id}@") }
            opens += "${song.id}@$startMs"
            if (song.id in failing) throw StreamException("This song isn't available")
            val d = Decoders.open(FileSource(files.getValue(song.id)))
            if (startMs > 0) d.seek(startMs * d.sampleRate / 1000)
            val w = wrap(song.id, before, d)
            return Track(key, w, "test ${d.codec}")
        }
        override fun forget(song: Song, refused: Boolean, unavailable: Boolean) { forgets += song.id }
    }

    /** Fails like a dropped connection: once a read would go past frame [failAfter], or on the first read after a seek. */
    class FailingDecoder(private val inner: Decoder, private val failAfter: Long = Long.MAX_VALUE, private val failAfterSeek: Boolean = false) : Decoder by inner {
        private var seeked = false
        override fun seek(frame: Long) { inner.seek(frame); seeked = true }
        override fun read(): PcmChunk? {
            if (failAfterSeek && seeked) throw java.io.IOException("connection reset")
            val c = inner.read() ?: return null
            if (c.startFrame + c.frames > failAfter) throw java.io.IOException("connection reset")
            return c
        }
    }

    /** Keeps every mixed frame, and which song and content time each block was. */
    class Capture(private val engine: AudioEngine) : SoundTap {
        val pcm = FloatArrayBuilder()
        val blocks = ArrayList<Triple<Int, Long, Double>>() // (frame offset, key, content µs)
        override fun onSound(data: FloatArray, frames: Int, rate: Int) = synchronized(this) {
            blocks += Triple(pcm.size / 2, engine.blockKey, engine.blockStartUs)
            pcm.add(data, frames * 2)
        }
        fun frames() = synchronized(this) { pcm.size / 2 }
        fun samples() = synchronized(this) { pcm.toArray() }
    }

    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    private fun player(opener: TrackOpener, output: AudioOutput = NullOutput(paced = true, speed = 4.0)) =
        DesktopPlayer(opener, output, initialVolume = 0f, skipAfterFailureMs = 300, tickMs = 50, watch = false).also { players += it }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 3) = Song(id, "Song $id", durationSec = seconds)

    /** Two halves of one continuous 440 Hz tone as two songs: played back to back they must be the tone, unbroken. */
    private fun gapless(codecA: String, rateA: Int, codecB: String, rateB: Int, joinTolerance: Double) {
        val a = TestMedia.sine("gap_${codecA}_a", rateA, 0.0, 2.0, codecA)
        val b = TestMedia.sine("gap_${codecB}_b", rateB, 2.0, 1.5, codecB)
        val p = player(FileOpener(mapOf("a" to a, "b" to b)))
        val cap = Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", 2), song("b", 2)))
        await("index 1") { p.state.value.index == 1 }
        await("the end") { !p.state.value.playing && p.state.value.index == 1 }
        val pcm = cap.samples()
        val frames = pcm.size / 2
        println("gapless $codecA@$rateA + $codecB@$rateB: $frames frames (want 168000)")
        assertEquals("$codecA + $codecB: no gap and no overlap means exactly 3.5 s", 168000.0, frames.toDouble(), 1.0)
        val join = 96000
        val err = Signal.maxSineError(pcm, 48000, 440.0, 0.0, join - 2400, join + 2400)
        val elsewhere = Signal.maxSineError(pcm, 48000, 440.0, 0.0, 24000, 48000)
        println("  tone error around the join $err, elsewhere $elsewhere")
        assertTrue("$codecA + $codecB: the tone breaks at the join (error $err)", err < joinTolerance)
        // The song shown changed when the second song was heard.
        val keys = cap.blocks.map { it.second }.distinct()
        assertEquals(2, keys.size)
        val switchAt = cap.blocks.first { it.second == keys[1] }.first
        assertEquals("the second song starts at frame", 96000.0, switchAt.toDouble(), 480.0)
        assertTrue(p.state.value.positionMs in 1400..1500)
    }

    @Test fun opusToOpusIsGapless() = gapless("opus", 48000, "opus", 48000, 0.03)
    @Test fun aacToAacIsGaplessThroughTheResampler() = gapless("aac", 44100, "aac", 44100, 0.03)
    /** Different rates: the first converter is drained and a new one starts; the join is still exact in time. */
    @Test fun opusToAacIsGapless() = gapless("opus", 48000, "aac", 44100, 0.1)

    @Test fun aSeekLandsOnTheRightSound() {
        val p = player(FileOpener(mapOf("c" to TestMedia.chirpWebm())))
        val cap = Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("c", 20)))
        await("playing") { p.positionNow() > 1000 }
        val from = cap.frames()
        p.seekTo(12_500)
        await("past the seek") { p.positionNow() in 13_000..19_000 }
        val after = synchronized(cap) { cap.blocks.filter { it.first >= from && it.third >= 12.4e6 } }
        val first = after.first()
        assertEquals("the first sound after the seek is at", 12.5e6, first.third, 21.0)
        // The chirp says the sound is that moment's sound.
        val pcm = cap.samples()
        val start = first.first
        val n = minOf(pcm.size / 2 - start, 48000)
        val probe = ChirpProbe(48000).apply { feed(pcm.copyOfRange(start * 2, (start + n) * 2), n, 12.5) }
        println("seek to 12.5 s: first block at ${first.third / 1e6} s, sound off by ${probe.maxError()} s; stats ${p.stats()}")
        assertTrue("sound off by ${probe.maxError()}", probe.maxError() < 0.004)
    }

    /** Previous restarts a song that has played more than 3 s, and goes to the one before within its first 3 s. */
    @Test fun previousRestartsAfterThreeSeconds() {
        val c = TestMedia.chirpWebm()
        val p = player(FileOpener(mapOf("a" to c, "b" to c)))
        p.playQueue(listOf(song("a", 20), song("b", 20)), startIndex = 1)
        await("4 s in") { p.positionNow() > 4000 }
        p.previous()
        await("restarted") { p.positionNow() < 1500 && p.state.value.positionMs < 1500 }
        assertEquals(1, p.state.value.index)
        p.previous()
        await("the song before") { p.state.value.index == 0 }
        assertEquals(0, p.state.value.index)
    }

    @Test fun repeatOneReplaysTheSong() {
        val a = TestMedia.sine("rep_a", 48000, 0.0, 1.0, "opus")
        val p = player(FileOpener(mapOf("a" to a, "b" to a)))
        val cap = Capture(p.engine).also { p.engine.taps += it }
        p.setRepeat(RepeatMode.ONE)
        p.playQueue(listOf(song("a", 1), song("b", 1)))
        await("two and a half plays") { cap.frames() > 120_000 }
        assertEquals(0, p.state.value.index)
        assertTrue(p.state.value.playing)
        // Each play joins the next exactly (the same song opened again, gaplessly).
        val keys = synchronized(cap) { cap.blocks.map { it.second }.distinct() }
        assertTrue("plays: $keys", keys.size >= 3)
    }

    /**
     * The play key (what the play history counts a new listen by, as the phone's media item transitions): one more for
     * another song, a song picked again and each round of Repeat one; the same for a seek or Previous back to the start.
     */
    @Test fun thePlayKeyMarksEachNewListen() {
        val c = TestMedia.chirpWebm()
        val p = player(FileOpener(mapOf("a" to c, "b" to c)))
        p.playQueue(listOf(song("a", 20), song("b", 20)))
        await("4 s in") { p.positionNow() > 4000 }
        val first = p.state.value.playKey
        p.previous()
        await("restarted") { p.positionNow() < 1500 && p.state.value.positionMs < 1500 }
        p.seekTo(2_500)
        await("seeked") { p.state.value.positionMs >= 2_500 }
        assertEquals("a seek or Previous to the start is the same listen", first, p.state.value.playKey)
        p.next()
        await("b") { p.state.value.index == 1 }
        assertEquals(first + 1, p.state.value.playKey)
        p.skipTo(1)
        await("b picked again") { p.state.value.playKey == first + 2 }

        val one = TestMedia.sine("key_a", 48000, 0.0, 1.0, "opus")
        val r = player(FileOpener(mapOf("a" to one)))
        r.setRepeat(RepeatMode.ONE)
        r.playQueue(listOf(song("a", 1)))
        await("playing") { r.state.value.playing && r.positionNow() > 100 }
        val round1 = r.state.value.playKey
        await("two more rounds") { r.state.value.playKey >= round1 + 2 }
        assertEquals(0, r.state.value.index)
    }

    @Test fun nextAndTheEndOfTheQueue() {
        val a = TestMedia.sine("end_a", 48000, 0.0, 1.0, "opus")
        val p = player(FileOpener(mapOf("a" to a, "b" to a)))
        p.playQueue(listOf(song("a", 1), song("b", 1)))
        await("playing") { p.positionNow() > 200 }
        p.next()
        await("b") { p.state.value.index == 1 }
        await("the end") { !p.state.value.playing }
        assertEquals(1, p.state.value.index)
        assertEquals(p.state.value.durationMs, p.state.value.positionMs)
        // Play again at the end starts the song over.
        p.play()
        await("again") { p.state.value.playing && p.positionNow() in 1..900 }
    }

    /** As Android: a song that won't play is tried again, then skipped with the reason, and the next one plays. */
    @Test fun aSongThatWontPlayIsSkippedWithTheReason() {
        val a = TestMedia.sine("err_a", 48000, 0.0, 2.0, "opus")
        val opener = FileOpener(mapOf("bad" to a, "good" to a)).apply { failing = setOf("bad") }
        val p = player(opener)
        p.playQueue(listOf(song("bad"), song("good")))
        await("the reason") { p.state.value.error != null }
        assertEquals("“Song bad”: This song isn't available. On to the next song.", p.state.value.error)
        await("the next song plays") { p.state.value.index == 1 && p.positionNow() > 300 }
        assertEquals(3, opener.opens.count { it.startsWith("bad@") }) // once, then two more tries
        assertEquals(2, opener.forgets.count { it == "bad" })
    }

    @Test fun theLastSongNotPlayingStopsWithTheReason() {
        val opener = FileOpener(emptyMap()).apply { failing = setOf("bad") }
        val p = player(opener)
        p.playQueue(listOf(song("bad")))
        await("the reason") { p.state.value.error != null && !p.state.value.playing }
        assertEquals("“Song bad”: This song isn't available. There's nothing after it in the queue.", p.state.value.error)
    }

    /**
     * A 403 mid-song, over HTTP like googlevideo: the link is looked up afresh (the resolver's invalidate(refused = true)
     * and resolve) and the song plays on from the same byte; nothing is lost or heard twice.
     */
    @Test fun a403MidSongIsLookedUpAgainAndPlaysOn() {
        val f = TestMedia.sine("http_a10", 48000, 0.0, 10.0, "opus")
        RangeServer(mapOf("a" to f)).use { server ->
            server.answer = { _, v, start -> if (v == "1" && start >= 150_000) 403 else null }
            val refreshes = CopyOnWriteArrayList<Int>()
            val http = OkHttpClient()
            val opener = object : TrackOpener {
                override fun open(song: Song, startMs: Long, key: Long): Track {
                    var v = 1
                    val src = HttpSource(http, object : LinkSource {
                        override fun current() = StreamLink(server.url("a", v))
                        override fun refresh(code: Int): StreamLink { refreshes += code; v++; return StreamLink(server.url("a", v), f.length()) }
                    }, aheadBytes = 16 * 1024)
                    val d = Decoders.open(src, "audio/webm")
                    if (startMs > 0) d.seek(startMs * 48)
                    return Track(key, d) { src.close() }
                }
            }
            val p = player(opener)
            val cap = Capture(p.engine).also { p.engine.taps += it }
            p.playQueue(listOf(song("a", 10)))
            await("the end") { !p.state.value.playing && cap.frames() > 0 }
            val pcm = cap.samples()
            println("403 mid-song: ${pcm.size / 2} frames, refreshes $refreshes, requests ${server.requests.map { "${it.version}:${it.start}:${it.code}" }}")
            assertEquals(listOf(403), refreshes.toList())
            assertTrue("the refused range was asked for", server.requests.any { it.code == 403 })
            assertEquals(480000, pcm.size / 2)
            assertTrue(Signal.maxSineError(pcm, 48000, 440.0, 0.0, 500, 479500) < 0.03)
            assertNull(p.state.value.error)
        }
    }

    /** The device went away mid-song: it's opened again and the song carries on from what was being heard. */
    @Test fun aLostOutputIsOpenedAgainAndPlaysOn() {
        val out = NullOutput(paced = true, speed = 4.0)
        val p = player(FileOpener(mapOf("c" to TestMedia.chirpWebm())), out)
        val cap = Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("c", 20)))
        await("3 s in") { p.positionNow() > 3000 }
        val before = p.positionNow()
        out.failNextWrite = IllegalStateException("device unplugged")
        await("opened again") { out.opens >= 2 }
        await("playing on") { p.positionNow() > before + 1000 }
        val resumed = synchronized(cap) { cap.blocks.filter { it.third / 1000 > before - 500 } }
        // After the reopen the sound went on from about where it was (not from the start, not a big jump).
        val jumps = resumed.zipWithNext().map { (x, y) -> (y.third - x.third) / 1000 }
        println("lost output: position $before ms, steps after ${jumps.filter { abs(it - 10) > 1 }}")
        assertTrue(jumps.all { it > -400 && it < 400 })
        assertEquals(1, p.engine.reopens)
    }

    @Test fun shuffleAndQueueEditsKeepPlaying() {
        val a = TestMedia.sine("q_a", 48000, 0.0, 1.0, "opus")
        val files = ('a'..'e').associate { it.toString() to a }
        val p = player(FileOpener(files))
        p.playQueue(listOf(song("a", 1), song("b", 1), song("c", 1)))
        p.setShuffle(true)
        p.playNext(listOf(song("d", 1)))
        p.addToQueue(listOf(song("e", 1)))
        await("d next") { p.state.value.queue.size == 5 }
        assertEquals("a", p.state.value.current?.id)
        val order = p.playOrder().map { p.state.value.queue[it].id }
        assertEquals("a", order[0]); assertEquals("d", order[1]); assertEquals("e", order.last())
        await("d plays") { p.state.value.current?.id == "d" }
    }

    @Test fun resumeInfoAndRestore() {
        val c = TestMedia.chirpWebm()
        val p = player(FileOpener(mapOf("a" to c, "b" to c)))
        p.playQueue(listOf(song("a", 20), song("b", 20)), startIndex = 1, startMs = 5000)
        await("6 s") { p.positionNow() > 6000 }
        p.pause()
        await("saved") { p.resumeInfo?.let { it.index == 1 && it.positionMs > 6000 } == true }
        val info = p.resumeInfo!!
        val q = player(FileOpener(mapOf("a" to c, "b" to c)))
        q.restore(info)
        await("restored") { q.state.value.index == 1 && q.state.value.queue.size == 2 }
        assertTrue(!q.state.value.playing)
        assertEquals(info.positionMs.toDouble(), q.state.value.positionMs.toDouble(), 50.0)
        q.play()
        await("plays from there") { q.positionNow() > info.positionMs + 300 }
    }

    /** Repeat all and every song refused: it stops with the reason after one round, not round and round forever. */
    @Test fun repeatAllStopsWhenEverySongFails() {
        val opener = FileOpener(emptyMap()).apply { failing = setOf("x", "y") }
        val p = player(opener)
        p.setRepeat(RepeatMode.ALL)
        p.playQueue(listOf(song("x"), song("y")))
        await("stopped", 10_000) { !p.state.value.playing && p.state.value.error != null }
        assertTrue(p.state.value.error!!.endsWith("There's nothing after it in the queue."))
        val opens = opener.opens.size
        Thread.sleep(1000)
        println("repeat all, all refused: opens ${opener.opens}")
        assertEquals("nothing opened after it stopped", opens, opener.opens.size)
        assertEquals(6, opens) // each song once and tried twice more
    }

    /** One song on repeat all that won't play: it doesn't reopen itself every 1.5 s. */
    @Test fun repeatAllOfOneFailingSongStops() {
        val opener = FileOpener(emptyMap()).apply { failing = setOf("x") }
        val p = player(opener)
        p.setRepeat(RepeatMode.ALL)
        p.playQueue(listOf(song("x")))
        await("stopped", 10_000) { !p.state.value.playing && p.state.value.error != null }
        Thread.sleep(1000)
        assertEquals(3, opener.opens.size)
    }

    /** A seek to the very end (or past it) ends the song like playing to the end does. */
    @Test fun aSeekToTheEndEndsTheSong() {
        val a = TestMedia.sine("seekend_a", 48000, 0.0, 3.0, "opus")
        val p = player(FileOpener(mapOf("a" to a)))
        p.playQueue(listOf(song("a")))
        await("playing") { p.positionNow() > 300 }
        p.seekTo(60_000)
        await("ended", 5_000) { !p.state.value.playing }
        assertEquals(0, p.state.value.index)
    }

    /** The last song drops mid-way and every try fails: it stops there, and Play opens it again from that point. */
    @Test fun playAfterTheLastSongFailedMidSongOpensItAgain() {
        val opener = FileOpener(mapOf("c" to TestMedia.chirpWebm()))
        val broken = java.util.concurrent.atomic.AtomicBoolean(true)
        opener.wrap = { _, _, d -> if (broken.get()) FailingDecoder(d, failAfter = 2 * 48000L) else d }
        val p = player(opener)
        p.playQueue(listOf(song("c", 20)))
        await("stopped", 10_000) { !p.state.value.playing && p.state.value.error != null }
        assertTrue(p.state.value.error!!.endsWith("There's nothing after it in the queue."))
        // Stopped at once: where it stands is what was heard (decoding had got further ahead).
        val at = p.state.value.positionMs
        println("stopped at $at ms; opens ${opener.opens}")
        assertTrue("stopped before the drop: $at", at in 1..2000)
        broken.set(false)
        p.play()
        await("plays on from there", 10_000) { p.state.value.playing && p.positionNow() > at + 500 }
        val last = opener.opens.last()
        assertEquals("opened again where it stopped: $last", at.toDouble(), last.substringAfter('@').toDouble(), 100.0)
    }

    /** A drop right after a seek: it's tried again from the seek's point, not from where decoding was before. */
    @Test fun aFailureRightAfterASeekRetriesFromTheSeek() {
        val opener = FileOpener(mapOf("c" to TestMedia.chirpWebm()))
        opener.wrap = { _, before, d -> if (before == 0) FailingDecoder(d, failAfterSeek = true) else d }
        val p = player(opener)
        p.playQueue(listOf(song("c", 20)))
        await("playing") { p.positionNow() > 1000 }
        p.seekTo(12_000)
        await("opened again") { opener.opens.size >= 2 }
        println("opens after a seek and a drop: ${opener.opens}")
        assertEquals("c@12000", opener.opens[1])
        await("plays on after 12 s") { p.positionNow() in 12_300..19_000 }
    }

    /**
     * The next song is already decoding behind the playing one (gapless) and is taken out of the queue: it isn't heard,
     * and the song after it plays.
     */
    @Test fun removingTheNextSongAfterTheDeckTookItSkipsIt() {
        val a = TestMedia.sine("rm_a", 48000, 0.0, 3.0, "opus")
        val p = player(FileOpener(mapOf("a" to a, "b" to a, "c" to a)))
        val cap = Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("a playing") { p.engine.decks[0].currentKey != null }
        val aKey = p.engine.decks[0].currentKey
        await("the deck took b") { p.engine.decks[0].currentKey.let { it != null && it != aKey } }
        assertEquals("a", p.state.value.current?.id)
        p.removeAt(1)
        await("c plays") { p.state.value.current?.id == "c" && p.positionNow() > 300 }
        val keys = synchronized(cap) { cap.blocks.map { it.second }.distinct() }
        println("heard keys $keys; queue ${p.state.value.queue.map { it.id }}")
        assertEquals("only a and c were heard", 2, keys.size)
    }

    /**
     * The deck took a short next song and decoded all of it; it's then taken out of the queue, and the song after it is
     * prepared. That one used to be taken behind the let-go song's sound, so the end of the playing song never came.
     */
    @Test fun removingAShortNextSongTheDeckFinishedStillPlaysOn() {
        val a = TestMedia.sine("rm2_a", 48000, 0.0, 3.0, "opus")
        val b = TestMedia.sine("rm2_b", 48000, 0.0, 0.3, "opus")
        val p = player(FileOpener(mapOf("a" to a, "b" to b, "c" to a)), NullOutput(paced = true, speed = 1.0))
        val cap = Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b", 1), song("c")))
        await("a playing") { p.engine.decks[0].currentKey != null }
        val aKey = p.engine.decks[0].currentKey
        await("the deck took b") { p.engine.decks[0].currentKey.let { it != null && it != aKey } }
        // The deck decodes 1.5 s ahead: b is decoded to its end once 0.3 s more of a has played.
        Thread.sleep(600)
        assertEquals("a", p.state.value.current?.id)
        p.removeAt(1)
        await("c plays", 10_000) { p.state.value.current?.id == "c" && p.positionNow() > 300 }
        val keys = synchronized(cap) { cap.blocks.map { it.second }.distinct() }
        assertEquals("only a and c were heard", 2, keys.size)
    }

    /** A queue where every song failed stopped; a new queue starts counting afresh and gets to its good song. */
    @Test fun aNewQueueAfterEverySongFailedTriesItsSongs() {
        val a = TestMedia.sine("fresh_a", 48000, 0.0, 2.0, "opus")
        val opener = FileOpener(mapOf("good" to a)).apply { failing = setOf("x", "y", "bad") }
        val p = player(opener)
        p.playQueue(listOf(song("x"), song("y")))
        await("stopped", 10_000) { !p.state.value.playing && p.state.value.error != null }
        p.playQueue(listOf(song("bad"), song("good")))
        await("the good song plays", 10_000) { p.state.value.current?.id == "good" && p.positionNow() > 300 }
    }
}
