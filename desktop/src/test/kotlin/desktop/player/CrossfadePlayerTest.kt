package desktop.player

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.CrossfadeCurve
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Crossfade in the player (milestone 5, B18): at a song's end, on skips ("Blend when I skip"), Performance mode's short
 * fade-out, and the gapless album rule. Each song is a steady level on one side (see [BlendEngineTest]), so where both
 * sides sound at once two songs are heard together. Volume 0 throughout.
 */
class CrossfadePlayerTest {
    /** Opens each song as a synthetic steady level: (left, right, seconds) by its id. */
    class SideOpener(private val songs: Map<String, Triple<Float, Float, Double>>) : TrackOpener {
        val opens = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun open(song: Song, startMs: Long, key: Long): Track {
            opens += "${song.id}@$startMs"
            val (l, r, s) = songs.getValue(song.id)
            val d = BlendEngineTest.SideDecoder((s * 48000).toLong(), l, r)
            if (startMs > 0) d.seek(startMs * 48)
            return Track(key, d, "test")
        }
        override fun forget(song: Song, refused: Boolean, unavailable: Boolean) {}
    }

    @Volatile private var prefs = PlayerPrefs(spatial = false)
    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    private var opener: SideOpener? = null

    private fun player(
        songs: Map<String, Triple<Float, Float, Double>>, singing: () -> Boolean = { false }, wrap: (TrackOpener) -> TrackOpener = { it },
        bufferFrames: Int = 4800,
    ) = DesktopPlayer(
        wrap(SideOpener(songs).also { opener = it }), NullOutput(paced = true, bufferFrames = bufferFrames, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 300,
        tickMs = 50, watch = false, prefs = { prefs }, singing = singing,
    ).also { players += it; assertEquals("tests are silent", 0f, it.engine.volume) }

    /** Opens through [inner], [delayMs] later for the songs in [slow], and fails for those in [broken]. */
    class SlowOpener(private val inner: TrackOpener, private val slow: Set<String> = emptySet(), private val delayMs: Long = 0,
                     private val broken: Set<String> = emptySet(), private val onFail: () -> Unit = {}) : TrackOpener {
        override fun open(song: Song, startMs: Long, key: Long): Track {
            if (song.id in broken) { onFail(); throw java.io.IOException("made-up failure") }
            if (song.id in slow) Thread.sleep(delayMs)
            return inner.open(song, startMs, key)
        }
        override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)
    }

    /** The first frame of the block where song [key] is at [us] or later, after frame [after]. */
    private fun frameAt(cap: PlayerTest.Capture, key: Long, us: Double, after: Int = 0): Int =
        synchronized(cap) { cap.blocks.first { it.first >= after && it.second == key && it.third >= us }.first }

    private fun await(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 32, album: String? = null) =
        Song(id, "Made-up $id", durationSec = seconds, album = album?.let { AlbumRef("Album $it", it) })

    private val left = Triple(0.5f, 0f, 32.0)
    private val right = Triple(0f, 0.5f, 32.0)

    /** Frames where both songs sound at once. */
    private fun together(pcm: FloatArray): IntRange? {
        var first = -1; var last = -1
        for (f in 0 until pcm.size / 2) if (pcm[2 * f] > 1e-4f && pcm[2 * f + 1] > 1e-4f) { if (first < 0) first = f; last = f }
        return if (first < 0) null else first..last
    }

    private fun mix(on: Boolean = true, seconds: Int = 3, keepAlbums: Boolean = false, skipBlend: Boolean = false, light: Boolean = false) =
        MixSettings(on = on, seconds = seconds, auto = false, keepAlbums = keepAlbums, curve = CrossfadeCurve.EQUAL_POWER, skipBlend = skipBlend, light = light)

    /**
     * Crossfade on, 3 s: the next song comes in 3 s before the end and the two are heard together for those 3 s (within a
     * block), equal power across; the queue moves on as it comes in. Two songs of one album blend when the album isn't
     * playing through (here a list of songs, "Keep an album's songs whole" off).
     */
    @Test fun aSongBlendsIntoTheNext() {
        prefs = PlayerPrefs(spatial = false, mix = mix())
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", album = "x"), song("b", album = "x")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(25_000)
        await("a blend planned at 29 s") { p.state.value.crossfadeAtMs == 29_000L }
        await("on the next song") { p.state.value.index == 1 }
        // Half a second past the blend's end, so the capture holds the 20 ms read after it (the capture trails the
        // player's position a little, more under a full suite's load).
        await("blended") { p.state.value.blendProgress < 0 && p.positionNow() > 3_500 }
        val pcm = cap.samples()
        val both = together(pcm) ?: throw AssertionError("the two songs were never heard together")
        val len = both.last - both.first + 1
        println("heard together for ${len * 1000 / 48000} ms")
        assertEquals("together for the blend's 3 s", 144_000.0, len.toDouble(), 960.0)
        // Equal power: half-way both at about 0.707 of full.
        val mid = (both.first + both.last) / 2
        assertEquals(0.5f * 0.7071f, pcm[2 * mid], 0.01f)
        assertEquals(0.5f * 0.7071f, pcm[2 * mid + 1], 0.01f)
        // And the outgoing song ends where its sound would have (the incoming one is full from then on).
        assertEquals(0.5f, pcm[2 * (both.last + 960) + 1], 1e-4f)
        assertEquals(null, p.state.value.mixWhy)
    }

