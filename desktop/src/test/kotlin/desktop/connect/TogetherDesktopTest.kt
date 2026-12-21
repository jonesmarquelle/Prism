package desktop.connect

import com.prism.music.R
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.together.Link
import com.prism.music.playback.together.Msg
import com.prism.music.tr
import desktop.player.PlayerState
import desktop.ui.debug.FakePlayer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections

/**
 * B41: Listen Together between computers, and with phones, over the phone's own protocol ([Msg], [Link]) on
 * 127.0.0.1 only. Players are the fake one (no sound), volume 0.
 */
class TogetherDesktopTest {
    private fun song(id: Char, title: String) = Song(id.toString().repeat(11), title, listOf(ArtistRef("Test Artist")), durationSec = 200)
    private val songs = listOf(song('a', "First made-up song"), song('b', "Second made-up song"), song('c', "Third made-up song"))
    private val loopback = InetAddress.getLoopbackAddress() as Inet4Address
    private val closeables = ArrayList<AutoCloseable>()

    private val hostPlayer = FakePlayer(PlayerState(queue = songs, index = 0, playing = true, positionMs = 10_000, volume = 0f))
    private val guestPlayer = FakePlayer(PlayerState(volume = 0f))

    private fun together(player: FakePlayer, name: String, finder: ServiceFinder? = null, loopbackOk: Boolean = true) =
        DesktopTogether(
            player, { name }, home = { NetworkCard.Home(loopback, 8) }, finder = { finder }, allowLoopback = loopbackOk,
            port = 0, wrongDelayMs = 10, retryMs = 50,
        ).also { closeables += it }

    @After fun tearDown() { closeables.reversed().forEach { runCatching { it.close() } } }

