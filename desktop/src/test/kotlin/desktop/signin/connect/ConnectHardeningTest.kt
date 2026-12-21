package desktop.signin.connect

import desktop.test.TestSettings
import com.prism.music.connect.HLink
import com.prism.music.connect.HMsg
import com.prism.music.connect.HWire
import com.prism.music.connect.Handoff
import com.prism.music.connect.LinkKeys
import com.prism.music.connect.X25519
import com.prism.music.data.prefs.SettingsRepository
import desktop.signin.FakeSignIn
import desktop.signin.SignInController
import desktop.signin.SignInResult
import desktop.signin.SignInStore
import desktop.signin.SignInStrings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The receiver's limits (the sign-in security review): [ConnectReceiver.stop] ends what it serves, a proved phone
 * still has a deadline, sealed lines are short, one pairing at a time and kept only once proved, the hello checked,
 * loopback and other networks turned away, the accept loop survives a passing error, and another account is asked
 * about. On 127.0.0.1 only; made-up values only.
 */
class ConnectHardeningTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var settings: SettingsRepository
    private lateinit var store: SignInStore
    private lateinit var pairings: PairingStore
    private val receivers = mutableListOf<ConnectReceiver>()
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        settings = TestSettings.fresh()
        store = SignInStore(settings, dir)
        pairings = PairingStore(dir)
    }

    @After fun tearDown() { receivers.forEach { it.stop() } }

    private fun receiver(
        signedMs: Long = 10_000,
        switchWaitMs: Long = 10_000,
        allowLoopback: Boolean = true,
        clock: () -> Long = System::currentTimeMillis,
        onFailed: (String) -> Unit = {},
        openServer: (Int, InetAddress?) -> ServerSocket = { p, b -> ServerSocket(p, 50, b) },
    ): Pair<ConnectReceiver, Int> {
        val r = ConnectReceiver(
            store, pairings, name = "Prism on TEST-PC", handshakeMs = 10_000, pairWaitMs = 10_000, clock = clock,
            signedMs = signedMs, switchWaitMs = switchWaitMs, allowLoopback = allowLoopback, onFailed = onFailed,
            openServer = openServer,
        ).also { receivers += it }
        return r to r.start(loopback, 0)!!
    }

    private fun paired(r: ConnectReceiver, port: Int, phone: ProposedPhone = ProposedPhone()): ProposedPhone {
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { r.pairingCode.value } is ProposedPhone.Result.Done)
        return phone
    }

    private fun helloLine(
        device: String = "raw-device", kind: String? = "phone", nonce: String = "ab".repeat(16), name: String = "Raw Phone",
    ): String {
        val key = LinkKeys.hex(X25519.publicKey(X25519.newPrivateKey()))
        val base = HWire.json.encodeToJsonElement(HMsg.serializer(), HMsg.Hello(name, device, Handoff.VERSION, key, nonce, false)).jsonObject
        return HWire.json.encodeToString(JsonObject.serializer(), JsonObject(if (kind == null) base else base + ("kind" to JsonPrimitive(kind))))
    }

    private fun Socket.line(text: String) = getOutputStream().apply { write((text + "\n").toByteArray()); flush() }
    private fun Socket.readLineOrNull(): String? = runCatching { ConnectReceiver.readRawLine(getInputStream(), HLink.PLAIN_MAX_LINE) }.getOrNull()

    /** The receiver's first answer to [hello]. */
    private fun answerTo(port: Int, hello: String): HMsg? = Socket(loopback, port).use { s ->
        s.soTimeout = 5_000
        s.line(hello)
        s.readLineOrNull()?.let(HWire::decode)
    }

    private fun waitFor(ms: Long = 3_000, ok: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + ms
        while (!ok() && System.currentTimeMillis() < until) Thread.sleep(20)
        return ok()
    }

    // 2. stop() and every connection's limits

    @Test fun stopEndsTheConnectionsBeingServed() {
        val (r, port) = receiver()
        Socket(loopback, port).use { s ->
            s.soTimeout = 6_000
            s.line(helloLine())
            assertTrue(HWire.decode(s.readLineOrNull()!!) is HMsg.Challenge)
            val t0 = System.currentTimeMillis()
            r.stop()
            assertNull(s.readLineOrNull())
            assertTrue("the connection outlived stop()", System.currentTimeMillis() - t0 < 2_000)
        }
    }

    /** A sign-in being answered as the page goes: nothing new is taken, listening starts again at once, and it ends in time. */
    @Test fun anAnswerOnItsWayOutlivesStopOnlyForItsLimit() {
        val answered = mutableListOf<Boolean>()
        val r = ConnectReceiver(
            store, pairings, name = "Prism on TEST-PC", handshakeMs = 10_000, pairWaitMs = 10_000, allowLoopback = true,
            onPeer = { pairings.markSync(it.device) }, onSyncAnswered = { _, heard -> synchronized(answered) { answered += heard } }, finishMs = 1_500,
        ).also { receivers += it }
        val port = r.start(loopback, 0)!!
        val phone = paired(r, port).apply { confirmationIsLost = true; holdsOpen = true }
        val t0 = System.currentTimeMillis()
        val call = kotlin.concurrent.thread { phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } }
        assertTrue(waitFor { store.signedIn })
        r.stop()
        assertNull(r.port)
        assertTrue("stop() waited for the answer", System.currentTimeMillis() - t0 < 1_400)
        // Open again straight away, on the same port, and another phone pairs.
        assertEquals(port, r.start(loopback, port))
        paired(r, port, ProposedPhone(device = "phone-two"))
        call.join(5_000)
        assertFalse("the connection outlived its limit", call.isAlive)
        assertTrue(waitFor { synchronized(answered) { answered.toList() } == listOf(false) })
        assertFalse(pairings.isSync(phone.device))
    }

    @Test fun aSignInArrivingAfterStopIsNotTaken() {
        val (r, port) = receiver()
        val phone = paired(r, port)
        phone.afterAuth = { _, _ -> r.stop(); true }
        assertEquals(ProposedPhone.Result.Failed("no answer"), phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null })
        assertFalse(store.signedIn)
        assertEquals("", settings.current.cookie)
    }

    @Test fun aProvedPhoneStillHasADeadlineAndBlankLinesDoNotBuyTime() {
        val (r, port) = receiver(signedMs = 1_000)
        val phone = paired(r, port)
        val held = AtomicLong(-1)
        phone.afterAuth = { _, s ->
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 8_000) {
                val wrote = runCatching { s.getOutputStream().apply { write('\n'.code); flush() } }.isSuccess
                if (!wrote) break
                Thread.sleep(100)
            }
            held.set(System.currentTimeMillis() - t0)
            false
        }
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null }
        assertTrue("the link stayed open ${held.get()} ms", held.get() in 0 until 4_000)
        assertFalse(store.signedIn)
    }

    @Test fun aSealedLineLongerThanASignInEndsTheConnection() {
        val (r, port) = receiver()
        val phone = paired(r, port)
        val long = FakeSignIn.tagged + ("padding" to "s:" + "x".repeat(70_000))
        assertEquals(ProposedPhone.Result.Failed("no answer"), phone.ask(port, ProposedPhone.Ask.SignIn(long)) { null })
        assertFalse(store.signedIn)
        // A sign-in of a normal size still goes through.
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged)) { null } is ProposedPhone.Result.Done)
    }

    @Test fun onlyOnePairingAtATimeAndTheSlotIsFreedWhenItEnds() {
        val (r, port) = receiver()
        val first = Socket(loopback, port)
        first.soTimeout = 5_000
        first.line(helloLine(device = "first-phone"))
        assertTrue(HWire.decode(first.readLineOrNull()!!) is HMsg.Challenge)
        first.line(HWire.encode(HMsg.PairRequest))
        assertEquals(HMsg.EnterCode, HWire.decode(first.readLineOrNull()!!))

        // A second pairing while the first waits for its code is turned away at once.
        val second = ProposedPhone(name = "Second")
        assertEquals(ProposedPhone.Result.Failed(SignInStrings.PAIRING_BUSY), second.ask(port, ProposedPhone.Ask.Pair) { r.pairingCode.value })

        // Once the first goes (its code is replaced at once), the next can pair.
        val shown = r.pairingCode.value
        first.close()
        assertTrue(waitFor { r.pairingCode.value != shown })
        Thread.sleep(100)
        assertTrue(second.ask(port, ProposedPhone.Ask.Pair) { r.pairingCode.value } is ProposedPhone.Result.Done)
        assertEquals(setOf(second.device), pairings.paired().keys)
    }

    // 5. A pairing kept only once proved; the hello checked; notes

    @Test fun aPairingIsKeptOnlyOnceProvedAndAFreshCodeComesBack() {
        val (r, port) = receiver()
        val phone = ProposedPhone().apply { badProofAfterPairing = true }
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { r.pairingCode.value } is ProposedPhone.Result.Failed)
        assertTrue(pairings.paired().isEmpty())
        // Not stuck on "Waiting for your phone…": a new code to pair with.
        assertTrue(waitFor { r.pairingCode.value != null })
        assertNotNull(r.pairingLink("192.168.1.20"))
        assertNull(r.note.value)
    }

    @Test fun theHelloIsChecked() {
        val (_, port) = receiver()
        assertTrue(answerTo(port, helloLine()) is HMsg.Challenge)
        val latest = com.prism.music.tr(com.prism.music.R.string.both_devices_need_the_latest_prism)
        for ((what, hello) in listOf(
            "a blank device" to helloLine(device = " "),
            "a device with |" to helloLine(device = "a|b"),
            "a long device" to helloLine(device = "d".repeat(ConnectReceiver.MAX_DEVICE + 1)),
            "a nonce not in hex" to helloLine(nonce = "zz".repeat(16)),
            "a short nonce" to helloLine(nonce = "ab".repeat(8)),
        )) assertEquals(what, HMsg.Denied(latest), answerTo(port, hello))
        // Only a phone pairs or signs in.
        assertEquals(HMsg.Denied(SignInStrings.ONLY_PHONE), answerTo(port, helloLine(kind = "tv")))
        assertEquals(HMsg.Denied(SignInStrings.ONLY_PHONE), answerTo(port, helloLine(kind = "computer")))
        assertTrue(pairings.paired().isEmpty())
    }

    @Test fun anOldPhonesHelloNeverCoversAProvedPhonesNote() {
        val (r, port) = receiver()
        paired(r, port)
        assertTrue(waitFor { r.note.value == ConnectNote.Paired("Test Pixel") })
        assertEquals(HMsg.Denied(SignInStrings.PHONE_TOO_OLD), answerTo(port, helloLine(kind = null, name = "Anyone")))
        Thread.sleep(200)
        assertEquals(ConnectNote.Paired("Test Pixel"), r.note.value)
    }

    @Test fun theUpdateNoteComesAtMostOnceInAWhile() {
        val now = AtomicLong(1_000_000)
        val (r, port) = receiver(clock = { now.get() })
        answerTo(port, helloLine(kind = null, name = "First"))
        assertTrue(waitFor { r.note.value == ConnectNote.PhoneTooOld("First") })
        answerTo(port, helloLine(kind = null, name = "Second"))
        Thread.sleep(200)
        assertEquals(ConnectNote.PhoneTooOld("First"), r.note.value)
        now.addAndGet(ConnectReceiver.TOO_OLD_NOTE_MS + 1)
        answerTo(port, helloLine(kind = null, name = "Third"))
        assertTrue(waitFor { r.note.value == ConnectNote.PhoneTooOld("Third") })
    }

    // 6. Who is let in; the accept loop

    @Test fun thisComputerItselfIsTurnedAwayOutsideTests() {
        val (r, port) = receiver(allowLoopback = false)
        assertNull(answerTo(port, helloLine()))
        assertNotNull(r.port)
    }

    @Test fun onlyTheHomeNetworkIsLetIn() {
        fun ip(s: String) = InetAddress.getByName(s)
        val home = listOf(ip("192.168.1.40") to 24)
        assertTrue(ConnectReceiver.admits(ip("192.168.1.7"), home, allowLoopback = false))
        assertFalse(ConnectReceiver.admits(ip("192.168.2.7"), home, allowLoopback = false))
        assertFalse("WSL / Docker", ConnectReceiver.admits(ip("172.29.0.5"), home, allowLoopback = false))
        assertFalse("Tailscale", ConnectReceiver.admits(ip("100.101.1.2"), home, allowLoopback = false))
        assertFalse(ConnectReceiver.admits(ip("127.0.0.1"), home, allowLoopback = false))
        assertTrue(ConnectReceiver.admits(ip("127.0.0.1"), home, allowLoopback = true))
        assertFalse(ConnectReceiver.admits(ip("127.0.0.1"), null, allowLoopback = false))
        assertFalse(ConnectReceiver.admits(ip("8.8.8.8"), null, allowLoopback = false))
        assertFalse(ConnectReceiver.admits(null, null, allowLoopback = true))
    }

    @Test fun theAppListensOnItsHomeNetworkAddressNotEveryAddress() {
        val c = SignInController(store, pairings, port = 0, address = { "127.0.0.1" }, name = "Prism on TEST-PC")
        try {
            c.openPhone()
            assertNull(c.problem.value)
            assertEquals(InetAddress.getByName("127.0.0.1"), c.receiver.boundAddress)
        } finally {
            c.close()
        }
        assertNull(c.receiver.port)
    }

    @Test fun aPassingAcceptErrorDoesNotEndListening() {
        val blips = AtomicInteger(2)
        val (_, port) = receiver(openServer = { p, b ->
            object : ServerSocket(p, 50, b) {
                override fun accept(): Socket = if (blips.getAndDecrement() > 0) throw IOException("blip") else super.accept()
            }
        })
        paired(receivers.last(), port)
        assertTrue(blips.get() < 0)
        assertEquals(1, pairings.paired().size)
    }

    @Test fun anAcceptErrorThatStaysStopsListeningAndSaysSo() {
        val said = AtomicReference<String?>(null)
        val (r, _) = receiver(onFailed = { said.set(it) }, openServer = { p, b ->
            object : ServerSocket(p, 50, b) {
                override fun accept(): Socket { Thread.sleep(5); throw IOException("gone") }
            }
        })
        assertTrue(waitFor(8_000) { said.get() != null })
        assertEquals(SignInStrings.LINK_STOPPED, said.get())
        assertNull(r.port)
        assertNull(r.pairingCode.value)
    }

    // 3. Another account is asked about

    @Test fun aSignInToAnotherAccountWaitsForTheComputersYes() {
        assertTrue(store.signInFrom(FakeSignIn.plain) is SignInResult.Done)
        val (r, port) = receiver(switchWaitMs = 5_000)
        val phone = paired(r, port)
        val other = FakeSignIn.tagged + ("account_email" to "s:other@example.com") + ("account_name" to "s:Other Listener") +
            ("data_sync_id" to "s:999||")

        fun askOnce(answer: Boolean): ProposedPhone.Result {
            val result = AtomicReference<ProposedPhone.Result>()
            val t = thread { result.set(phone.ask(port, ProposedPhone.Ask.SignIn(other)) { null }) }
            assertTrue(waitFor(5_000) { r.switch.value != null })
            val ask = r.switch.value!!
            assertEquals("Test Pixel", ask.from)
            assertEquals("listener@example.com", ask.current.email)
            assertEquals("other@example.com", ask.incoming.email)
            assertEquals("listener@example.com", store.account.value?.email) // nothing replaced while asking
            r.answerSwitch(answer)
            t.join(5_000)
            assertNull(r.switch.value)
            return result.get()
        }

        assertEquals(ProposedPhone.Result.Failed(SignInStrings.SWITCH_DECLINED), askOnce(false))
        assertEquals("listener@example.com", store.account.value?.email)
        assertEquals(FakeSignIn.COOKIE, settings.current.cookie)
        assertTrue(askOnce(true) is ProposedPhone.Result.Done)
        assertEquals("other@example.com", store.account.value?.email)

        // The same account again goes straight through (nothing to ask).
        val t0 = System.currentTimeMillis()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(other)) { null } is ProposedPhone.Result.Done)
        assertTrue(System.currentTimeMillis() - t0 < 4_000)
    }

    @Test fun stopAnswersAPendingQuestionWithNo() {
        assertTrue(store.signInFrom(FakeSignIn.plain) is SignInResult.Done)
        val (r, port) = receiver()
        val phone = paired(r, port)
        val other = FakeSignIn.tagged + ("account_email" to "s:other@example.com")
        val result = AtomicReference<ProposedPhone.Result>()
        val t = thread { result.set(phone.ask(port, ProposedPhone.Ask.SignIn(other)) { null }) }
        assertTrue(waitFor(5_000) { r.switch.value != null })
        r.stop()
        t.join(5_000)
        assertFalse(result.get() is ProposedPhone.Result.Done)
        // The question is answered on the link's own thread as it closes: give a busy computer a moment.
        assertTrue(waitFor(3_000) { r.switch.value == null })
        assertEquals("listener@example.com", store.account.value?.email)
    }
}