    /** An album played through in order is gapless: no crossfade inside it, and the player says why. */
    @Test fun anAlbumPlayedThroughIsGapless() {
        prefs = PlayerPrefs(spatial = false, mix = mix())
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playList(listOf(song("a", album = "x"), song("b", album = "x")), 0, QueueSource(QueueSource.Kind.ALBUM, "x"), shuffle = false)
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(27_000)
        await("no blend: an album") { p.state.value.mixWhy == MixWhy.ALBUM }
        assertEquals(-1L, p.state.value.crossfadeAtMs)
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 1_000 }
        assertEquals("never heard together", null, together(cap.samples()))
    }

    /** "Keep an album's songs whole": two songs of one album don't cross wherever they meet. */
    @Test fun keepAlbumsKeepsThemWholeAnywhere() {
        prefs = PlayerPrefs(spatial = false, mix = mix(keepAlbums = true))
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", album = "x"), song("b", album = "x")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(27_000)
        await("no blend: an album") { p.state.value.mixWhy == MixWhy.ALBUM }
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 1_000 }
        assertEquals("never heard together", null, together(cap.samples()))
    }

    /** Songs under 30 s don't blend (the phone's rule), and say so. */
    @Test fun shortSongsDontBlend() {
        prefs = PlayerPrefs(spatial = false, mix = mix())
        val p = player(mapOf("a" to Triple(0.5f, 0f, 8.0), "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", 8), song("b")))
        await("no blend: short") { p.state.value.mixWhy == MixWhy.SHORT }
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 500 }
        assertEquals("never heard together", null, together(cap.samples()))
    }

    /**
     * "Blend when I skip" (Crossfade off): Next moves the queue at once, the song left plays on while the chosen one comes
     * in, held full for the first 35 % of the 6 s, and the two are heard together for those 6 s.
     */
    @Test fun aSkipBlends() {
        prefs = PlayerPrefs(spatial = false, mix = mix(on = false, skipBlend = true))
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 500 }
        p.next()
        await("on the chosen song at once", 2_000) { p.state.value.index == 1 }
        await("blending") { p.state.value.blendProgress >= 0 }
        await("blended") { p.state.value.blendProgress < 0 && p.engine.decks.count { it.currentKey != null } == 1 }
        await("a little after") { p.positionNow() > 6_500 }
        val pcm = cap.samples()
        val both = together(pcm) ?: throw AssertionError("the two songs were never heard together")
        val len = both.last - both.first + 1
        println("a skip: heard together for ${len * 1000 / 48000} ms")
        assertEquals("together for 6 s", 288_000.0, len.toDouble(), 960.0)
        val held = both.first + (0.3 * len).toInt()
        assertEquals("the song left is held full at first", 0.5f, pcm[2 * held], 1e-4f)
        assertTrue("the song left goes down after", pcm[2 * (both.first + (0.7 * len).toInt())] < 0.4f)
        assertEquals("the song left is let go", 0f, pcm[2 * (both.last + 960)], 1e-6f)
        // The chosen song opened at its start, once (no scan: no silence to skip).
        assertEquals(listOf("a@0", "b@0"), opener!!.opens.toList())
    }

    /** Performance mode: a skip fades the song out over 200 ms, then cuts; the two are never heard together. */
    @Test fun performanceModeFadesOutThenCuts() {
        prefs = PlayerPrefs(spatial = false, mix = mix(on = false, skipBlend = true, light = true))
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 500 }
        p.next()
        await("the next song heard") { p.state.value.index == 1 && p.positionNow() > 500 }
        val pcm = cap.samples()
        assertEquals("never heard together", null, together(pcm))
        val frames = pcm.size / 2
        assertTrue("faded, not cut: some of the song at part volume", (0 until frames).any { pcm[2 * it] in 0.05f..0.4f })
    }

    /** A skip during a skip's blend: a plain cut to the newest song (both it was blending stop there, as at a seek). */
    @Test fun aSecondSkipCutsToTheNewest() {
        prefs = PlayerPrefs(spatial = false, mix = mix(on = false, skipBlend = true))
        val p = player(mapOf("a" to left, "b" to right, "c" to Triple(0.2f, 0.2f, 32.0)))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("playing") { p.state.value.playing && p.positionNow() > 500 }
        p.next()
        await("blending") { p.state.value.blendProgress > 0.1f }
        p.next()
        await("on the newest") { p.state.value.index == 2 }
        await("it plays") { p.positionNow() > 1_000 && p.state.value.blendProgress < 0 }
        val pcm = cap.samples()
        val frames = pcm.size / 2
        // From c's first sound, only c: the same on both sides.
        val (_, cFrom) = synchronized(cap) { val k = cap.blocks.last().second; k to cap.blocks.first { it.second == k }.first }
        for (f in cFrom until frames) assertEquals("only the newest at frame ${f - cFrom}", pcm[2 * f], pcm[2 * f + 1], 1e-6f)
    }

    /** Crossfade off: songs join gaplessly as before, never together. */
    @Test fun offIsGaplessAsBefore() {
        prefs = PlayerPrefs(spatial = false)
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(29_000)
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 1_000 }
        val pcm = cap.samples()
        assertEquals(null, together(pcm))
        // Gapless: the last frame of a is followed by b's first.
        val lastA = (0 until pcm.size / 2).last { pcm[2 * it] > 0f }
        assertEquals(0.5f, pcm[2 * (lastA + 1) + 1], 1e-4f)
    }

    /** upcoming(n): the songs after the playing one in play order, Shuffle's when it's on (desktop/offline loads them ahead). */
    @Test fun upcomingFollowsThePlayOrder() {
        val ids = listOf("a", "b", "c", "d", "e")
        val p = player(ids.associateWith { left })
        p.playQueue(ids.map { song(it) })
        await("playing") { p.state.value.playing }
        assertEquals(listOf("b", "c"), p.upcoming(2).map { it.id })
        assertEquals(listOf("b", "c", "d", "e"), p.upcoming(10).map { it.id })
        assertEquals(emptyList<String>(), p.upcoming(0).map { it.id })
        p.setShuffle(true)
        await("shuffled") { p.state.value.shuffle }
        val order = p.playOrder()
        val after = order.drop(order.indexOf(p.state.value.index) + 1).map { ids[it] }
        assertEquals(after.take(3), p.upcoming(3).map { it.id })
    }

    /**
     * A seek in the middle of a blend stops it there: from the new place on, only the song sought in is heard (the song
     * it was leaving isn't let go over the new sound: what it had queued went with the flush, so it would come back as a burst).
     */
    @Test fun aSeekMidBlendCutsTheOutgoingSong() {
        prefs = PlayerPrefs(spatial = false, mix = mix(seconds = 8))
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(21_000)
        await("blending") { p.state.value.blendProgress > 0.3f }
        val bKey = p.engine.position()!!.first
        val before = cap.frames()
        p.seekTo(15_000)
        await("playing from 15 s") { p.positionNow() > 15_500 && p.state.value.blendProgress < 0 }
        val from = frameAt(cap, bKey, 14_999_000.0, before)
        val pcm = cap.samples()
        for (f in from until pcm.size / 2) assertEquals("only the song sought in, from its first frame (frame ${f - from})", 0f, pcm[2 * f], 1e-6f)
        assertEquals(0.5f, pcm[2 * (from + 2_000) + 1], 1e-4f)
    }

    /** The sound device opened again in the middle of a blend: it can't be kept in step, so the song heard goes on alone. */
    @Test fun aDeviceChangeMidBlendCutsItToo() {
        prefs = PlayerPrefs(spatial = false, mix = mix(seconds = 8))
        val p = player(mapOf("a" to left, "b" to right))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(21_000)
        await("blending") { p.state.value.blendProgress > 0.3f }
        val n0 = cap.frames()
        (p.engine.output as NullOutput).failNextWrite = java.io.IOException("made-up device gone")
        await("opened again") { p.engine.reopens > 0 }
        await("the blend let go") { p.state.value.blendProgress < 0 }
        val n = cap.frames()
        await("a while after") { cap.frames() > n + 48_000 }
        val pcm = cap.samples()
        // The song heard goes back to what was lost with the device: the first block of it after a jump back in its time.
        val restart = synchronized(cap) {
            val bs = cap.blocks.filter { it.first >= n0 }
            bs.zipWithNext().first { (x, y) -> y.second == x.second && y.third < x.third }.second.first
        }
        for (f in restart until pcm.size / 2) assertEquals("the song left isn't heard from there (frame ${f - restart})", 0f, pcm[2 * f], 1e-6f)
    }

    /** Casting (this player the silent clock, the speaker playing): songs join gaplessly, and a skip doesn't blend or fade. */
    @Test fun noBlendsWhileCasting() {
        prefs = PlayerPrefs(spatial = false, mix = mix(skipBlend = true))
        // c on the left like a: any two songs next to each other are on different sides.
        val p = player(mapOf("a" to left, "b" to right, "c" to left))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.setCastSilent(true)
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(26_000)
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 1_000 }
        assertEquals("no blend planned", -1L, p.state.value.crossfadeAtMs ?: -1L)
        p.next()
        await("on the third") { p.state.value.index == 2 && p.positionNow() > 1_000 }
        assertEquals("never two songs at once", null, together(cap.samples()))
        p.setCastSilent(false)
    }

    /** Singing along (Sing on): each song plays whole, no crossfade and no skip blend, as on the phone. */
    @Test fun noBlendsWhileSinging() {
        prefs = PlayerPrefs(spatial = false, mix = mix(skipBlend = true))
        val p = player(mapOf("a" to left, "b" to right, "c" to left), singing = { true })
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(26_000)
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 1_000 }
        p.next()
        await("on the third") { p.state.value.index == 2 && p.positionNow() > 1_000 }
        assertEquals("never two songs at once", null, together(cap.samples()))
    }

    /**
     * After a blend the song that came in is where it came in, not where the song before it was: the song after it isn't
     * opened until it's near its own end.
     */
    @Test fun theNextSongWaitsForItsTimeAfterABlend() {
        prefs = PlayerPrefs(spatial = false, mix = mix())
        // A device holding a second of sound: what's heard lags the blend's start by that much (several of the player's ticks).
        val p = player(mapOf("a" to left, "b" to right, "c" to Triple(0.2f, 0.2f, 32.0)), bufferFrames = 48_000)
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.seekTo(25_000)
        await("on the next song") { p.state.value.index == 1 }
        await("a few seconds into it") { p.positionNow() > 4_000 }
        assertTrue("the third song isn't opened 28 s before its time: ${opener!!.opens}", opener!!.opens.none { it.startsWith("c@") })
    }

    /**
     * "Blend when I skip" counts the chosen song as played once it's heard (history, "No repeats this session"), not at
     * the press while the song left still plays.
     */
    @Test fun aSkipBlendCountsThePlayWhenHeard() {
        prefs = PlayerPrefs(spatial = false, mix = mix(on = false, skipBlend = true))
        val p = player(mapOf("a" to left, "b" to right), wrap = { SlowOpener(it, slow = setOf("b"), delayMs = 600) })
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 500 }
        val key0 = p.state.value.playKey
        p.next()
        await("showing the chosen song") { p.state.value.index == 1 }
        Thread.sleep(200)
        assertEquals("not counted while the song left plays on", key0, p.state.value.playKey)
        assertTrue("and shown as loading meanwhile", p.state.value.buffering)
        await("heard") { !p.state.value.buffering && p.positionNow() > 300 }
        await("counted once heard") { p.state.value.playKey == key0 + 1 }
    }

    /** The chosen song of a skip blend can't open: the song left stops there, so the end of the queue is reached. */
    @Test fun aSkipBlendWhoseSongWontOpenLetsTheOldOneGo() {
        prefs = PlayerPrefs(spatial = false, mix = mix(on = false, skipBlend = true))
        var cap: PlayerTest.Capture? = null
        val failedAt = java.util.concurrent.atomic.AtomicInteger(-1)
        val p = player(mapOf("a" to left, "b" to right), wrap = { SlowOpener(it, broken = setOf("b")) { failedAt.compareAndSet(-1, cap!!.frames()) } })
        cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a"), song("b")))
        await("playing") { p.state.value.playing && p.positionNow() > 500 }
        p.next()
        await("failed") { failedAt.get() >= 0 }
        Thread.sleep(1_000)
        val pcm = cap.samples()
        val after = (failedAt.get() until pcm.size / 2).count { pcm[2 * it] != 0f }
        println("the song left heard for ${after * 1000 / 48_000} ms after the chosen one failed")
        // Let go at once (the next block or two), not after the try again and the skip's wait.
        assertTrue("the song left stops when the chosen one fails (${after * 1000 / 48_000} ms of it after)", after < 9_600)
    }
}
