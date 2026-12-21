package desktop.player

import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList

/** W7: a network drop is waited out, as on the phone, instead of running through the queue and stopping. */
class NetworkWaitTest {
    /** A network the test takes away and gives back ([up]). [blind]: the check says it's there whatever happens. */
    private class Net(val files: Set<String> = emptySet(), val blind: Boolean = false) : PlayerNetwork {
        @Volatile var up = true
        /** As last looked at: a drop isn't known before somebody looks; its return is (the check runs on its own). */
        @Volatile private var known = true
        @Volatile var looks = 0
        override fun online(): Boolean { if (up) known = true; return blind || known }
        override fun lookNow(): Boolean { looks++; known = up; return blind || up }
        override fun lookAgain() { lookNow() }
        override fun noNetwork(e: Throwable) = desktop.offline.DesktopNetwork.noNetwork(e)
        override fun here(song: Song) = song.id in files
    }

    private class Opener(private val net: Net, private val inner: TrackOpener, private val dropAt: Long = Long.MAX_VALUE,
                         private val why: () -> Exception = { java.io.IOException("You're offline", UnknownHostException("www.youtube.com")) }) : TrackOpener {
        val opens = CopyOnWriteArrayList<String>()
        override fun open(song: Song, startMs: Long, key: Long): Track {
            opens += "${song.id}@$startMs"
            if (!net.up && !net.here(song)) throw why()
            val t = inner.open(song, startMs, key)
            if (net.here(song)) return t
            val d = t.decoder
            return Track(key, object : Decoder by d {
                override fun read(): PcmChunk? {
                    val c = d.read() ?: return null
                    if (!net.up && c.startFrame + c.frames > dropAt) throw UnknownHostException("rr1.googlevideo.com")
                    return c
                }
            }, "test")
        }
    }

    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    private fun player(opener: TrackOpener, net: Net, prefs: PlayerPrefs = PlayerPrefs()) =
        DesktopPlayer(opener, NullOutput(paced = true, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 100, tickMs = 50, watch = false,
            prefs = { prefs }, network = net, onlineWaitsMs = listOf(100, 200, 300), moveOnMs = 400).also { players += it }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun song(id: String, seconds: Int = 3) = Song(id, "Song $id", durationSec = seconds)
    private fun files(vararg ids: String, seconds: Double = 3.0) =
        PlayerTest.FileOpener(TestMedia.sine("netwait_$seconds", 48000, 0.0, seconds, "opus").let { f -> ids.associateWith { f } })

    /** The soak of 16 Dec: the Wi-Fi went for a minute, 14 songs failed in a row, and the music stayed stopped. */
    @Test fun aDropIsWaitedOutAndTheSongPlaysOn() {
        val net = Net().apply { up = false }
        val opener = Opener(net, files("a", "b", "c"))
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_500)
        assertEquals("still the same song", 0, p.state.value.index)
        assertTrue("still set to play", p.state.value.playing)
        assertEquals("opened once and tried twice more, then it waits", listOf("a@0", "a@0", "a@0"), opener.opens.toList())
        assertTrue("loading, not playing (its time isn't listening)", p.state.value.buffering)
        net.up = true
        await("it plays") { p.state.value.index == 0 && p.positionNow() > 200 }
        assertNull("the offline notice is gone", p.state.value.error)
        await("and the next one after it") { p.state.value.index == 1 && p.positionNow() > 200 }
    }

