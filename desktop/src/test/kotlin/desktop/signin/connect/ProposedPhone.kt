package desktop.signin.connect

import com.prism.music.connect.HLink
import com.prism.music.connect.HMsg
import com.prism.music.connect.HWire
import com.prism.music.connect.Handoff
import com.prism.music.connect.LinkKeys
import com.prism.music.connect.Passkey
import com.prism.music.connect.SealedChannel
import com.prism.music.connect.X25519
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.InetAddress
import java.net.Socket
import java.util.UUID

/**
 * The phone's calling side (HandoffPeer.request) with the change proposed for the phone in this branch's report: its
 * hello says its kind ("phone"), it reads the receiver's kind from the challenge, binds both kinds into the transcript
 * when both are there, and sends its sign-in to a TV *or a computer* it paired with before. Written at the protocol
 * level from the shared link code, so the desktop's receiver can be driven as a phone with that change would.
 */
internal class ProposedPhone(val name: String = "Test Pixel", val device: String = UUID.randomUUID().toString(), val kind: String = "phone") {
    /** Pairings this phone keeps: receiver device → key (hex). */
    val keys = HashMap<String, String>()

    sealed interface Ask {
        data object Pair : Ask
        /** [sync]: the link asked for sync (`y=1`), as the phone's Handoff sends it. */
        data class SignIn(val values: Map<String, String>, val sync: Boolean = false) : Ask
        /** Settings → Sync without a sign-in: pair, then ask the computer to mark it (sealed, with the account check). */
        data object SyncPair : Ask
        data class Other(val msg: HMsg) : Ask
    }

    sealed interface Result {
        data class Done(val device: String, val tv: Boolean, val kind: String) : Result
        data class Failed(val reason: String) : Result
        data object Unpaired : Result
    }

    /** Tests: after pairing, prove a wrong key instead of the new one. */
    var badProofAfterPairing = false

    /**
     * Tests: called once the receiver accepted the proof and the line is sealed, before the request goes. False ends
     * the call there ("stopped").
     */
    var afterAuth: ((HLink, Socket) -> Boolean)? = null

    /** Tests: the request goes, and the line drops before this phone has read the answer. */
    var losesTheAnswer = false

    /** It says [HMsg.Ok] back once it has a sync mark's answer, as the phone does (false: a Prism from before that). */
    var acks = true

    /** Tests: it got the answer, but its word that it did never arrives; with [holdsOpen], the line stays open too. */
    var confirmationIsLost = false
    var holdsOpen = false

    /** This phone's YouTube account key (SyncAccount.key) for sync's account check; null: signed out. */
    var account: String? = null

    /** Tests: the raw lines the receiver sent in the clear (before the channel is sealed). */
    val clearLines = mutableListOf<String>()

    /** What the receiver last said in its challenge. */
    var lastChallengeTv: Boolean? = null
    var lastChallengeKind: String? = null

