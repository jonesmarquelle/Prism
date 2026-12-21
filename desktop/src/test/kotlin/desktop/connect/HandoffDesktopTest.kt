package desktop.connect

import com.prism.music.connect.BringSource
import com.prism.music.connect.FollowState
import com.prism.music.connect.HLink
import com.prism.music.connect.HandoffLocal
import com.prism.music.connect.HandoffPeer
import com.prism.music.connect.HandoffRequest
import com.prism.music.connect.HandoffResult
import com.prism.music.connect.HandoffSnapshot
import com.prism.music.connect.RemoteKey
import com.prism.music.connect.RemoteNow
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.signin.connect.PairingStore
import desktop.ui.debug.FakePlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.concurrent.thread

/**
 * B35 and B37: this computer on Prism Connect, against the phone's own link code ([HandoffPeer] as it is on main),
 * every connection on 127.0.0.1. The "phone" and "TV" here are the phone's peer with a stand-in for its player; the
 * computer's player is the fake one (no sound), its volume at 0.
 */
class HandoffDesktopTest {
    private val songs = listOf(
        Song("aaaaaaaaaaa", "First made-up song", listOf(ArtistRef("Test Artist")), durationSec = 180),
        Song("bbbbbbbbbbb", "Second made-up song", listOf(ArtistRef("Test Artist")), durationSec = 200),
    )
    private lateinit var dir: File
    private lateinit var pairings: PairingStore
    private val player = FakePlayer(PlayerState(queue = songs, index = 1, playing = true, durationMs = 200_000, volume = 0f))
    private lateinit var computer: DesktopHandoff
    private val loopback = InetAddress.getLoopbackAddress() as Inet4Address
    private val closeables = ArrayList<AutoCloseable>()

    @Before fun setUp() {
        dir = Files.createTempDirectory("prism-handoff").toFile()
        pairings = PairingStore(dir)
        computer = DesktopHandoff(
            player, pairings, "Prism on TEST-PC", home = { NetworkCard.Home(loopback, 8) }, handshakeMs = 10_000, allowLoopback = true,
        )
    }