    @Test fun aDropMidSongGoesOnFromWhereItBrokeOff() {
        val net = Net()
        val opener = Opener(net, files("a", "b", seconds = 6.0), dropAt = 96_000)
        val p = player(opener, net)
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(song("a", 6), song("b", 6)))
        await("opened") { opener.opens.isNotEmpty() && p.state.value.format != null }
        net.up = false
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_000)
        assertEquals(0, p.state.value.index)
        assertTrue(p.state.value.playing)
        assertTrue("silent: loading, not playing (its time isn't listening)", p.state.value.buffering)
        net.up = true
        await("the next song") { p.state.value.index == 1 }
        p.pause()
        val from = opener.opens.last { it.startsWith("a@") }.substringAfter('@').toLong()
        assertTrue("went on from where it broke off, not the start ($from)", from in 1_500..2_100)
        assertTrue("none of it was left out (${cap.frames()} frames)", cap.frames() >= 6 * 48_000)
    }

    @Test fun offlineASongOnThisComputerTakesOver() {
        val net = Net(files = setOf("c")).apply { up = false }
        val opener = Opener(net, files("a", "b", "c"))
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b"), song("c")))
        await("the song kept here plays") { p.state.value.index == 2 && p.positionNow() > 200 }
        assertTrue("b wasn't tried", opener.opens.none { it.startsWith("b@") })
    }

    @Test fun pausedItStaysPausedAndReady() {
        val net = Net(files = setOf("b")).apply { up = false }
        val p = player(Opener(net, files("a", "b")), net)
        p.playQueue(listOf(song("a"), song("b")))
        p.pause()
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_000)
        assertEquals("no moving on while paused", 0, p.state.value.index)
        net.up = true
        await("ready") { p.state.value.format != null }
        Thread.sleep(300)
        assertTrue(!p.state.value.playing && p.positionNow() == 0L)
    }

    /** The network is said to be there, but this song's server never answers: a few waits, then skipped with the reason. */
    @Test fun withTheNetworkThereItIsSkippedAfterAFewWaits() {
        val net = Net(files = setOf("b"), blind = true).apply { up = false }
        val opener = Opener(net, files("a", "b"))
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b")))
        await("on to the next") { p.state.value.index == 1 && p.positionNow() > 100 }
        assertEquals("opened, two tries, three waits", 6, opener.opens.count { it.startsWith("a@") })
    }

    @Test fun aSeekWhileWaitingIsWhereItGoesOn() {
        val net = Net().apply { up = false }
        val opener = Opener(net, files("a", seconds = 6.0))
        val p = player(opener, net)
        p.playQueue(listOf(song("a", 6)))
        await("told it's offline") { p.state.value.error != null }
        p.seekTo(3_000)
        Thread.sleep(400)
        net.up = true
        await("plays from there") { p.positionNow() > 3_100 }
        assertEquals("a@3000", opener.opens.last())
    }

    /**
     * Offline, a song only an account can play fails with words of its own and no network error behind them
     * (StreamResolver's reason): the network is looked at before it's skipped.
     */
    @Test fun aFailureThatDoesNotSayOfflineIsWaitedOutToo() {
        val net = Net().apply { up = false }
        val opener = Opener(net, files("a", "b"), why = { com.prism.music.data.stream.StreamException("Couldn't load this track") })
        val p = player(opener, net)
        p.playQueue(listOf(song("a"), song("b")))
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_000)
        assertEquals(0, p.state.value.index)
        net.up = true
        await("it plays") { p.state.value.index == 0 && p.positionNow() > 200 }
    }

    /** With the network there, a song that isn't available is skipped without any wait. */
    @Test fun aSongThatIsNotAvailableIsSkippedAtOnce() {
        val net = Net()
        val opener = PlayerTest.FileOpener(mapOf("good" to TestMedia.sine("netwait_3.0", 48000, 0.0, 3.0, "opus"))).apply { failing = setOf("bad") }
        val p = player(opener, net)
        p.playQueue(listOf(song("bad"), song("good")))
        await("on to the next") { p.state.value.index == 1 && p.positionNow() > 100 }
        assertEquals(3, opener.opens.count { it.startsWith("bad@") })
    }

    /** The next song was ready to blend in when this one broke off: it waits its turn, and both are played. */
    @Test fun aDropWithACrossfadeReadyDoesNotCutTheSongShort() {
        val net = Net()
        val side = CrossfadePlayerTest.SideOpener(mapOf("a" to Triple(0.5f, 0f, 12.0), "b" to Triple(0f, 0.5f, 12.0)))
        val opener = Opener(net, side, dropAt = 7 * 48_000L)
        val mix = MixSettings(on = true, seconds = 3, auto = false, keepAlbums = false, curve = com.prism.music.data.prefs.CrossfadeCurve.EQUAL_POWER, skipBlend = false, light = false)
        val p = player(opener, net, PlayerPrefs(spatial = false, mix = mix))
        p.playQueue(listOf(song("a", 12), song("b", 12)))
        await("the next song is open") { opener.opens.any { it.startsWith("b@") } }
        Thread.sleep(150)
        net.up = false
        await("told it's offline") { p.state.value.error != null }
        Thread.sleep(1_500)
        assertEquals("still the song that broke off", 0, p.state.value.index)
        net.up = true
        await("the next one, in its turn") { p.state.value.index == 1 && p.positionNow() > 4_000 }
        val from = opener.opens.last { it.startsWith("a@") }.substringAfter('@').toLong()
        assertTrue("went on from where it broke off ($from)", from in 6_000..7_100)
        // Nothing of the wait is left over: the last song ends the queue.
        await("the end") { !p.state.value.playing }
    }

    /** Paused while a song that can't be played is about to be passed over: the next one waits paused. */
    @Test fun pausedBeforeASkipStaysPaused() {
        val net = Net()
        val opener = PlayerTest.FileOpener(mapOf("good" to TestMedia.sine("netwait_3.0", 48000, 0.0, 3.0, "opus"))).apply { failing = setOf("bad") }
        val p = DesktopPlayer(opener, NullOutput(paced = true, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 600, tickMs = 50, watch = false, network = net).also { players += it }
        p.playQueue(listOf(song("bad"), song("good")))
        await("the reason") { p.state.value.error != null }
        p.pause()
        await("on to the next") { p.state.value.index == 1 }
        Thread.sleep(700)
        assertTrue(!p.state.value.playing && p.positionNow() == 0L)
    }
}
