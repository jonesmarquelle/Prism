package desktop.signin.connect

import desktop.test.TestSettings
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.prism.music.connect.HLink
import com.prism.music.connect.HMsg
import com.prism.music.connect.HandoffLocal
import com.prism.music.connect.HandoffPeer
import com.prism.music.connect.HandoffRequest
import com.prism.music.connect.HandoffResult
import com.prism.music.connect.HandoffSnapshot
import com.prism.music.data.prefs.SettingsRepository
import desktop.signin.FakeSignIn
import desktop.signin.SignInStore
import desktop.signin.SignInStrings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.net.URI

/**
 * Signing in from the phone over Prism Connect, on 127.0.0.1 only (no firewall prompt): pairing with the code, the
 * sign-in received, checked, kept, and refused from anyone not paired; the phone's own HandoffPeer (as it is on main)
 * pairing and signing in end to end; older phones told to update instead of pairing to no end.
 */
class ConnectSignInTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var settings: SettingsRepository
    private lateinit var store: SignInStore
    private lateinit var pairings: PairingStore
    private lateinit var receiver: ConnectReceiver
    private var port = 0

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        settings = TestSettings.fresh()
        store = SignInStore(settings, dir)
        pairings = PairingStore(dir)
        receiver = ConnectReceiver(store, pairings, name = "Prism on TEST-PC", handshakeMs = 10_000, pairWaitMs = 10_000, allowLoopback = true)
        port = receiver.start(InetAddress.getLoopbackAddress(), 0)!!
    }

    @After fun tearDown() { if (::receiver.isInitialized) receiver.stop() }

    private fun code() = receiver.pairingCode.value

    /** Waits (briefly) for the receiver's side to note what it saw: the phone's call returns as soon as it reads the answer. */
    private fun noteSoon(): ConnectNote? {
        val until = System.currentTimeMillis() + 3_000
        while (receiver.note.value == null && System.currentTimeMillis() < until) Thread.sleep(20)
        return receiver.note.value
    }

    @Test fun pairsWithTheCodeThenTakesTheSignIn() {
        val phone = ProposedPhone()
        val shown = code()!!
        val paired = phone.ask(port, ProposedPhone.Ask.Pair) { shown }
        assertEquals(ProposedPhone.Result.Done(pairings.device, tv = false, kind = "computer"), paired)
        // It never claims to be a TV; it says it's a computer.
        assertEquals(false, phone.lastChallengeTv)
        assertEquals("computer", phone.lastChallengeKind)
        assertEquals(ConnectNote.Paired("Test Pixel"), noteSoon())
        // Both sides worked out the same key; the code is used up.
        assertEquals(phone.keys[pairings.device], pairings.secretFor(phone.device))
        assertNull(code())

        assertFalse(store.signedIn)
        val r = phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { error("no code needed once paired") }
        assertTrue(r is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        assertEquals(FakeSignIn.COOKIE, settings.current.cookie)
        assertEquals(1, settings.current.authUser)
        assertEquals("Test Listener", store.account.value?.name)
        assertTrue(store.file.exists())
    }

    @Test fun pairingsAreKeptSealedAcrossStarts() {
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { code() }
        val again = PairingStore(dir)
        assertEquals(pairings.device, again.device)
        assertEquals(phone.keys[pairings.device], again.secretFor(phone.device))
        assertEquals(mapOf(phone.device to "Test Pixel"), again.paired())
        val text = String(File(dir, PairingStore.FILE).readBytes(), Charsets.ISO_8859_1)
        assertFalse(text.contains(phone.keys[pairings.device]!!))
        assertFalse(text.contains("Test Pixel"))
    }

    @Test fun thePhonesOwnConnectCodePairsAndSignsIn() {
        // The phone's own peer code as it is on main since 1.8.9.6 (its hello says "phone"), end to end.
        val local = PhoneLocal()
        fun call(request: HandoffRequest): HandoffResult = Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            HandoffPeer(local).request(HLink(s), request) { code() }
        }
        val paired = call(HandoffRequest.Pair)
        assertEquals(HandoffResult.Done(peer = com.prism.music.connect.LinkPeer(pairings.device, "Prism on TEST-PC", tv = false, computer = true)), paired)
        assertEquals(ConnectNote.Paired("Test Pixel"), noteSoon())
        // Both sides hold the same key, and the code is used up.
        assertEquals(local.saved[pairings.device], pairings.secretFor(local.device))
        assertNull(code())

        assertFalse(store.signedIn)
        assertTrue(call(HandoffRequest.SignIn(FakeSignIn.tagged, "a")) is HandoffResult.Done)
        assertTrue(store.signedIn)
        assertEquals(FakeSignIn.COOKIE, settings.current.cookie)
        // Only a sign-in: moving playback to the computer is still refused.
        assertTrue(call(HandoffRequest.Move) is HandoffResult.Failed)
    }

    @Test fun anOlderPhoneIsToldToUpdate() {
        // A phone from before 1.8.9.6 sends no kind (an empty one, as its JSON writes it).
        val old = ProposedPhone(name = "Old Pixel", kind = "")
        assertEquals(ProposedPhone.Result.Failed(SignInStrings.PHONE_TOO_OLD), old.ask(port, ProposedPhone.Ask.Pair) { code() })
        assertEquals(ConnectNote.PhoneTooOld("Old Pixel"), noteSoon())
        assertEquals(ProposedPhone.Result.Failed(SignInStrings.PHONE_TOO_OLD), old.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { code() })
        // Nothing paired, nothing kept, the code still open for an updated phone.
        assertTrue(old.keys.isEmpty())
        assertTrue(pairings.paired().isEmpty())
        assertFalse(store.signedIn)
        assertNotNull(code())
    }

    @Test fun aSignInFromAPhoneNotPairedIsRefused() {
        // A phone that says it's paired but holds no key this computer knows.
        val stranger = ProposedPhone(name = "Stranger")
        stranger.keys[pairings.device] = "11".repeat(32)
        assertEquals(ProposedPhone.Result.Unpaired, stranger.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null })
        // One paired once, then forgotten here.
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { code() }
        pairings.forget(phone.device)
        assertEquals(ProposedPhone.Result.Unpaired, phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null })
        assertFalse(store.signedIn)
        assertEquals("", settings.current.cookie)
        assertFalse(store.file.exists())
    }

    @Test fun aSignInWithoutTheHandshakeOrInTheClearIsNotTaken() {
        // Straight after the hello: no proof, so nothing.
        Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            s.soTimeout = 5_000
            val hello = """{"t":"hello","name":"Rogue","device":"rogue","version":2,"key":"${"22".repeat(32)}","nonce":"${"33".repeat(16)}","tv":false,"kind":"phone"}"""
            val sign = """{"t":"sign_in","values":{"cookie":"s:SAPISID=rogue"},"account":"x"}"""
            s.getOutputStream().apply { write("$hello\n$sign\n".toByteArray()); flush() }
            ConnectReceiver.readRawLine(s.getInputStream(), HLink.PLAIN_MAX_LINE) // the challenge
            assertNull(ConnectReceiver.readRawLine(s.getInputStream(), HLink.PLAIN_MAX_LINE))
        }
        assertFalse(store.signedIn)
    }

    @Test fun aWrongCodeDoesNotPairAndANewCodeComes() {
        val phone = ProposedPhone()
        val shown = code()!!
        val wrong = if (shown == "111111") "222222" else "111111"
        val r = phone.ask(port, ProposedPhone.Ask.Pair) { wrong }
        assertTrue(r is ProposedPhone.Result.Failed)
        assertTrue(phone.keys.isEmpty())
        assertTrue(pairings.paired().isEmpty())
        val until = System.currentTimeMillis() + 3_000
        while (code() == shown && System.currentTimeMillis() < until) Thread.sleep(20)
        assertNotEquals(shown, code())
        assertNotNull(code())
    }

    @Test fun pairingTriesAreLimited() {
        val phone = ProposedPhone()
        repeat(HandoffPeer.PAIR_ASKS_PER_MINUTE) {
            val c = code()!!
            phone.ask(port, ProposedPhone.Ask.Pair) { if (c == "111111") "222222" else "111111" }
            Thread.sleep(50)
        }
        assertEquals(ProposedPhone.Result.Failed(SignInStrings.TOO_MANY_TRIES), phone.ask(port, ProposedPhone.Ask.Pair) { code() })
    }

    /** Another receiver on the same stores, whose wait for a fresh code is short. */
    private fun quick(freshMs: Long): Int {
        receiver.stop()
        receiver = ConnectReceiver(
            store, pairings, name = "Prism on TEST-PC", handshakeMs = 10_000, pairWaitMs = 10_000, allowLoopback = true, freshCodeMs = freshMs,
        )
        return receiver.start(InetAddress.getLoopbackAddress(), 0)!!
    }

    private fun codeSoon(ms: Long = 3_000): String? {
        val until = System.currentTimeMillis() + ms
        while (code() == null && System.currentTimeMillis() < until) Thread.sleep(20)
        return code()
    }

    /** 1.9.0 check, Q2: the phone said no (or its sign-in was lost): the page gets a code to scan again by itself. */
    @Test fun aPhoneThatPairsButSendsNoSignInLeavesAFreshCode() {
        val at = quick(600)
        val phone = ProposedPhone()
        val first = code()!!
        assertTrue(phone.ask(at, ProposedPhone.Ask.Pair) { first } is ProposedPhone.Result.Done)
        assertNull(code())
        assertNotNull("no fresh code", codeSoon())
        assertNotNull("the QR link is back too", receiver.pairingLink("192.168.1.2"))
        Thread.sleep(50)
        assertNull("no \"Waiting for the sign-in\" under it", receiver.note.value)
        // The new code pairs (a second scan), and the first phone's late sign-in is still taken.
        assertNotEquals(first, code())
        assertTrue(ProposedPhone(device = "phone-again").ask(at, ProposedPhone.Ask.Pair) { code() } is ProposedPhone.Result.Done)
        assertTrue(phone.ask(at, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null } is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
    }

    @Test fun aLineLostRightAfterPairingLeavesAFreshCodeToo() {
        val at = quick(600)
        val phone = ProposedPhone().apply { afterAuth = { _, _ -> false } }
        phone.ask(at, ProposedPhone.Ask.Pair) { code() }
        assertNotNull("no fresh code", codeSoon())
    }

    @Test fun noFreshCodeOnceListeningStopped() {
        val at = quick(400)
        ProposedPhone().ask(at, ProposedPhone.Ask.Pair) { code() }
        receiver.stop()
        assertNull(codeSoon(1_000))
    }

    @Test fun aSignInThatArrivesBringsNoNewCode() {
        val at = quick(700)
        val phone = ProposedPhone()
        phone.ask(at, ProposedPhone.Ask.Pair) { code() }
        assertTrue(phone.ask(at, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null } is ProposedPhone.Result.Done)
        assertNull(codeSoon(1_500))
    }

    @Test fun notPairingWhenNoCodeIsOpen() {
        val shown = code()!!
        receiver.closePairing()
        assertEquals(
            ProposedPhone.Result.Failed(SignInStrings.NOT_PAIRING.format("Prism on TEST-PC")),
            ProposedPhone().ask(port, ProposedPhone.Ask.Pair) { shown },
        )
        assertTrue(pairings.paired().isEmpty())
    }

    @Test fun aPairedPhoneCanOnlySignIn() {
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { code() }
        assertEquals(ProposedPhone.Result.Failed(SignInStrings.ONLY_SIGN_IN), phone.ask(port, ProposedPhone.Ask.Other(HMsg.Look("code"))) { null })
        assertEquals(ProposedPhone.Result.Failed(SignInStrings.ONLY_SIGN_IN), phone.ask(port, ProposedPhone.Ask.Other(HMsg.Pull)) { null })
        // A sign-in that isn't one (no cookie) is turned down with why.
        assertEquals(
            ProposedPhone.Result.Failed(SignInStrings.NO_SIGN_IN),
            phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged - "cookie")) { null },
        )
        assertFalse(store.signedIn)
    }

    @Test fun thePairingLinkIsThePhonesOwnAndTheQrHoldsIt() {
        val link = receiver.pairingLink("192.168.1.20")!!
        val uri = URI(link)
        assertEquals("prism", uri.scheme)
        assertEquals("pair", uri.authority)
        val q = uri.rawQuery.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        assertEquals("192.168.1.20", q["h"])
        assertEquals(port.toString(), q["p"])
        assertEquals(code(), q["c"])
        assertEquals("1", q["s"])
        assertEquals("Prism on TEST-PC", q["n"])
        // Spaces as %20 (Android's Uri doesn't read "+" as a space).
        assertTrue(link.contains("n=Prism%20on%20TEST-PC"))

        val qr = QrModules.of(link)
        val scale = 4
        val quiet = 4
        val side = (qr.size + 2 * quiet) * scale
        val pixels = IntArray(side * side) { i ->
            val x = (i % side) / scale - quiet
            val y = (i / side) / scale - quiet
            if (x in 0 until qr.size && y in 0 until qr.size && qr.dark(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels))))
        assertEquals(link, read.text)
    }

    @Test fun picksAHomeNetworkAddressOverVirtualAdapters() {
        val list = listOf(
            DesktopLan.Adapter("eth3", "Hyper-V Virtual Ethernet Adapter", "172.20.48.1"),
            DesktopLan.Adapter("eth7", "vEthernet (WSL)", "172.29.0.1"),
            DesktopLan.Adapter("eth1", "Realtek PCIe GbE Family Controller", "192.168.1.40"),
            DesktopLan.Adapter("wlan2", "Intel(R) Wi-Fi 6 AX201 160MHz", "192.168.1.41"),
        )
        assertEquals("192.168.1.41", DesktopLan.pick(list))
        assertEquals("192.168.1.40", DesktopLan.pick(list.filterNot { it.name.startsWith("wlan") }))
        assertNull(DesktopLan.pick(emptyList()))
    }

    @Test fun kindsAreReadOnlyAsPlainWords() {
        assertEquals("phone", ConnectReceiver.kindOf("""{"t":"hello","kind":"Phone"}"""))
        assertEquals("", ConnectReceiver.kindOf("""{"t":"hello"}"""))
        assertEquals("", ConnectReceiver.kindOf("""{"t":"hello","kind":"tv|x"}"""))
        assertEquals("", ConnectReceiver.kindOf("""{"t":"hello","kind":{"a":1}}"""))
        assertEquals("", ConnectReceiver.kindOf("not json"))
        // Without kinds on both sides the transcript is the phone's own.
        val plain = ConnectReceiver.transcript("a", "b", "ck", "rk", "cn", "rn", false, true, "", "computer")
        assertEquals("v2|a|b|ck|rk|cn|rn|01", plain)
        assertEquals("$plain|k:phone,computer", ConnectReceiver.transcript("a", "b", "ck", "rk", "cn", "rn", false, true, "phone", "computer"))
    }

    /** The phone's side as it is on main, for the shared [HandoffPeer]. */
    private class PhoneLocal : HandoffLocal {
        val saved = HashMap<String, String>()
        override val name = "Test Pixel"
        override val device = "test-phone-device"
        override fun secretFor(device: String): String? = saved[device]
        override fun savePairing(device: String, name: String, secret: String) { saved[device] = secret }
        override fun forget(device: String) { saved.remove(device) }
        override fun showCode(code: String?, from: String) = Unit
        override fun snapshot(): HandoffSnapshot? = null
        override fun takeOver(s: HandoffSnapshot, from: String): String? = "no"
        override fun stepAside() = Unit
    }
}
