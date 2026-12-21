package desktop.player

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.data.prefs.TapSong
import com.prism.music.playback.SessionHeard
import desktop.player.DesktopPlayer.Companion.MuteStep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/**
 * The Playback and Sound & quality settings through the whole player (queue → opener → decks → engine → output), on
 * test sound at volume 0 into a clock-paced stand-in output running 4× real time. What was played is checked from the
 * mixed samples (a tap, before the volume) and the player's state.
 */
class PlayerSettingsTest {
    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    @Volatile private var prefs = PlayerPrefs()

    private fun player(
        files: Map<String, java.io.File>,
        loudness: LoudnessStore = LoudnessStore(null),
        youtube: (Song) -> Float? = { null },
        heard: SessionHeard? = null,
        opener: PlayerTest.FileOpener = PlayerTest.FileOpener(files),
        songForVideo: (Song) -> Song? = { null },
    ) = DesktopPlayer(
        opener, NullOutput(paced = true, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 300,
        tickMs = 50, watch = false, prefs = { prefs }, loudness = loudness, youtubeLoudness = youtube, heard = heard,
        songForVideo = songForVideo,
    ).also { players += it; assertEquals("tests are silent", 0f, it.engine.volume) }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 6, album: String? = null, explicit: Boolean = false) =
        Song(id, "Made-up $id", durationSec = seconds, album = album?.let { AlbumRef("Album $it", it) }, explicit = explicit)

    private fun tone(name: String, seconds: Double = 6.0) = TestMedia.sine("set_$name", 48000, 0.0, seconds, "opus")

    /** The left side's frequency over frames [from] until [to], by zero crossings. */
    private fun frequency(pcm: FloatArray, from: Int, to: Int): Double {
        var crossings = 0; var first = -1.0; var last = 0.0
        for (i in from + 1 until to) {
            val a = pcm[2 * (i - 1)]; val b = pcm[2 * i]
            if ((a < 0f) != (b < 0f)) { val at = i - 1 + a / (a - b).toDouble(); if (first < 0) first = at; last = at; crossings++ }
        }
        return (crossings - 1) / 2.0 / ((last - first) / 48000)
    }

    private fun playedThrough(p: DesktopPlayer) = await("the end") { !p.state.value.playing && p.state.value.durationMs > 0 && p.state.value.positionMs > 0 }

    // ------------------------------------------------------------ speed and pitch

    @Test fun theDefaultSpeedPlaysTheSongFaster() {
        prefs = PlayerPrefs(speed = 1.5f)
        val p = player(mapOf("a" to tone("speed")))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a")))
        await("playing at 1.5x") { p.state.value.playing && p.state.value.speed == 1.5f }
        playedThrough(p)
        val frames = cap.frames()
        println("6 s at 1.5x: $frames frames (want 192000), ended at ${p.state.value.positionMs} ms")
        assertEquals("6 s at 1.5x lasts 4 s", 192000.0, frames.toDouble(), 2400.0)
        assertEquals("the song's own end", 6000.0, p.state.value.positionMs.toDouble(), 120.0)
        val pcm = cap.samples()
        assertEquals("the pitch stays", 440.0, frequency(pcm, 24000, 168000), 1.5)
        // The content time runs at 1.5x the frames.
        val b = cap.blocks.filter { it.second == cap.blocks.first().second }
        val (f0, _, t0) = b[b.size / 4]; val (f1, _, t1) = b[b.size * 3 / 4]
        assertEquals(1.5, (t1 - t0) / 1e6 / ((f1 - f0) / 48000.0), 0.02)
    }

    /** Two halves of one tone as two songs at 1.5x: still one unbroken tone, a third shorter, the join where it should be. */
    @Test fun gaplessStaysGaplessAtSpeed() {
        prefs = PlayerPrefs(speed = 1.5f)
        val a = TestMedia.sine("gap_opus_a", 48000, 0.0, 2.0, "opus")
        val b = TestMedia.sine("gap_opus_b", 48000, 2.0, 1.5, "opus")
        val p = player(mapOf("a" to a, "b" to b))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", 2), song("b", 2)))
        await("the second song") { p.state.value.index == 1 }
        playedThrough(p)
        val pcm = cap.samples()
        assertEquals("3.5 s at 1.5x", 112000.0, (pcm.size / 2).toDouble(), 2.0)
        val keys = cap.blocks.map { it.second }.distinct()
        assertEquals(2, keys.size)
        val switchAt = cap.blocks.first { it.second == keys[1] }.first
        assertEquals("the second song is heard from 2 s / 1.5", 64000.0, switchAt.toDouble(), 480.0)
        // Unbroken: the tone's level holds through the join, and no sample jumps.
        var step = 0f
        for (i in 60000 until 68000) step = maxOf(step, abs(pcm[2 * i] - pcm[2 * (i - 1)]))
        val levels = (56000 until 72000 step 960).map { Signal.rms(pcm, it, it + 960) }
        println("gapless at 1.5x: biggest step $step, level ${levels.min()}..${levels.max()}")
        assertTrue("a click at the join ($step)", step < 0.045f)
        assertTrue("a dip at the join", levels.min() > 0.33)
        assertEquals("the pitch stays", 440.0, frequency(pcm, 56000, 72000), 2.0)
    }

