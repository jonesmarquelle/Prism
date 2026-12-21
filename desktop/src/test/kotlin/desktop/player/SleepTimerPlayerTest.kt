package desktop.player

import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sleep timer's choices through the whole player (the phone's PlayerConnection.setSleepTimer and
 * setSleepEndOfSong), on test sound at volume 0 into a clock-paced stand-in output: "End of song" pauses at the next
 * song's start, a timer in minutes and "End of song" end each other, and turning the timer off mid-fade brings the
 * sound back.
 */
class SleepTimerPlayerTest {
    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    @Volatile private var prefs = PlayerPrefs()

    private fun player(files: Map<String, java.io.File>) = DesktopPlayer(
        PlayerTest.FileOpener(files), NullOutput(paced = true, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 300,
        tickMs = 50, watch = false, prefs = { prefs },
    ).also { players += it; assertEquals("tests are silent", 0f, it.engine.volume) }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 3) = Song(id, "Made-up $id", durationSec = seconds)

    private fun tone(name: String, seconds: Double = 3.0) = TestMedia.sine("sleep_$name", 48000, 0.0, seconds, "opus")

    @Test fun endOfSongPausesAtTheNextSongsStart() {
        val p = player(mapOf("a" to tone("a"), "b" to tone("b"), "c" to tone("c")))
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("playing") { p.state.value.playing && p.positionNow() > 200 }
        p.setSleepEndOfSong(true)
        await("set") { p.state.value.sleepEndOfSong }
        await("paused at the song's end") { !p.state.value.playing }
        val s = p.state.value
        assertEquals("on the next song, ready to play on", 1, s.index)
        assertTrue("at its start (${s.positionMs})", s.positionMs < 500)
        assertFalse("done: it doesn't pause again", s.sleepEndOfSong)
        // Play goes on from there as usual, through to the end of the queue.
        p.play()
        await("the next song plays") { p.state.value.playing && p.state.value.index == 1 && p.positionNow() > 200 }
        await("on into the third", 30_000) { p.state.value.index == 2 }
    }

    @Test fun aTimerInMinutesAndEndOfSongEndEachOther() {
        val p = player(mapOf("a" to tone("a", 20.0)))
        p.playQueue(listOf(song("a", 20)))
        await("playing") { p.state.value.playing }
        p.setSleepTimer(30)
        await("the timer is set") { p.state.value.sleepAtMs > 0 }
        val at = p.state.value.sleepAtMs
        val inMs = at - System.currentTimeMillis()
        assertTrue("about 30 minutes ahead ($inMs ms)", inMs in 29 * 60_000L..30 * 60_000L)
        p.setSleepEndOfSong(true)
        await("end of song instead") { p.state.value.sleepEndOfSong && p.state.value.sleepAtMs == 0L }
        p.setSleepTimer(15)
        await("15 minutes instead") { p.state.value.sleepAtMs > 0 && !p.state.value.sleepEndOfSong }
        p.setSleepTimer(0)
        await("off") { p.state.value.sleepAtMs == 0L && !p.state.value.sleepEndOfSong }
        Thread.sleep(300)
        assertTrue("still playing", p.state.value.playing)
    }

    @Test fun turningTheTimerOffMidFadeBringsTheSoundBack() {
        prefs = PlayerPrefs(sleepFadeSeconds = 4)
        val p = player(mapOf("a" to tone("a", 30.0)))
        p.playQueue(listOf(song("a", 30)))
        await("playing") { p.state.value.playing && p.positionNow() > 200 }
        p.sleepAfterMs(4_500)
        // The fade starts half a second in and takes four.
        await("fading", 8_000) { p.engine.fadeGain < 0.9f }
        p.setSleepTimer(0)
        await("full again") { p.engine.fadeGain == 1f }
        Thread.sleep(5_000)
        assertTrue("not paused by the old timer", p.state.value.playing)
        assertEquals(0L, p.state.value.sleepAtMs)
        assertEquals(1f, p.engine.fadeGain)
    }

    @Test fun endOfSongOnTheLastSongPausesAtItsEnd() {
        val p = player(mapOf("a" to tone("a")))
        p.playQueue(listOf(song("a")))
        await("playing") { p.state.value.playing }
        p.setSleepEndOfSong(true)
        await("paused") { !p.state.value.playing }
        assertFalse(p.state.value.sleepEndOfSong)
        assertEquals(0, p.state.value.index)
    }
}