    fun ask(port: Int, ask: Ask, code: () -> String?): Result = Socket(InetAddress.getLoopbackAddress(), port).use { s ->
        s.soTimeout = 15_000
        val link = HLink(s)
        val mine = X25519.newPrivateKey()
        val myKey = LinkKeys.hex(X25519.publicKey(mine))
        val nonce = LinkKeys.hex(LinkKeys.nonce())
        val hello = HWire.json.encodeToJsonElement(HMsg.serializer(), HMsg.Hello(name, device, Handoff.VERSION, myKey, nonce, false)).jsonObject
        val helloLine = HWire.json.encodeToString(JsonObject.serializer(), JsonObject(if (kind.isEmpty()) hello else hello + ("kind" to JsonPrimitive(kind))))
        s.getOutputStream().apply { write((helloLine + "\n").toByteArray()); flush() }
        clearLines += helloLine
        val line = ConnectReceiver.readRawLine(s.getInputStream(), HLink.PLAIN_MAX_LINE) ?: return Result.Failed("no answer")
        clearLines += line
        val ch = when (val m = HWire.decode(line)) {
            is HMsg.Challenge -> m
            is HMsg.Denied -> return Result.Failed(m.reason)
            else -> return Result.Failed("no answer")
        }
        val theirKind = ConnectReceiver.kindOf(line)
        lastChallengeTv = ch.tv
        lastChallengeKind = theirKind
        val theirKey = LinkKeys.unhex(ch.key)?.takeIf { it.size == 32 } ?: return Result.Failed("bad key")
        val shared = X25519.shared(mine, theirKey) ?: return Result.Failed("bad key")
        // The phone's transcript, plus the kinds when both sides said one (the proposal).
        var t = "v${Handoff.VERSION}|$device|${ch.device}|$myKey|${ch.key}|$nonce|${ch.nonce}|0${if (ch.tv) 1 else 0}"
        if (kind.isNotEmpty() && theirKind.isNotEmpty()) t += "|k:$kind,$theirKind"
        var pairingKey = keys[ch.device]?.let(LinkKeys::unhex)
        if (ask is Ask.SignIn) {
            if (!ch.tv && theirKind != "computer") return Result.Failed("not a TV or a computer")
            if (pairingKey == null) return Result.Failed("pair first")
        }
        if (pairingKey == null) {
            link.send(HMsg.PairRequest)
            when (val r = link.read()) {
                HMsg.EnterCode -> Unit
                is HMsg.Denied -> return Result.Failed(r.reason)
                else -> return Result.Failed("no answer")
            }
            val c = code()?.takeIf { it.length == 6 } ?: return Result.Failed("cancelled")
            if (!confirm(link, c, X25519.publicKey(mine), theirKey)) return Result.Failed("code didn't match")
            when (val r = link.read()) {
                HMsg.Paired -> Unit
                is HMsg.Denied -> return Result.Failed(r.reason)
                else -> return Result.Failed("no answer")
            }
            pairingKey = LinkKeys.pairingKey(shared, t)
            keys[ch.device] = LinkKeys.hex(pairingKey)
            if (badProofAfterPairing) {
                link.send(HMsg.Auth(LinkKeys.proof(ByteArray(32) { 7 }, "c", t)))
                return Result.Failed(if (link.read() == null) "no answer" else "answered")
            }
        }
        link.send(HMsg.Auth(LinkKeys.proof(pairingKey, "c", t)))
        when (val r = link.read()) {
            is HMsg.AuthOk -> if (!LinkKeys.same(LinkKeys.proof(pairingKey, "s", t).toByteArray(), r.mac.toByteArray())) return Result.Failed("impostor")
            is HMsg.Denied -> return if (r.unpaired) Result.Unpaired else Result.Failed(r.reason)
            else -> return Result.Failed("no answer")
        }
        val (toReceiver, toCaller) = LinkKeys.sessionKeys(shared, pairingKey, t)
        link.channel = SealedChannel(sendKey = toReceiver, receiveKey = toCaller)
        afterAuth?.let { if (!it(link, s)) return Result.Failed("stopped") }
        val msg = when (ask) {
            Ask.Pair -> { link.send(HMsg.Ok); return Result.Done(ch.device, ch.tv, theirKind) }
            Ask.SyncPair -> HMsg.SyncMark(com.prism.music.sync.control.SyncAccountCheck.prove(toReceiver, account?.let { com.prism.music.sync.control.SyncIdentity.Known(it) } ?: com.prism.music.sync.control.SyncIdentity.SignedOut, caller = true), ack = acks)
            is Ask.SignIn -> HMsg.SignIn(ask.values, "listener@example.com", ask.sync, ack = acks && ask.sync)
            is Ask.Other -> ask.msg
        }
        link.send(msg)
        if (losesTheAnswer) return Result.Failed("lost")
        when (val r = link.read()) {
            HMsg.Ok, HMsg.SyncMarked -> {
                if (confirmationIsLost) { if (holdsOpen) link.read() }
                else if (acks && (ask == Ask.SyncPair || (ask as? Ask.SignIn)?.sync == true)) link.send(HMsg.Ok)
                Result.Done(ch.device, ch.tv, theirKind)
            }
            is HMsg.Denied -> Result.Failed(r.reason)
            else -> Result.Failed("no answer")
        }
    }

    /** The caller's half of the code's rounds (HandoffPeer.confirmCode with caller = true). */
    private fun confirm(link: HLink, code: String, own: ByteArray, other: ByteArray): Boolean {
        for (round in 0 until Passkey.ROUNDS) {
            val bit = Passkey.bit(code, round)
            val n = LinkKeys.nonce()
            link.send(HMsg.Commit(Passkey.commit(n, "c", own, other, bit)))
            val theirCommit = (link.read() as? HMsg.Commit)?.c ?: return false
            link.send(HMsg.Reveal(LinkKeys.hex(n)))
            val revealed = (link.read() as? HMsg.Reveal)?.n?.let(LinkKeys::unhex) ?: return false
            if (!Passkey.opens(theirCommit, revealed, "s", other, own, bit)) return false
        }
        return true
    }
}