    @Test fun pitchMovesTheToneNotTheLength() {
        prefs = PlayerPrefs(semitones = 12)
        val p = player(mapOf("a" to tone("pitch", 3.0)))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", 3)))
        playedThrough(p)
        assertEquals(144000.0, cap.frames().toDouble(), 2400.0)
        assertEquals("an octave up", 880.0, frequency(cap.samples(), 24000, 120000), 3.0)
        assertEquals("speed is still 1", 1f, p.state.value.speed)
    }

    @Test fun aSpeedChangedMidSongIsHeardAtOnceFromWhereItWas() {
        val p = player(mapOf("c" to TestMedia.chirpWebm()))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("c", 20)))
        await("playing") { p.positionNow() > 2000 }
        val before = p.positionNow()
        prefs = PlayerPrefs(speed = 2f)
        await("at 2x") { p.state.value.speed == 2f }
        val from = cap.frames()
        await("a second of sound after the change") { cap.frames() > from + 96000 }
        // No jump: the song carries on from where it was.
        val first = synchronized(cap) { cap.blocks.first { it.first >= from } }
        assertTrue("carries on from where it was (${first.third / 1000} ms, was $before ms)", abs(first.third / 1000 - before) < 1500)
        val late = synchronized(cap) { cap.blocks.filter { it.first >= from + 24000 } }
        val a = late.first(); val z = late.last()
        assertEquals("the song's time runs at 2x", 2.0, (z.third - a.third) / 1e6 / ((z.first - a.first) / 48000.0), 0.05)
        // The chirp says which moment is playing (its frequency is 200 + 5 t Hz): the sound is the moment the player
        // says. The probe takes a quarter-second window as 1x, so at 2x it reads up to an eighth of a second off.
        val probe = ChirpProbe(48000)
        val pcm = cap.samples()
        for (blk in late.chunked(25).map { it.first() }) {
            if (blk.first + 12000 > pcm.size / 2) break
            probe.feed(pcm.copyOfRange(blk.first * 2, (blk.first + 12000) * 2), 12000, blk.third / 1e6)
        }
        println("2x: the chirp's moment is ${probe.maxError()} s from the position at most")
        assertTrue("the chirp's moment matches the position (max error ${probe.maxError()} s)", probe.maxError() < 0.2)
    }

    @Test fun episodesAndLiveStayAtOneTimes() {
        prefs = PlayerPrefs(speed = 1.5f, semitones = 3)
        assertEquals(1.0 to 0, prefs.speedOf(song("e").copy(isEpisode = true)))
        assertEquals(1.0 to 0, prefs.speedOf(song("l").copy(isLive = true)))
        assertEquals(1.5 to 3, prefs.speedOf(song("s")))
        assertEquals("kept in range", 2.0 to 12, PlayerPrefs(speed = 3f, semitones = 20).speedOf(song("s")))
    }

    // ------------------------------------------------------------ skip silence

    @Test fun skipSilenceLeavesOutASongsSilentStartAndEnd() {
        val expr = "if(between(t,1,3),0.5*sin(2*PI*440*t),0)"
        val f = TestMedia.file("edges.webm", "-f", "lavfi", "-i", "aevalsrc='$expr|$expr':s=48000:d=4", "-c:a", "libopus", "-b:a", "160k")
        prefs = PlayerPrefs(skipSilence = true)
        val p = player(mapOf("s" to f))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("s", 4)))
        playedThrough(p)
        println("skip silence: ${cap.frames()} frames heard of 192000, first at ${cap.blocks.first().third / 1000} ms")
        assertEquals("only the 2 s of sound", 96000.0, cap.frames().toDouble(), 2400.0)
        assertEquals("it starts where the sound does", 1000.0, cap.blocks.first().third / 1000, 60.0)
    }

    // ------------------------------------------------------------ volume leveling

    /** The left side's RMS of what was heard of [key] from [fromSec] of it on. */
    private fun rmsOf(cap: PlayerTest.Capture, key: Long, fromSec: Double): Double {
        val pcm = cap.samples()
        val blocks = synchronized(cap) { cap.blocks.toList() }
        val start = blocks.first { it.second == key && it.third >= fromSec * 1e6 }.first
        val end = blocks.last { it.second == key }.first
        return Signal.rms(pcm, start, end)
    }

    private val fullRms = 0.5 / Math.sqrt(2.0)

    @Test fun aMeasuredSongIsLeveledToTheTarget() {
        prefs = PlayerPrefs(normalize = true, normalizeTarget = -14)
        val store = LoudnessStore(null).apply { putMeasured("a", Measured(-8f, -6f)) }
        val p = player(mapOf("a" to tone("level")), store)
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a")))
        playedThrough(p)
        val key = cap.blocks.first().second
        val rms = rmsOf(cap, key, 0.5)
        val db = 20 * Math.log10(rms / fullRms)
        println("measured -8 LUFS, target -14: heard at %.2f dB".format(db))
        assertEquals("6 dB down", -6.0, db, 0.15)
        assertEquals(10f.pow(-6f / 20f), p.engine.levelGain, 1e-3f)
    }

    @Test fun offOrAnotherTargetChangesTheGain() {
        for ((pr, want) in listOf(PlayerPrefs(normalize = false) to 0.0, PlayerPrefs(normalize = true, normalizeTarget = -10) to -2.0)) {
            // A store of its own each time: a song played through is measured, and the measurement replaces the made-up one.
            val store = LoudnessStore(null).apply { putMeasured("a", Measured(-8f, -6f)) }
            prefs = pr
            val p = player(mapOf("a" to tone("level2", 3.0)), store)
            val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
            p.playQueue(listOf(song("a", 3)))
            playedThrough(p)
            val db = 20 * Math.log10(rmsOf(cap, cap.blocks.first().second, 0.5) / fullRms)
            assertEquals("$pr", want, db, 0.15)
        }
    }

    @Test fun youtubesFigureTurnsALoudSongDown() {
        prefs = PlayerPrefs(normalize = true)
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val store = LoudnessStore(null)
        val p = player(mapOf("y" to tone("yt")), store, youtube = { asked += it.id; 4f })
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("y")))
        playedThrough(p)
        assertEquals(listOf("y"), asked.toList())
        assertEquals(4f, store.youtube("y"))
        val db = 20 * Math.log10(rmsOf(cap, cap.blocks.first().second, 1.0) / fullRms)
        assertEquals("YouTube says +4 dB: 4 dB down", -4.0, db, 0.2)
    }

    @Test fun anAlbumPlaysAtOneLevel() {
        val files = mapOf("a1" to tone("alb1", 2.0), "a2" to tone("alb2", 2.0))
        val songs = listOf(song("a1", 2, album = "alb"), song("a2", 2, album = "alb"))
        val src = QueueSource(QueueSource.Kind.ALBUM, "alb")
        for ((albums, want) in listOf(false to -2.0, true to -6.0)) {
            prefs = PlayerPrefs(normalize = true, normalizeAlbums = albums)
            val store = LoudnessStore(null).apply { putMeasured("a1", Measured(-8f, -6f)); putMeasured("a2", Measured(-12f, -6f)) }
            val p = player(files, store)
            val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
            p.playList(songs, 0, src)
            await("the second song") { p.state.value.index == 1 }
            playedThrough(p)
            val second = cap.blocks.map { it.second }.distinct().last()
            val db = 20 * Math.log10(rmsOf(cap, second, 0.3) / fullRms)
            println("albums as they are $albums: the quieter song at %.2f dB".format(db))
            assertEquals("albums as they are: $albums", want, db, 0.2)
        }
    }

    @Test fun aSongPlayedThroughIsMeasured() {
        prefs = PlayerPrefs(normalize = true)
        val store = LoudnessStore(null)
        val p = player(mapOf("m" to TestMedia.sine("set_meter", 48000, 0.0, 3.0, "opus")), store)
        p.playQueue(listOf(song("m", 3)))
        playedThrough(p)
        await("measured") { store.measured("m") != null }
        val m = store.measured("m")!!
        println("measured: ${m.lufs} LUFS, peak ${m.peakDb}")
        // A 440 Hz sine at 0.5 on both sides: -6.02 dB, and K-weighting is 0.69 dB lower at 440 Hz than at 1 kHz.
        assertEquals(-6.71, m.lufs.toDouble(), 0.2)
        assertEquals("Opus overshoots its peaks a little", -6.0, m.peakDb!!.toDouble(), 0.5)
    }

    // ------------------------------------------------------------ fades

    /** The peak of the left side over each [win] frames of [pcm]. */
    private fun peaks(pcm: FloatArray, from: Int, to: Int, win: Int) = (from until to - win + 1 step win).map { Signal.peak(pcm, it, it + win) }

    private fun lastSound(pcm: FloatArray): Int { var i = pcm.size / 2 - 1; while (i > 0 && abs(pcm[2 * i]) < 1e-6f && abs(pcm[2 * i + 1]) < 1e-6f) i--; return i }

    @Test fun pauseFadesOutAndPlayFadesIn() {
        prefs = PlayerPrefs(pauseFade = true)
        val p = player(mapOf("c" to TestMedia.chirpWebm()))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("c", 20)))
        await("playing") { p.positionNow() > 2000 }
        p.pause()
        await("shows paused at once") { !p.state.value.playing }
        await("the sound stopped") { !p.engine.isPlaying }
        assertEquals(0f, p.engine.fadeGain)
        val pcm = cap.samples()
        val end = lastSound(pcm)
        // The fade: a quarter of a second (11520 frames) from full down to nothing.
        val fade = peaks(pcm, end - 11520, end + 1, 1440)
        println("fade out: ${fade.map { "%.3f".format(it) }}")
        assertTrue("it starts at full (${fade.first()})", fade.first() > 0.35f)
        assertTrue("it ends at nothing (${fade.last()})", fade.last() < 0.02f)
        assertTrue("it goes down all the way", fade.zipWithNext().all { (a, b) -> b <= a + 0.02f })
        val pausedAt = cap.frames()
        p.play()
        await("sound again") { cap.frames() > pausedAt + 24000 }
        val again = cap.samples()
        val start = (pausedAt until again.size / 2).first { abs(again[2 * it]) > 1e-6f }
        val rise = peaks(again, start, start + 11520, 1440)
        println("fade in: ${rise.map { "%.3f".format(it) }}")
        assertTrue("it comes up from nothing (${rise.first()})", rise.first() < 0.1f)
        assertTrue("to full (${rise.last()})", rise.last() > 0.35f)
        assertEquals(1f, p.engine.fadeGain)
    }

    @Test fun withoutFadePauseStopsAtOnce() {
        prefs = PlayerPrefs(pauseFade = false)
        val p = player(mapOf("c" to TestMedia.chirpWebm()))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("c", 20)))
        await("playing") { p.positionNow() > 2000 }
        p.pause()
        await("the sound stopped") { !p.engine.isPlaying }
        Thread.sleep(100)
        val pcm = cap.samples()
        val end = lastSound(pcm)
        assertTrue("full to the last block", Signal.peak(pcm, end - 480, end + 1) > 0.35f)
    }

    @Test fun theSleepTimerFadesOutThenPauses() {
        prefs = PlayerPrefs(sleepFadeSeconds = 1)
        val p = player(mapOf("c" to TestMedia.chirpWebm()))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("c", 20)))
        await("playing") { p.positionNow() > 500 }
        p.sleepAfterMs(1200)
        await("the timer is set") { p.state.value.sleepAtMs > 0 }
        await("paused by the timer", 8_000) { !p.state.value.playing }
        assertEquals("the timer is done", 0L, p.state.value.sleepAtMs)
        val pcm = cap.samples()
        val end = lastSound(pcm)
        // A second of sound (48000 frames) going down to nothing.
        val fade = peaks(pcm, end - 48000, end + 1, 4800)
        println("sleep fade: ${fade.map { "%.3f".format(it) }}")
        assertTrue(fade.first() > 0.3f)
        assertTrue(fade.last() < 0.02f)
        assertTrue(fade.zipWithNext().all { (a, b) -> b <= a + 0.02f })
        // Play after it: full again at once.
        p.play()
        await("playing again") { p.state.value.playing && p.engine.fadeGain == 1f }
    }

    @Test fun volumeAtZeroPausesAndComingBackPlays() {
        // The rule itself (the player's volume stays 0 in tests: it is checked here, not by turning it up).
        assertEquals(MuteStep.PAUSE, DesktopPlayer.muteStep(0.5f, 0f, playing = true, pausedByMute = false))
        assertEquals(MuteStep.NONE, DesktopPlayer.muteStep(0.5f, 0f, playing = false, pausedByMute = false))
        assertEquals(MuteStep.PLAY, DesktopPlayer.muteStep(0f, 0.3f, playing = false, pausedByMute = true))
        assertEquals("a pause of your own stays", MuteStep.FORGET, DesktopPlayer.muteStep(0f, 0.3f, playing = false, pausedByMute = false))
        assertEquals("played by hand meanwhile", MuteStep.FORGET, DesktopPlayer.muteStep(0f, 0.3f, playing = true, pausedByMute = true))
        assertEquals(MuteStep.NONE, DesktopPlayer.muteStep(0f, 0f, playing = true, pausedByMute = false))
        // Through the player: at 0 already, setting 0 changes nothing.
        prefs = PlayerPrefs(pauseOnMute = true)
        val p = player(mapOf("a" to tone("mute", 3.0)))
        p.playQueue(listOf(song("a", 3)))
        await("playing") { p.positionNow() > 300 }
        p.setVolume(0f)
        Thread.sleep(150)
        assertTrue(p.state.value.playing)
    }

    // ------------------------------------------------------------ the queue

    private fun ids(p: DesktopPlayer) = p.state.value.queue.map { it.id }
    private fun files(vararg ids: String) = ids.associateWith { tone("q", 30.0) }

    @Test fun clickingASongCanKeepTheQueue() {
        prefs = PlayerPrefs(tapSong = TapSong.KEEPS_THE_QUEUE)
        val p = player(files("a", "b", "c", "x", "y"))
        p.playQueue(listOf(song("a", 30), song("b", 30), song("c", 30)))
        await("a") { p.state.value.current?.id == "a" }
        p.playTapped(listOf(song("x", 30), song("y", 30)), 0, QueueSource(QueueSource.Kind.PLAYLIST, "p"))
        await("x plays") { p.state.value.current?.id == "x" }
        assertEquals("x goes in next, the queue stays", listOf("a", "x", "b", "c"), ids(p))
        // As Prism comes: the list plays from it.
        prefs = PlayerPrefs()
        p.playTapped(listOf(song("x", 30), song("y", 30)), 1, QueueSource(QueueSource.Kind.PLAYLIST, "p"))
        await("y plays") { p.state.value.current?.id == "y" }
        assertEquals(listOf("x", "y"), ids(p))
    }

    @Test fun keepShuffleOnCarriesShuffleToTheNextList() {
        val list1 = listOf("a", "b", "c", "d").map { song(it, 30) }
        val list2 = listOf("e", "f", "g", "h").map { song(it, 30) }
        val p = player(files("a", "b", "c", "d", "e", "f", "g", "h"))
        p.playList(list1, 0, QueueSource(QueueSource.Kind.PLAYLIST, "one"))
        p.setShuffle(true)
        await("shuffled") { p.state.value.shuffle }
        p.playList(list2, 0, QueueSource(QueueSource.Kind.PLAYLIST, "two"))
        await("the new list") { p.state.value.current?.id == "e" }
        assertFalse("as Prism comes, a new list starts in order", p.state.value.shuffle)
        prefs = PlayerPrefs(keepShuffle = true)
        p.setShuffle(true)
        p.playList(list1, 2, QueueSource(QueueSource.Kind.PLAYLIST, "one"))
        await("c") { p.state.value.current?.id == "c" }
        assertTrue("kept on", p.state.value.shuffle)
        assertEquals("the song it starts on plays first", 2, p.playOrder().first())
        // A radio is left alone.
        p.playList(list2, 0, QueueSource(QueueSource.Kind.RADIO, "e"))
        await("e") { p.state.value.current?.id == "e" }
        assertFalse(p.state.value.shuffle)
        // Its own Shuffle shuffles whatever the setting.
        prefs = PlayerPrefs()
        p.playList(list1, 0, QueueSource(QueueSource.Kind.PLAYLIST, "one"), shuffle = true)
        await("shuffled by its button") { p.state.value.shuffle && p.state.value.queue.first().id == "a" }
    }

    @Test fun aPlayedSongClickedCanKeepTheShuffledOrder() {
        val list = listOf("a", "b", "c", "d", "e").map { song(it, 30) }
        val src = QueueSource(QueueSource.Kind.ALBUM, "al")
        prefs = PlayerPrefs(playedTap = PlayedTap.KEEP_ORDER)
        val p = player(files("a", "b", "c", "d", "e"))
        p.playList(list, 0, src, shuffle = true)
        await("shuffled") { p.state.value.shuffle && p.state.value.current != null }
        val order = p.playOrder()
        p.next(); p.next()
        await("third in the order") { p.state.value.index == order[2] }
        val firstPlayed = order[0]
        p.playTapped(list, firstPlayed, src)
        await("the first again") { p.state.value.index == firstPlayed }
        assertEquals("the order goes on as it was", order, p.playOrder())
        assertEquals("same queue", list.map { it.id }, ids(p))
    }

    @Test fun addToQueueNextInTheOrderAdded() {
        prefs = PlayerPrefs(addToQueue = AddToQueue.NEXT_IN_ORDER)
        val p = player(files("a", "b", "c", "x", "y"))
        p.playQueue(listOf(song("a", 30), song("b", 30), song("c", 30)))
        await("a") { p.state.value.current?.id == "a" }
        p.addToQueue(listOf(song("x", 30)))
        p.addToQueue(listOf(song("y", 30)))
        await("added") { p.state.value.queue.size == 5 }
        assertEquals("first added plays next, the next after it", listOf("a", "x", "y", "b", "c"), ids(p))
        // At the end, as Prism comes, but before Autoplay's songs.
        prefs = PlayerPrefs()
        p.addAutoplay(listOf(song("r1", 30), song("r2", 30)))
        p.addToQueue(listOf(song("z", 30)))
        await("all in") { p.state.value.queue.size == 8 }
        assertEquals(listOf("a", "x", "y", "b", "c", "z", "r1", "r2"), ids(p))
    }

    @Test fun explicitSongsAreSkipped() {
        prefs = PlayerPrefs(explicit = ExplicitContent.SKIP)
        val p = player(files("a", "b", "c", "x"))
        p.playQueue(listOf(song("a", 30), song("b", 30, explicit = true), song("c", 30)), 1)
        await("c plays instead") { p.state.value.current?.id == "c" }
        assertEquals(listOf("a", "c"), ids(p))
        assertNotNull("it says so", p.state.value.error)
        p.addToQueue(listOf(song("x", 30, explicit = true)))
        Thread.sleep(200)
        assertEquals("not added", listOf("a", "c"), ids(p))
        // Shown: plays as it is.
        prefs = PlayerPrefs()
        p.playQueue(listOf(song("a", 30), song("b", 30, explicit = true)), 1)
        await("b") { p.state.value.current?.id == "b" }
    }

    @Test fun aMusicVideoPlaysAsItsSongEverywhere() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val lookup: (Song) -> Song? = { v -> asked += v.id; if (v.id == "vid") song("aud", 30) else null }
        val files = mapOf("vid" to tone("q", 30.0), "aud" to tone("q", 30.0), "nosong" to tone("q", 30.0), "b" to tone("q", 30.0))
        prefs = PlayerPrefs(songsEverywhere = true)
        val opener = PlayerTest.FileOpener(files)
        val p = player(files, opener = opener, songForVideo = lookup)
        p.playQueue(listOf(song("vid", 30).copy(isVideo = true), song("nosong", 30).copy(isVideo = true), song("b", 30)))
        await("the song in the video's place") { p.state.value.current?.id == "aud" }
        assertTrue(opener.opens.any { it.startsWith("aud@") })
        assertTrue("the video itself isn't opened", opener.opens.none { it.startsWith("vid@") })
        p.next()
        await("a video with no song plays as it is") { p.state.value.current?.id == "nosong" && p.state.value.playing }
        // As Prism comes, videos play as themselves.
        prefs = PlayerPrefs()
        asked.clear()
        p.playQueue(listOf(song("vid", 30).copy(isVideo = true)))
        await("the video") { opener.opens.count { it.startsWith("vid@") } == 1 }
        assertTrue("the video isn't looked up ($asked)", "vid" !in asked)
    }

    @Test fun noRepeatsStartsARadioWithoutWhatWasHeard() {
        val heard = SessionHeard()
        prefs = PlayerPrefs(noRepeats = true)
        val names = (1..8).map { "r$it" }
        val p = player(files(*names.toTypedArray()), heard = heard)
        p.playQueue(listOf(song("r2", 30)))
        await("r2 heard") { heard.has(song("r2", 30)) }
        p.playList(names.map { song(it, 30) }, 0, QueueSource(QueueSource.Kind.RADIO, "r1"))
        await("the radio") { p.state.value.current?.id == "r1" }
        assertEquals("r2 was heard this session", names - "r2", ids(p))
    }
}
