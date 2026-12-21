package com.prism.music.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A "computer" kind in Prism Connect (1.8.9.6, plan 2.1): a phone signs a computer in (never "Bring your Prism"), a
 * device that sends no kind (an older phone or TV) pairs on the transcript it always had, and a kind that only one side
 * counts fails closed.
 */
class ComputerKindTest {
    private class Device(
        override val name: String, override val device: String,
        override val isTv: Boolean = false, override val kind: String = if (isTv) "tv" else "phone",
    ) : HandoffLocal {
        val secrets = ConcurrentHashMap<String, String>()
        @Volatile var code: String? = null
        val signIns = CopyOnWriteArrayList<Map<String, String>>()
        /** What each device was at pairing, as connect/Handoff.kt keeps it ("t:" in its prefs). */
        val kinds = ConcurrentHashMap<String, String>()
        /** Every [pairedKind] call, in order. */
        val pairedKinds = CopyOnWriteArrayList<Pair<String, String>>()
        override fun kindOf(device: String): String? = kinds[device]
        override fun pairedKind(device: String, kind: String) { pairedKinds += device to kind; if (secrets.containsKey(device)) kinds.putIfAbsent(device, kind) }
        override fun secretFor(device: String) = secrets[device]
        override fun savePairing(device: String, name: String, secret: String) { secrets[device] = secret; kinds.remove(device) }
        override fun forget(device: String) { secrets.remove(device); kinds.remove(device) }
        override fun showCode(code: String?, from: String) = Unit
        override fun pairingCode(from: String): String? = code
        override fun snapshot(): HandoffSnapshot? = null
        override fun takeOver(s: HandoffSnapshot, from: String): String? = null
        override fun stepAside() = Unit
        override fun signIn(values: Map<String, String>, account: String, from: String): String? { signIns += values; return null }
    }

    private fun <T> session(receiver: Device, run: (HLink) -> T): T {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val peer = HandoffPeer(receiver)
        val t = thread { runCatching { server.accept().use { s -> HLink(s).use { peer.serve(it) } } } }
        try {
            return HLink(Socket(InetAddress.getLoopbackAddress(), server.localPort)).use(run)
        } finally {
            t.join(10_000)
            server.close()
        }
    }

    private val values = mapOf("cookie" to "s:SAPISID=abc")