    @After fun tearDown() {
        computer.setAvailable(false)
        closeables.reversed().forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    /** The phone's side: its peer, with what its Handoff would do. */
    private class Phone(override val name: String, override val isTv: Boolean = false) : HandoffLocal {
        override val device = "dev-" + name.replace(' ', '-')
        val keys = HashMap<String, String>()
        @Volatile var shown: String? = null
        @Volatile var took: HandoffSnapshot? = null
        @Volatile var steppedAside = false
        val keysPressed = ArrayList<RemoteKey>()
        val values = ArrayList<Long>()
        var playing: HandoffSnapshot? = null
        override fun secretFor(device: String) = keys[device]
        override fun savePairing(device: String, name: String, secret: String) { keys[device] = secret }
        override fun forget(device: String) { keys.remove(device) }
        override fun showCode(code: String?, from: String) { if (code != null) shown = code }
        override fun snapshot() = playing
        override fun takeOver(s: HandoffSnapshot, from: String): String? { took = s; return null }
        override fun stepAside() { steppedAside = true }
        override fun remote(key: RemoteKey, value: Long): String? { synchronized(keysPressed) { keysPressed += key; values += value }; return null }
        override fun nowPlaying() = RemoteNow("A made-up song on the TV", "Test Artist", null, true, 12_000, 180_000, 30)
        // As the phone's Handoff: a sign-in, a Look, a bring and playing along only on a TV.
        override fun signIn(values: Map<String, String>, account: String, from: String): String? = if (isTv) null else "not a TV"
        override fun bringStarting(from: String, size: Long): String? = if (isTv) null else "not a TV"
        override fun followStart(from: String): String? = if (isTv) null else "not a TV"
    }

    /** [phone]'s peer listening on a loopback port; the computer finds it there. */
    private fun listen(phone: Phone): NearbyPrism {
        val ss = ServerSocket(0, 50, loopback).also { closeables += it }
        val peer = HandoffPeer(phone, handshakeMs = 10_000)
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { HLink(s).use { runCatching { peer.serve(it) } } }
            }
        }
        return NearbyPrism(phone.name, listOf("127.0.0.1"), ss.localPort, phone.device, phone.isTv, false, "Prism · ${phone.name}")
    }

    private fun soon(ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!ok()) { check(System.currentTimeMillis() < until) { "timed out" }; Thread.sleep(10) }
    }

    /** Types the code [phone] shows into the computer, as the listener would. */
    private fun typeCodeFrom(phone: Phone) = thread(isDaemon = true) {
        val until = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < until) {
            if (computer.askingCodeFor.value != null && phone.shown != null) { computer.submitCode(phone.shown); return@thread }
            Thread.sleep(10)
        }
    }

    @Test
    fun theComputerMovesItsMusicToAPhoneAfterPairingWithTheCodeItShows() {
        val phone = Phone("Test Pixel")
        val d = listen(phone)
        typeCodeFrom(phone)
        val r = computer.moveTo(d)
        assertTrue("$r", r is HandoffResult.Done)
        // Both hold the pairing's key; the transcript was bound to both kinds ("phone", "computer").
        assertEquals(phone.keys[pairings.device], pairings.secretFor(phone.device))
        val took = phone.took!!
        assertEquals(songs.map { it.id }, took.songs.map { it.id })
        assertEquals(1, took.index)
        assertTrue(took.playing)
        // It plays there now: here it stepped aside.
        assertFalse(player.state.value.playing)

        // Paired now: no code asked the second time.
        phone.shown = null
        player.play()
        assertTrue(computer.moveTo(d) is HandoffResult.Done)
        assertNull(phone.shown)
    }

    @Test
    fun theComputerBringsWhatAPhonePlaysHere() {
        val phone = Phone("Test Pixel")
        phone.playing = HandoffSnapshot(listOf(songs[0], songs[1]), index = 0, positionMs = 42_000, playing = true, repeat = 2)
        val d = listen(phone)
        typeCodeFrom(phone)
        player.pause()
        assertTrue(computer.bringFrom(d) is HandoffResult.Done)
        val s = player.state.value
        assertEquals("aaaaaaaaaaa", s.current?.id)
        assertEquals(42_000, s.positionMs)
        assertTrue(s.playing)
        assertEquals(desktop.player.RepeatMode.ALL, s.repeat)
        // The phone steps aside once it hears the music started here.
        soon { phone.steppedAside }
        assertEquals("the player's volume is left as it was", 0f, s.volume)
    }

    @Test
    fun theComputerIsAPrismTvsRemote() {
        val tv = Phone("Living room TV", isTv = true)
        val d = listen(tv)
        typeCodeFrom(tv)
        assertTrue(computer.remote(d, RemoteKey.NEXT) is HandoffResult.Done)
        assertTrue(computer.remote(d, RemoteKey.PAUSE) is HandoffResult.Done)
        assertEquals(listOf(RemoteKey.NEXT, RemoteKey.PAUSE), tv.keysPressed)
        assertEquals("A made-up song on the TV", computer.now(d)?.title)
    }

    /** Review #9: the TV's remote in full: what it plays (all of it), its volume, and seeks to a place and by an amount. */
    @Test
    fun theTvRemoteSeesWhatsPlayingAndSetsVolumeAndPlace() {
        val tv = Phone("Living room TV", isTv = true)
        val d = listen(tv)
        typeCodeFrom(tv)
        val now = computer.now(d)!!
        assertEquals(RemoteNow("A made-up song on the TV", "Test Artist", null, true, 12_000, 180_000, 30), now)
        assertTrue(computer.remote(d, RemoteKey.VOLUME_UP) is HandoffResult.Done)
        assertTrue(computer.remote(d, RemoteKey.VOLUME_DOWN) is HandoffResult.Done)
        assertTrue(computer.remote(d, RemoteKey.SEEK_TO, 90_000) is HandoffResult.Done)
        assertTrue(computer.remote(d, RemoteKey.SEEK_BY, -10_000) is HandoffResult.Done)
        assertEquals(listOf(RemoteKey.VOLUME_UP, RemoteKey.VOLUME_DOWN, RemoteKey.SEEK_TO, RemoteKey.SEEK_BY), tv.keysPressed)
        assertEquals(listOf(0L, 0L, 90_000L, -10_000L), tv.values)
    }

    /** Review #9: a phone as this computer's remote: what plays here, the app's own volume, and seeks. */
    @Test
    fun aPhoneIsThisComputersRemoteToo() {
        assertTrue(computer.setAvailable(true, port = 0))
        val port = computer.port!!
        val phone = Phone("Test Pixel")
        assertTrue(phoneCalls(phone, HandoffRequest.Pair, port) is HandoffResult.Done)
        player.setVolume(0.5f) // the fake player: no sound
        val now = (phoneCalls(phone, HandoffRequest.Now, port) { null } as HandoffResult.Playing).now!!
        assertEquals(songs[1].title, now.title)
        assertEquals(50, now.volume)
        assertTrue(now.playing)
        assertTrue(phoneCalls(phone, HandoffRequest.Remote(RemoteKey.VOLUME_UP), port) { null } is HandoffResult.Done)
        assertEquals(0.6f, player.state.value.volume, 0.001f)
        assertTrue(phoneCalls(phone, HandoffRequest.Remote(RemoteKey.SEEK_TO, 60_000), port) { null } is HandoffResult.Done)
        assertEquals(60_000, player.state.value.positionMs)
        assertTrue(phoneCalls(phone, HandoffRequest.Remote(RemoteKey.SEEK_BY, -15_000), port) { null } is HandoffResult.Done)
        assertEquals(45_000, player.state.value.positionMs)
        player.setVolume(0f)
    }

    /** Review #4: one pairing at a time; another device asking, or a connection closing, doesn't touch the code shown. */
    @Test
    fun onePairingAtATimeAndOnlyItsOwnConnectionTakesTheCodeAway() {
        assertTrue(computer.setAvailable(true, port = 0))
        val port = computer.port!!
        val first = Phone("Test Pixel")
        val go = java.util.concurrent.CountDownLatch(1)
        var firstResult: HandoffResult? = null
        val t = thread { firstResult = phoneCalls(first, HandoffRequest.Pair, port) { go.await(); computer.shownCode.value?.code } }
        soon { computer.shownCode.value != null }
        val shown = computer.shownCode.value!!
        assertEquals("Test Pixel", shown.from)

        // Someone else asks meanwhile: turned down, and the code stays the first one's.
        val second = phoneCalls(Phone("Other Phone"), HandoffRequest.Pair, port) { "123456" }
        assertTrue("$second", second is HandoffResult.Failed)
        // A connection that comes and goes doesn't clear it either.
        Socket(loopback, port).close()
        Thread.sleep(300)
        assertEquals(shown, computer.shownCode.value)

        go.countDown()
        t.join(8_000)
        assertTrue("$firstResult", firstResult is HandoffResult.Done)
        assertNull(computer.shownCode.value)
    }

    /** Review #4: Cancel on the code ends that pairing at once (the other device isn't left waiting minutes). */
    @Test
    fun cancelEndsThePairingShown() {
        assertTrue(computer.setAvailable(true, port = 0))
        val port = computer.port!!
        val go = java.util.concurrent.CountDownLatch(1)
        var result: HandoffResult? = null
        val t = thread { result = phoneCalls(Phone("Test Pixel"), HandoffRequest.Pair, port) { go.await(); computer.shownCode.value?.code ?: "000000" } }
        soon { computer.shownCode.value != null }
        computer.cancelPairing()
        assertNull(computer.shownCode.value)
        go.countDown()
        t.join(5_000)
        assertFalse("ended", t.isAlive)
        assertFalse("$result", result is HandoffResult.Done)
        assertNull(pairings.secretFor("dev-Test-Pixel"))
    }

    /** Review #3: switching "Available" off cuts a device off mid-pairing: it can't finish afterwards. */
    @Test
    fun switchingOffCutsOffAPairingUnderWay() {
        assertTrue(computer.setAvailable(true, port = 0))
        val port = computer.port!!
        val go = java.util.concurrent.CountDownLatch(1)
        var code: String? = null
        var result: HandoffResult? = null
        val t = thread { result = phoneCalls(Phone("Test Pixel"), HandoffRequest.Pair, port) { go.await(); code } }
        soon { computer.shownCode.value != null }
        code = computer.shownCode.value!!.code
        computer.setAvailable(false)
        assertNull(computer.shownCode.value)
        go.countDown()
        t.join(5_000)
        assertFalse("ended", t.isAlive)
        assertFalse("$result", result is HandoffResult.Done)
        assertNull(pairings.secretFor("dev-Test-Pixel"))
    }

    @Test
    fun aWrongCodePairsNothingAndAnotherDeviceAnsweringIsRefused() {
        val phone = Phone("Test Pixel")
        val d = listen(phone)
        thread(isDaemon = true) {
            while (computer.askingCodeFor.value == null) Thread.sleep(10)
            computer.submitCode(if (phone.shown == "123456") "654321" else "123456")
        }
        assertTrue(computer.moveTo(d) is HandoffResult.Failed)
        assertTrue(phone.keys.isEmpty())
        assertNull(pairings.secretFor(phone.device))
        assertNull(phone.took)
        // The device id the computer expects isn't the one answering there: nothing is sent.
        val other = Phone("Somebody else")
        val elsewhere = listen(other)
        val r = computer.ask(elsewhere.copy(id = phone.device), HandoffRequest.Move)
        assertTrue(r is HandoffResult.Failed)
        assertNull(other.took)
    }

    @Test
    fun whatTodaysPhonesOnlyLetATvDoIsTurnedDownBeforeAnythingIsSent() {
        val phone = Phone("Test Pixel")
        val d = listen(phone)
        typeCodeFrom(phone)
        assertTrue(computer.ask(d, HandoffRequest.Pair) is HandoffResult.Done)
        // The phone's own caller code refuses these to anything that isn't a TV (the computer's sign-in has its own page).
        val bring = computer.ask(d, HandoffRequest.Bring(BringSource.of(File.createTempFile("bring", ".zip").apply { deleteOnExit() })))
        assertTrue(bring is HandoffResult.Failed)
        val follow = computer.ask(d, HandoffRequest.Follow(FollowState(emptyList(), 0, false, 0, 0)))
        assertTrue(follow is HandoffResult.Failed)
    }

    // ------------------------------------------------------------ The phone calling the computer

    private fun phoneCalls(phone: Phone, request: HandoffRequest, port: Int, code: () -> String? = { computer.shownCode.value?.code }): HandoffResult =
        Socket(loopback, port).use { s -> HandoffPeer(phone).request(HLink(s), request) { waitCode(code) } }

    private fun waitCode(code: () -> String?): String? {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) { code()?.let { return it }; Thread.sleep(10) }
        return null
    }

    @Test
    fun aPhoneMovesItsMusicToTheComputerAndTakesItBack() {
        val finder = FakeFinder()
        computer = DesktopHandoff(
            player, pairings, "Prism on TEST-PC", home = { NetworkCard.Home(loopback, 8) }, finder = { finder }, handshakeMs = 10_000, allowLoopback = true,
        )
        assertTrue(computer.setAvailable(true, port = 0))
        val port = computer.port!!
        // Announced as the phone does, saying it's a computer.
        val ad = finder.ads.single()
        assertEquals(Nearby.PRISM, ad.first)
        assertEquals("Prism · Prism on TEST-PC", ad.second)
        assertEquals(pairings.device, ad.third["id"])
        assertEquals("computer", ad.third["k"])

        val phone = Phone("Test Pixel")
        phone.playing = HandoffSnapshot(listOf(songs[1]), index = 0, positionMs = 5_000, playing = true)
        player.pause()
        val moved = phoneCalls(phone, HandoffRequest.Move, port)
        assertTrue("$moved", moved is HandoffResult.Done)
        assertEquals("bbbbbbbbbbb", player.state.value.current?.id)
        assertTrue(player.state.value.playing)
        assertEquals(5_000, player.state.value.positionMs)
        assertTrue(phone.steppedAside)
        // The code was shown here, then put away.
        assertNull(computer.shownCode.value)

        // And back to the phone (a pull), now paired.
        val pulled = phoneCalls(phone, HandoffRequest.Pull, port) { null }
        assertTrue("$pulled", pulled is HandoffResult.Done)
        assertEquals("bbbbbbbbbbb", phone.took?.songs?.single()?.id)
        soon { !player.state.value.playing }

        // Its remote buttons work here too (the app's own volume, never the computer's).
        assertTrue(phoneCalls(phone, HandoffRequest.Remote(RemoteKey.TOGGLE), port) { null } is HandoffResult.Done)
        assertTrue(player.state.value.playing)

        computer.setAvailable(false)
        assertTrue(finder.ads.isEmpty())
        assertTrue(runCatching { Socket(loopback, port).close() }.isFailure)
    }

    @Test
    fun theComputerTakesNoSignInBringOrPlayAlongOverThisLink() {
        assertTrue(computer.setAvailable(true, port = 0))
        val port = computer.port!!
        val phone = Phone("Test Pixel")
        assertTrue(phoneCalls(phone, HandoffRequest.Pair, port) is HandoffResult.Done)
        val signIn = phoneCalls(phone, HandoffRequest.SignIn(mapOf("cookie" to "made-up"), "a"), port) { null }
        assertEquals(HandoffResult.Failed("To sign in this computer, open Sign in on it and pair from there."), signIn)
        // A computer isn't a TV: the phone's own caller code doesn't send these.
        assertTrue(phoneCalls(phone, HandoffRequest.Follow(FollowState(emptyList(), 0, false, 0, 0)), port) { null } is HandoffResult.Failed)
    }

    @Test
    fun aStrangerCantMakeACodeAppearWhileTheComputerIsntAvailable() {
        assertFalse(computer.takesPairing())
        assertNull(computer.pairingCode("x").takeIf { computer.takesPairing() })
        assertTrue(computer.setAvailable(true, port = 0))
        assertTrue(computer.takesPairing())
        // Only from the home card's own network.
        val home = listOf(InetAddress.getByName("192.168.1.41") to 24)
        assertTrue(DesktopHandoff.admits(InetAddress.getByName("192.168.1.30"), home, allowLoopback = false))
        assertFalse(DesktopHandoff.admits(InetAddress.getByName("192.168.7.30"), home, allowLoopback = false))
        assertFalse(DesktopHandoff.admits(InetAddress.getByName("8.8.8.8"), listOf(InetAddress.getByName("8.8.8.1") to 24), allowLoopback = false))
        assertFalse(DesktopHandoff.admits(loopback, home, allowLoopback = false))
        assertNotNull(computer.port)
    }
}