    private fun soon(what: String = "it", ms: Long = 6_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!ok()) { check(System.currentTimeMillis() < until) { "timed out waiting for $what" }; Thread.sleep(10) }
    }

    private fun hosting(t: DesktopTogether) = t.state.value as TogetherState.Hosting

    private fun events(t: DesktopTogether): MutableList<String> {
        val list = Collections.synchronizedList(ArrayList<String>())
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        scope.launchCollect(t, list)
        closeables += AutoCloseable { scope.cancel() }
        return list
    }

    @Test fun aComputerHostsAndAnotherPlaysAlongInStep() = runBlocking {
        val host = together(hostPlayer, "Sam")
        val guest = together(guestPlayer, "Alex")
        val heard = events(host)
        assertTrue(host.host())
        val h = hosting(host)
        assertEquals(4, h.code.length)
        assertEquals("127.0.0.1", h.address)

        assertNull(guest.join("127.0.0.1", h.port, h.code, "Sam"))
        soon("the guest to play along") { guestPlayer.state.value.current?.id == songs[0].id }
        assertEquals(songs.map { it.id }, guestPlayer.state.value.queue.map { it.id })
        assertTrue(guestPlayer.state.value.playing)
        assertTrue(guestPlayer.state.value.positionMs >= 10_000)
        soon("the host to list the guest") { hosting(host).guests == listOf("Alex") }
        soon("the join news") { heard.contains(tr(R.string.joined, "Alex")) }
        val g = guest.state.value as TogetherState.Guest
        assertEquals("Sam", g.hostName)

        // The host pauses, then skips: the guest follows.
        hostPlayer.pause()
        soon("the guest to pause") { !guestPlayer.state.value.playing }
        hostPlayer.play(); hostPlayer.next()
        soon("the guest to move on") { guestPlayer.state.value.current?.id == songs[1].id }
        assertTrue(guestPlayer.state.value.playing)
    }

    @Test fun aGuestAddsSongsAndControlsOnlyWhenAllowed() = runBlocking {
        val host = together(hostPlayer, "Sam")
        val guest = together(guestPlayer, "Alex")
        val heard = events(host)
        host.host()
        val h = hosting(host)
        assertNull(guest.join("127.0.0.1", h.port, h.code, "Sam"))
        soon("the guest to be in") { hosting(host).guests.size == 1 }

        val extra = song('d', "Fourth made-up song")
        guest.suggest(extra, next = true)
        soon("the song in the host's queue") { hostPlayer.state.value.queue.getOrNull(1)?.id == extra.id }
        soon("the news") { heard.contains(tr(R.string.added_2, "Alex", extra.title)) }
        // Not a YouTube id: never reaches the queue.
        guest.suggest(Song("../../etc", "Made-up bad song", emptyList()), next = false)
        Thread.sleep(300)
        assertFalse(hostPlayer.state.value.queue.any { it.id == "../../etc" })

        guest.control("pause")
        Thread.sleep(400)
        assertTrue("guests can't control until the host says so", hostPlayer.state.value.playing)
        host.setGuestsControl(true)
        guest.control("pause")
        soon("the host to pause") { !hostPlayer.state.value.playing }
    }

    @Test fun aGuestWhoGoesTheirOwnWayStopsBeingSteeredUntilResync() = runBlocking {
        val host = together(hostPlayer, "Sam")
        val guest = together(guestPlayer, "Alex")
        host.host()
        val h = hosting(host)
        guest.join("127.0.0.1", h.port, h.code, "Sam")
        soon("the guest to play along") { guestPlayer.state.value.current?.id == songs[0].id }
        // Past the phone's grace after a step (a pause within it is taken for the step still landing), the listener pauses.
        Thread.sleep(2_600)
        guestPlayer.pause()
        soon("out of step", ms = 9_000) { (guest.state.value as? TogetherState.Guest)?.inSync == false }
        assertFalse("not steered while out of step", guestPlayer.state.value.playing)
        guest.resync()
        soon("back in step") { guestPlayer.state.value.playing && (guest.state.value as TogetherState.Guest).inSync }

        guest.setListenHere(false)
        assertFalse((guest.state.value as TogetherState.Guest).listenHere)
    }

    @Test fun leavingAndEndingAreHeardOnBothSides() = runBlocking {
        val host = together(hostPlayer, "Sam")
        val guest = together(guestPlayer, "Alex")
        val hostHeard = events(host)
        val guestHeard = events(guest)
        host.host()
        var h = hosting(host)
        guest.join("127.0.0.1", h.port, h.code, "Sam")
        soon("in") { hosting(host).guests.size == 1 }
        guest.leave()
        assertEquals(TogetherState.Idle, guest.state.value)
        soon("the host to see them go") { hosting(host).guests.isEmpty() && hostHeard.contains(tr(R.string.left_2, "Alex")) }

        h = hosting(host)
        guest.join("127.0.0.1", h.port, h.code, "Sam")
        soon("in again") { hosting(host).guests.size == 1 }
        host.leave()
        assertEquals(TogetherState.Idle, host.state.value)
        soon("the guest told it's over") { guest.state.value == TogetherState.Idle && guestHeard.contains(tr(R.string.ended_the_session, "Sam")) }
    }

    @Test fun wrongCodesAreRefusedAndAnAddressThatKeepsGuessingIsLockedOut() {
        val host = together(hostPlayer, "Sam")
        host.host()
        val h = hosting(host)
        val wrong = if (h.code == "1234") "4321" else "1234"
        // A phone's hello, as the phone's own Link sends it.
        fun hello(code: String, version: Int = Msg.VERSION): Msg? = Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", h.port), 2_000)
            s.soTimeout = 4_000
            val link = Link(s)
            link.send(Msg.Hello("Guesser", code, version))
            link.read()
        }
        assertEquals(Msg.Denied(tr(R.string.both_phones_need_the_latest_prism)), hello(h.code, version = Msg.VERSION + 1))
        repeat(DesktopTogether.MAX_WRONG) { assertEquals(Msg.Denied(tr(R.string.that_code_doesn_t_match_check)), hello(wrong)) }
        assertEquals("the right code is refused too while locked out", Msg.Denied(tr(R.string.that_code_doesn_t_match_check)), hello(h.code))
        assertTrue(hosting(host).guests.isEmpty())
    }

    @Test fun aPhoneJoinsWithItsOwnProtocolAndGetsWhatsPlaying() {
        val host = together(hostPlayer, "Sam")
        host.host()
        val h = hosting(host)
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", h.port), 2_000)
            s.soTimeout = 4_000
            val link = Link(s)
            link.send(Msg.Hello("Pixel", h.code))
            assertEquals(Msg.Welcome("Sam"), link.read())
            link.send(Msg.Ping(5))
            var state: Msg.State? = null
            var pong: Msg.Pong? = null
            while (state == null || pong == null) {
                when (val m = link.read()) {
                    is Msg.State -> state = m
                    is Msg.Pong -> pong = m
                    null -> error("closed")
                    else -> Unit
                }
            }
            assertEquals(5L, pong!!.t0)
            assertEquals(songs.map { it.id }, state!!.songs.map { it.id })
            assertTrue(state!!.playing)
            assertEquals(listOf("Pixel"), state!!.guests)
            assertFalse(state!!.canControl)
        }
    }

    @Test fun onlyTheHomeNetworkMayJoin() = runBlocking {
        // A session that takes no loopback guests stands in for one asked by an address off the home network.
        val host = together(hostPlayer, "Sam", loopbackOk = false)
        val guest = together(guestPlayer, "Alex")
        host.host()
        val h = hosting(host)
        assertEquals(tr(R.string.couldn_t_reach_make_sure_both, "Sam"), guest.join("127.0.0.1", h.port, h.code, "Sam"))
        assertTrue(hosting(host).guests.isEmpty())
        assertEquals(TogetherState.Idle, guest.state.value)
    }

    /** Review #2: connections that never say hello are capped (per address and in all), not held open for seconds each. */
    @Test fun idleConnectionsAreCappedAtTheGate() {
        val host = together(hostPlayer, "Sam")
        host.host()
        val h = hosting(host)
        val sockets = (1..DesktopTogether.MAX_LINKS_PER_ADDRESS + 3).map { Socket().apply { connect(InetSocketAddress("127.0.0.1", h.port), 2_000); soTimeout = 1_500 } }
        closeables += AutoCloseable { sockets.forEach { it.close() } }
        // The ones past the cap are closed at once (end of stream); the rest are held, waiting for a hello.
        val ended = sockets.count { s -> runCatching { s.getInputStream().read() }.getOrDefault(0) == -1 }
        assertEquals(3, ended)
    }

    /** Review #2: guesses sent all at once are counted as they come, and enough of them from anyone change the code. */
    @Test fun guessesAllAtOnceCantGetPastTheLimit() {
        val host = together(hostPlayer, "Sam")
        host.host()
        val h = hosting(host)
        val wrong = (0..9999).map { it.toString().padStart(4, '0') }.filter { it != h.code }
        val answers = java.util.concurrent.ConcurrentLinkedQueue<Msg?>()
        // Three at a time (the gate's cap from one address), twelve in all.
        repeat(4) { round ->
            (0 until 3).map { i ->
                Thread {
                    answers += runCatching {
                        Socket().use { s ->
                            s.connect(InetSocketAddress("127.0.0.1", h.port), 2_000)
                            s.soTimeout = 4_000
                            val link = Link(s)
                            link.send(Msg.Hello("Guesser", wrong[round * 3 + i]))
                            link.read()
                        }
                    }.getOrNull()
                }.apply { start() }
            }.forEach { it.join(6_000) }
        }
        assertTrue(answers.all { it == Msg.Denied(tr(R.string.that_code_doesn_t_match_check)) })
        assertTrue("a new code after ${DesktopTogether.MAX_WRONG_ALL} wrong ones", hosting(host).code != h.code)
        // The old code is of no use now.
        val guest = together(guestPlayer, "Alex")
        assertEquals(tr(R.string.that_code_doesn_t_match_check), runBlocking { guest.join("127.0.0.1", h.port, h.code, "Sam") })
    }

    /** Review #3: closing (the app quitting) still tells guests the session is over before it goes. */
    @Test fun closingTellsGuestsTheSessionIsOver() = runBlocking {
        val host = together(hostPlayer, "Sam")
        val guest = together(guestPlayer, "Alex")
        val guestHeard = events(guest)
        host.host()
        val h = hosting(host)
        guest.join("127.0.0.1", h.port, h.code, "Sam")
        soon("in") { hosting(host).guests.size == 1 }
        host.close()
        soon("told it's over") { guestHeard.contains(tr(R.string.ended_the_session, "Sam")) }
        assertEquals(TogetherState.Idle, guest.state.value)
    }

    /** Review #7: a typed address off the local network is never connected to. */
    @Test fun aTypedAddressOffTheLocalNetworkIsNotTried() = runBlocking {
        val guest = together(guestPlayer, "Alex")
        val started = System.currentTimeMillis()
        assertEquals(tr(R.string.couldn_t_reach_make_sure_both, "Far"), guest.join("203.0.113.5", DesktopTogether.PORT, "1234", "Far"))
        assertTrue("refused without trying", System.currentTimeMillis() - started < 1_000)
        assertEquals(TogetherState.Idle, guest.state.value)
    }

    /** Review #9: party mode (not playing along here): the guest only adds songs, and its own player is left alone. */
    @Test fun inPartyModeAGuestOnlyAddsSongs() = runBlocking {
        val host = together(hostPlayer, "Sam")
        val guest = together(guestPlayer, "Alex")
        guest.setListenHere(false)
        host.host()
        val h = hosting(host)
        assertNull(guest.join("127.0.0.1", h.port, h.code, "Sam"))
        soon("what's playing there") { (guest.state.value as? TogetherState.Guest)?.now?.songs?.firstOrNull()?.id == songs[0].id }
        assertFalse((guest.state.value as TogetherState.Guest).listenHere)
        val extra = song('e', "Fifth made-up song")
        guest.suggest(extra, next = false)
        soon("added at the end there") { hostPlayer.state.value.queue.lastOrNull()?.id == extra.id }
        Thread.sleep(500)
        assertTrue("nothing plays here", guestPlayer.state.value.queue.isEmpty())
    }

    @Test fun anAddressTypedByHandIsReadWithOrWithoutItsPort() {
        assertEquals("192.168.1.5" to DesktopTogether.PORT, desktop.ui.settings.pages.hostAndPort(" 192.168.1.5 "))
        assertEquals("192.168.1.5" to 50000, desktop.ui.settings.pages.hostAndPort("192.168.1.5:50000"))
        assertEquals("192.168.1.5:99999" to DesktopTogether.PORT, desktop.ui.settings.pages.hostAndPort("192.168.1.5:99999"))
    }

    @Test fun sessionsAreAdvertisedAndFoundOnTheHomeNetworkOnly() {
        val finder = FakeFinder()
        val host = together(hostPlayer, "Sam", finder = finder)
        host.host()
        val h = hosting(host)
        val ad = finder.ads.single()
        assertEquals(DesktopTogether.SERVICE, ad.first)
        assertEquals("Prism · Sam", ad.second)
        assertEquals(h.port.toString(), ad.third["port"])
        host.leave()
        assertTrue(finder.ads.isEmpty())

        val looker = together(guestPlayer, "Alex", finder = finder)
        val look = looker.look()
        finder.appear(DesktopTogether.SERVICE, "Prism · Jo", 47312, emptyMap(), "192.168.1.20")
        assertEquals(listOf(NearbySession("Jo", "192.168.1.20", 47312, "Prism · Jo")), looker.nearby.value)
        finder.leave(DesktopTogether.SERVICE, "Prism · Jo")
        assertTrue(looker.nearby.value.isEmpty())
        look.close()
        assertEquals(0, finder.browsing)
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchCollect(t: DesktopTogether, into: MutableList<String>) =
    launch(kotlinx.coroutines.Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { t.events.collect { into += it } }