    @Test fun aComputerGetsTheSignInAndNeverBring() {
        val pc = Device("My PC", "pc-1", kind = "computer").apply { code = "482913" }
        val phone = Device("Pixel", "phone-1")
        val paired = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } }
        assertEquals(HandoffResult.Done(peer = LinkPeer("pc-1", "My PC", tv = false, computer = true)), paired)
        val r = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a")) { error("no code") } }
        assertEquals(HandoffResult.Done(), r)
        assertEquals(values, pc.signIns.single())
        // Bring and Follow stay TV-only.
        val bring = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Bring(BringSource(1, "ab".repeat(32)) { error("never read") })) { null } }
        assertTrue("$bring", bring is HandoffResult.Failed)
        val follow = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Follow(FollowState(emptyList(), 0, false))) { null } }
        assertTrue("$follow", follow is HandoffResult.Failed)
    }

    /**
     * A sign-in that asks for sync says it was heard ([HMsg.SignIn.ack]): a computer whose Prism doesn't know that (it
     * answers Ok and hangs up, as here) still counts as done, and a message from before it reads as "doesn't say so".
     */
    @Test fun aSyncSignInStillWorksWithAComputerThatDoesNotWaitToBeHeard() {
        val pc = Device("My PC", "pc-1", kind = "computer").apply { code = "482913" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        assertEquals(HandoffResult.Done(), session(pc) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a", sync = true)) { null } })
        assertEquals(HMsg.SignIn(values, "a", sync = true, ack = false), HWire.decode("""{"t":"sign_in","values":{"cookie":"s:SAPISID=abc"},"account":"a","sync":true}"""))
        assertEquals(HMsg.SyncMark("out", ack = false), HWire.decode("""{"t":"sync_mark","acct":"out"}"""))
        // A field this Prism doesn't know is skipped, as an older one skips "ack".
        assertEquals(HMsg.SyncMark("out"), HWire.decode("""{"t":"sync_mark","acct":"out","later":true}"""))
    }

    @Test fun bothSidesKeepWhatTheOtherWasAtPairingOnly() {
        val pc = Device("My PC", "pc-1", kind = "computer").apply { code = "482913" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        assertEquals("computer", phone.kinds["pc-1"])
        assertEquals("phone", pc.kinds["phone-1"])
        // A later connection keeps nothing new (no upgrade from what a device says).
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Now) { null } } is HandoffResult.Playing)
        assertEquals(1, phone.pairedKinds.size)
        assertEquals(1, pc.pairedKinds.size)
        // A caller that doesn't prove its key is never kept.
        val stranger = Device("Stranger", "s-1").apply { secrets["pc-1"] = "00".repeat(32) }
        assertTrue(session(pc) { HandoffPeer(stranger).request(it, HandoffRequest.Now) { null } } !is HandoffResult.Done)
        assertNull(pc.kinds["s-1"])
        assertTrue(stranger.pairedKinds.isEmpty())
        // A TV is kept as a TV.
        val tv = Device("TV", "tv-1", isTv = true).apply { code = "135790" }
        assertTrue(session(tv) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { tv.code } } is HandoffResult.Done)
        assertEquals("tv", phone.kinds["tv-1"])
        assertEquals("phone", tv.kinds["phone-1"])
    }

    @Test fun aTvPairingThatLaterSaysComputerGetsNothing() {
        val tv = Device("TV", "tv-1", isTv = true).apply { code = "135790" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(tv) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { tv.code } } is HandoffResult.Done)
        val key = phone.secrets.getValue("tv-1")
        // The same device, same key, now saying it is a computer: the phone refuses it when it answers...
        val turned = Device("TV", "tv-1", kind = "computer").apply { secrets["phone-1"] = tv.secrets.getValue("phone-1"); kinds["phone-1"] = "phone" }
        val r = session(turned) { HandoffPeer(phone).request(it, HandoffRequest.Now) { null } }
        assertTrue("$r", r is HandoffResult.Failed)
        // ...and when it calls: the phone (as receiver) denies it, whatever key it proves.
        val phoneAnswers = Device("Pixel", "phone-1").apply { secrets["tv-1"] = key; kinds["tv-1"] = "tv" }
        val called = session(phoneAnswers) { HandoffPeer(turned).request(it, HandoffRequest.Now) { null } }
        // (Told it isn't paired: only a pairing again, with a code, would get it anything.)
        assertEquals(HandoffResult.Unpaired, called)
        // Kept as it was.
        assertEquals("tv", phone.kinds["tv-1"])
        assertEquals("tv", phoneAnswers.kinds["tv-1"])
        // Pairing again with a code is the only way a device becomes something else, and it starts over.
        val pc = Device("PC", "tv-1", kind = "computer").apply { code = "246810" }
        val plain = session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } }
        assertTrue("with the kept key it is still refused: $plain", plain is HandoffResult.Failed)
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair, HandoffExpect(device = "tv-1", repair = true)) { pc.code } } is HandoffResult.Done)
        assertEquals("computer", phone.kinds["tv-1"])
        assertNotEquals(key, phone.secrets["tv-1"])
    }

    @Test fun aTvNeverSaysComputer() {
        assertTrue(HandoffPeer.contradicts(null, tv = true, kind = "computer"))
        assertTrue(HandoffPeer.contradicts("", tv = true, kind = "computer"))
        assertFalse(HandoffPeer.contradicts(null, tv = true, kind = "tv"))
        assertFalse(HandoffPeer.contradicts(null, tv = false, kind = "computer"))
        assertTrue(HandoffPeer.contradicts("tv", tv = false, kind = "computer"))
        assertTrue(HandoffPeer.contradicts("phone", tv = false, kind = "computer"))
        assertFalse(HandoffPeer.contradicts("phone", tv = false, kind = "phone"))
        assertFalse(HandoffPeer.contradicts("tv", tv = true, kind = ""))
        // An older Prism (nothing said at pairing) is held only to the first rule.
        assertFalse(HandoffPeer.contradicts("", tv = false, kind = "phone"))
        // A TV calling with "computer" is denied before anything else.
        val phone = Device("Pixel", "phone-1").apply { code = "112233" }
        val liar = Device("TV", "tv-9", isTv = true, kind = "computer")
        val r = session(phone) { HandoffPeer(liar).request(it, HandoffRequest.Pair) { phone.code } }
        assertTrue("$r", r is HandoffResult.Failed)
        assertTrue(phone.secrets.isEmpty())
        // And a phone never takes one as an answer.
        val tvPc = Device("TV", "tv-8", isTv = true, kind = "computer").apply { code = "445566" }
        val r2 = session(tvPc) { HandoffPeer(Device("Pixel", "phone-2")).request(it, HandoffRequest.Pair) { tvPc.code } }
        assertTrue("$r2", r2 is HandoffResult.Failed)
    }

    @Test fun afterPairingAComputerEndsInTheSignInAskNeverBring() {
        val pc = LinkPeer("pc-1", "PC", tv = false, computer = true)
        val tv = LinkPeer("tv-1", "TV", tv = true)
        val phone = LinkPeer("p-1", "Phone", tv = false)
        assertEquals(Handoff.AfterPair.SIGN_IN, Handoff.afterPair(pc, signInAsked = true, loggedIn = true))
        // No sign-in to give, or none asked for: a computer gets nothing (a TV would be offered Bring).
        assertEquals(Handoff.AfterPair.NOTHING, Handoff.afterPair(pc, signInAsked = true, loggedIn = false))
        assertEquals(Handoff.AfterPair.NOTHING, Handoff.afterPair(pc, signInAsked = false, loggedIn = true))
        assertEquals(Handoff.AfterPair.BRING, Handoff.afterPair(tv, signInAsked = false, loggedIn = true))
        assertEquals(Handoff.AfterPair.SIGN_IN, Handoff.afterPair(tv, signInAsked = true, loggedIn = true))
        assertEquals(Handoff.AfterPair.NOTHING, Handoff.afterPair(phone, signInAsked = true, loggedIn = true))
    }

    @Test fun aPeerWithoutAKindUsesTodaysTranscript() {
        val p = HandoffPeer(Device("x", "x"))
        val today = "v${Handoff.VERSION}|cd|rd|ck|rk|cn|rn|01"
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true))
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "", ""))
        // One side's kind alone changes nothing (old phones and TVs pair as before)...
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "phone", ""))
        assertEquals(today, p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "", "tv"))
        // ...and both together are bound in.
        assertEquals("$today|k:phone,tv", p.transcript("cd", "rd", "ck", "rk", "cn", "rn", false, true, "phone", "tv"))
    }

    @Test fun newAndOldDevicesStillPairAndSignInATv() {
        val oldTv = Device("Old TV", "tv-1", isTv = true, kind = "").apply { code = "135790" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(oldTv) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { oldTv.code } } is HandoffResult.Done)
        assertEquals(HandoffResult.Done(), session(oldTv) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a")) { null } })
        // An old phone (no kind) with a new computer.
        val pc = Device("PC", "pc-1", kind = "computer").apply { code = "246810" }
        val oldPhone = Device("Old phone", "old-1", kind = "")
        assertTrue(session(pc) { HandoffPeer(oldPhone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        // An old device that is not a TV never counts as a computer: a sign-in to it is refused as before.
        val oldOther = Device("Old phone 2", "o2", kind = "")
        assertTrue(session(oldOther) { HandoffPeer(phone).request(it, HandoffRequest.SignIn(values, "a")) { null } } is HandoffResult.Failed)
    }

    /** A hand-made caller: [kindSent] in its hello, its proof over a transcript with [kindProved] (null: no kind). */
    private fun rawCall(receiver: Device, pairingKey: ByteArray, callerDevice: String, kindSent: String, kindProved: String?): HMsg? =
        session(receiver) { link ->
            val mine = X25519.newPrivateKey()
            val myKey = LinkKeys.hex(X25519.publicKey(mine))
            val nonce = LinkKeys.hex(LinkKeys.nonce())
            link.send(HMsg.Hello("Pixel", callerDevice, Handoff.VERSION, myKey, nonce, false, kindSent))
            val ch = link.read() as HMsg.Challenge
            val t = HandoffPeer(Device("x", "x")).transcript(callerDevice, ch.device, myKey, ch.key, nonce, ch.nonce, false, ch.tv, kindProved ?: "", if (kindProved != null) ch.kind else "")
            link.send(HMsg.Auth(LinkKeys.proof(pairingKey, "c", t)))
            link.read()
        }

    @Test fun aKindOnOneSideAloneFailsClosed() {
        val pc = Device("PC", "pc-1", kind = "computer").apply { code = "112233" }
        val phone = Device("Pixel", "phone-1")
        assertTrue(session(pc) { HandoffPeer(phone).request(it, HandoffRequest.Pair) { pc.code } } is HandoffResult.Done)
        val key = LinkKeys.unhex(phone.secrets["pc-1"]!!)
        assertNotNull(key)
        // Control: a hand-made caller that says "phone" and proves over the matching transcript is let in.
        assertTrue(rawCall(pc, key!!, "phone-1", kindSent = "phone", kindProved = "phone") is HMsg.AuthOk)
        // Says a kind, proves over the old transcript (a kind stripped or added in the middle): refused.
        assertTrue(rawCall(pc, key, "phone-1", kindSent = "phone", kindProved = null) is HMsg.Denied)
        // Says nothing, proves over a transcript with a kind: refused.
        assertTrue(rawCall(pc, key, "phone-1", kindSent = "", kindProved = "phone") is HMsg.Denied)
    }

    @Test fun helloAndChallengeWithoutAKindStillDecode() {
        val hello = HWire.decode("""{"t":"hello","name":"Old","device":"o-1","version":2,"key":"ab","nonce":"cd","tv":true}""")
        assertEquals("", (hello as HMsg.Hello).kind)
        assertTrue(hello.tv)
        val ch = HWire.decode("""{"t":"challenge","name":"Old","device":"o-1","nonce":"cd","key":"ab"}""")
        assertEquals("", (ch as HMsg.Challenge).kind)
        // And a kind round-trips.
        assertEquals("computer", (HWire.decode(HWire.encode(HMsg.Challenge("PC", "pc", "n", "k", false, "computer"))) as HMsg.Challenge).kind)
    }
}
