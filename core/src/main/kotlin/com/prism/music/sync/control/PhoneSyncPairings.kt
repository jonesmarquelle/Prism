package com.prism.music.sync.control

import com.prism.music.core.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's sync pairings, kept beside its Prism Connect pairings in the "connect_handoff" prefs (seen here through
 * [KeyValueStore]): the pairing's key is `k:<id>`, its name `n:<id>`, the sync mark `y:<id>` = "1", and `ys:<id>`
 * when the pair is suspended (another YouTube account, [SyncAccountCheck]). Plain Kotlin so
 * the desktop's tests can run the phone's side too. [forgetPairing] is Handoff.forget (it removes `k:`, `n:` and `y:`
 * and then calls [refresh]); Handoff calls [refresh] after every pairing saved too.
 */
class PhoneSyncPairings(
    private val store: KeyValueStore,
    private val forgetPairing: (String) -> Unit = { id -> store.remove("k:$id"); store.remove("n:$id"); store.remove(markKey(id)) },
    /** This phone's YouTube account now ([SyncAccount.key]), or null when signed out. */
    private val account: () -> String? = { null },
) : SyncPairings {
    private val _peers = MutableStateFlow(read())
    override val peers: StateFlow<List<SyncPeer>> = _peers.asStateFlow()
    private val _suspended = MutableStateFlow(readSuspended())
    override val suspended: StateFlow<Set<String>> = _suspended.asStateFlow()

    override fun mark(peer: SyncPeer) {
        if (store.getString("k:${peer.id}") == null) return
        store.putString(markKey(peer.id), "1")
        store.remove(SUSPENDED + peer.id)
        // Each mark keeps the account it was made under (a hash); made while the id isn't known, it has none and takes
        // the next one that arrives ([accountChanged]), never an older account's.
        val now = account()
        if (now != null) store.putString(ACCOUNT_OF + peer.id, SyncAccount.stored(now)) else store.remove(ACCOUNT_OF + peer.id)
        refresh()
    }

    /**
     * The phone's account key is now [now] (its data sync id): marks made under another account are dropped (those
     * computers have to scan again); marks made while the id wasn't known take [now]. Null (signed out, or the id not
     * known yet) changes nothing: absent to present is no change. True when marks were dropped.
     */
    fun accountChanged(now: String?): Boolean {
        now ?: return false
        val mine = SyncAccount.stored(now)
        val legacy = store.getString(ACCOUNT)
        var dropped = false
        for (id in markedIds()) {
            val was = store.getString(ACCOUNT_OF + id) ?: legacy
            when {
                was == null -> store.putString(ACCOUNT_OF + id, mine)
                was == mine -> if (store.getString(ACCOUNT_OF + id) == null) store.putString(ACCOUNT_OF + id, mine)
                else -> { unmark(id); dropped = true }
            }
        }
        store.remove(ACCOUNT)
        refresh()
        return dropped
    }

    /**
     * The phone signed in to another account than before, straight from it (the caller can tell even while the new id
     * isn't known yet, e.g. when its fetch failed): every mark goes, and the account records with them. Marks made
     * after this take the new account when its id arrives.
     */
    fun accountSwitched() {
        markedIds().forEach(::unmark)
        store.remove(ACCOUNT)
        refresh()
    }

    private fun markedIds(): List<String> = store.all().keys.filter { it.startsWith(MARK) }.map { it.removePrefix(MARK) }

    private fun unmark(id: String) {
        store.remove(markKey(id)); store.remove(SUSPENDED + id); store.remove(ACCOUNT_OF + id)
    }

    override fun forget(id: String) {
        forgetPairing(id)
        unmark(id)
        refresh()
    }

    override fun suspend(id: String) {
        if (!isSync(id)) return
        store.putString(SUSPENDED + id, "1")
        refresh()
    }

    override fun keyFor(id: String): String? = if (isSync(id) && store.getString(SUSPENDED + id) == null) store.getString("k:$id") else null

    fun isSync(id: String): Boolean = store.getString(markKey(id)) == "1" && store.getString("k:$id") != null

    /** Reads the marks again (after a pairing was saved or forgotten elsewhere). */
    fun refresh() { _peers.value = read(); _suspended.value = readSuspended() }

    private fun readSuspended(): Set<String> =
        store.all().keys.filter { it.startsWith(SUSPENDED) }.map { it.removePrefix(SUSPENDED) }.filter(::isSync).toSet()

    private fun read(): List<SyncPeer> {
        val all = store.all()
        return all.keys.filter { it.startsWith(MARK) && all[it] == "1" }.map { it.removePrefix(MARK) }
            .filter { all["k:$it"] != null }
            .map { SyncPeer(it, all["n:$it"] ?: it) }
            .sortedBy { it.name.lowercase() }
    }

    companion object {
        private const val MARK = "y:"
        /** A sync pairing suspended: synced with another YouTube account ([SyncAccountCheck]); a new sync pairing lifts it. */
        private const val SUSPENDED = "ys:"
        /** Before per-mark records: the one account (hashed) all marks were made under; read once, then removed. */
        const val ACCOUNT = "sync_account"
        /** The account (hashed) a mark was made under: `ya:<id>`; none while the id wasn't known. */
        private const val ACCOUNT_OF = "ya:"
        fun markKey(id: String) = MARK + id

        /** Kept in the same prefs: the playlists offer (D2) has been asked once on this phone. */
        const val OFFER_ASKED = "sync_offer_asked"

        /**
         * After a pairing from a QR link: a sync pairing when the other side is a computer and the link asked for sync
         * (Settings → Sync's QR, `y=1`). The sign-in page's QR (`s=1`) becomes one only once the sign-in is taken
         * ([afterSignIn]).
         */
        fun afterLinkPair(computer: Boolean, syncAsked: Boolean): Boolean = computer && syncAsked

        /**
         * Whether a QR link that asked for sync ([syncAsked]) pairs for sync in its own session (the computer marks its
         * side first): always without a sign-in asked ([signInAsked]: `y=1` alone, or typed), and also when the link asked
         * for one too (`s=1&y=1`, the computer signed out) but this phone has none to give ([signedIn] false): two
         * signed-out devices sync with each other (their account check is pending, which is allowed).
         */
        fun syncPairNow(syncAsked: Boolean, signInAsked: Boolean, signedIn: Boolean): Boolean =
            syncAsked && (!signInAsked || !signedIn)

        /**
         * After the phone's sign-in was taken: a computer whose QR asked for sync (`y=1` beside `s=1`) is a sync
         * pairing from then on; a TV never, nor a computer whose link didn't ask (a Prism for Windows from before sync).
         */
        fun afterSignIn(computer: Boolean, syncAsked: Boolean): Boolean = computer && syncAsked

        /**
         * After a pairing from Settings → Sync's QR (`y=1` alone, the computer signed in already): refused when both
         * sides are signed in to different YouTube accounts ([SyncAccountCheck.Verdict.OTHER]); PENDING (either side signed
         * out, or its data sync id not known yet) is fine, since Prism's own data isn't the account's.
         */
        fun accountsAllow(verdict: SyncAccountCheck.Verdict): Boolean = verdict != SyncAccountCheck.Verdict.OTHER

        /** The playlists offer's "asked once" flag in [store]. */
        fun offerOnce(store: KeyValueStore): OnceFlag = OnceFlag {
            synchronized(store) {
                if (store.getString(OFFER_ASKED) == "1") false else { store.putString(OFFER_ASKED, "1"); true }
            }
        }
    }
}

/** What a listener types on the phone when the camera can't read the computer's QR (Settings → Sync on both). */
object SyncTyping {
    /** Prism Connect's port (Handoff.PORT); a computer shows ":port" only when it listens on another. */
    const val DEFAULT_PORT = 47321

    /** "192.168.1.5" or "192.168.1.5:47322" → host and port; null when it isn't an address. */
    fun hostAndPort(typed: String): Pair<String, Int>? {
        val t = typed.trim()
        if (t.isEmpty() || t.length > 60 || t.any { it.isWhitespace() || it == '/' || it == '@' }) return null
        val colon = t.lastIndexOf(':')
        // One colon: host and port. More (IPv6): the whole is the host.
        if (colon > 0 && t.indexOf(':') == colon) {
            val port = t.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            return t.substring(0, colon) to port
        }
        return t to DEFAULT_PORT
    }
}

/**
 * Which YouTube account a device is signed in to, as sync compares them (plan-sync.md, the owner's decisions of 15 Dec):
 * only the data sync id, never the email (which can change, and which one side may not know). Never sent as it is:
 * a device keeps [stored] (a hash) and proves it on a link with [SyncAccountCheck].
 */
object SyncAccount {
    /**
     * The account's key: the data sync id (its parts without the empty ones, so "abc||" and "abc" are one account);
     * null when signed out or not known yet ([identity] tells the two apart).
     */
    fun key(dataSyncId: String?): String? =
        dataSyncId?.split("||")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.joinToString("||")

    /** Where this device stands for the check: signed out, signed in with the id not known yet, or signed in to [key]. */
    fun identity(signedIn: Boolean, dataSyncId: String?): SyncIdentity =
        if (!signedIn) SyncIdentity.SignedOut else key(dataSyncId)?.let(SyncIdentity::Known) ?: SyncIdentity.Unknown

    /** How a device keeps the account its marks were made under (a hash, not the account itself). */
    fun stored(key: String): String = hex(java.security.MessageDigest.getInstance("SHA-256").digest("prism-sync-marks|$key".toByteArray()))

    internal fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}

/** A device's side of the account check: three states, never two (round 3: "not known" is not "signed out"). */
sealed interface SyncIdentity {
    /** Signed out: Prism's own data isn't any account's, so sync is allowed. */
    data object SignedOut : SyncIdentity
    /** Signed in, but the data sync id isn't known yet (fillIn or ensureSyncAccount still to bring it): hold. */
    data object Unknown : SyncIdentity
    /** Signed in to [key] ([SyncAccount.key]). */
    data class Known(val key: String) : SyncIdentity

    /** The account key, when known. */
    val keyOrNull: String? get() = (this as? Known)?.key
}

/**
 * Sync's account check (plan-sync.md, decisions of 15 Dec), made inside a sealed Prism Connect session: at the pairing
 * (HMsg.SyncMark) and again at the start of EVERY sync session, before its first data frame, so a sign-in to another
 * account on either side, seen or not by the other, is caught the next time they talk.
 *
 * Each side sends [prove] for its own [SyncIdentity] and checks the other's with [verify]. A known account goes as an
 * HMAC keyed by the session's key, so it says nothing to anyone outside the session, can't be replayed into another
 * session, and can't be blanked by anyone in between (the channel is sealed). [prove]'s caller flag keeps the two
 * directions apart, so a side can't hand back the other's own proof.
 *
 * - [Verdict.SAME]: both signed in to one account: go.
 * - [Verdict.PENDING]: either side signed out: go (Prism's own data isn't the account's).
 * - [Verdict.HOLD]: neither side signed out, and either side's id isn't known yet: no data this session, nothing
 *   suspended; try again at the next session.
 * - [Verdict.OTHER]: both signed in, to different accounts: the pair is suspended on both sides, no data.
 */
object SyncAccountCheck {
    enum class Verdict { SAME, OTHER, PENDING, HOLD }

    /** What a session does after [settle]: [GO] exchanges data; [HOLD] and [SUSPENDED] send none and end it. */
    enum class Outcome { GO, HOLD, SUSPENDED }

    private const val SIGNED_OUT = "out"
    private const val NOT_KNOWN = "hold"

    /** What this side sends for [me]. [sessionKey]: a key both sides of this session hold; [caller]: this side opened it. */
    fun prove(sessionKey: ByteArray, me: SyncIdentity, caller: Boolean): String = when (me) {
        SyncIdentity.SignedOut -> SIGNED_OUT
        SyncIdentity.Unknown -> NOT_KNOWN
        is SyncIdentity.Known -> SyncAccount.hex(mac(sessionKey, "${if (caller) "c" else "s"}|${me.key}"))
    }

    /**
     * Checks [theirProof] (sent by the caller when [theyAreCaller]) against [me], in constant time. A proof that is none
     * of the three (empty, or garbled) counts as "not known": HOLD, never a pass.
     */
    fun verify(sessionKey: ByteArray, me: SyncIdentity, theirProof: String, theyAreCaller: Boolean): Verdict {
        val theyAreOut = theirProof == SIGNED_OUT
        val theyAreKnown = theirProof.length == 64 && theirProof.all { it in '0'..'9' || it in 'a'..'f' }
        return when {
            me == SyncIdentity.SignedOut || theyAreOut -> Verdict.PENDING
            me !is SyncIdentity.Known || !theyAreKnown -> Verdict.HOLD
            java.security.MessageDigest.isEqual(prove(sessionKey, me, theyAreCaller).toByteArray(), theirProof.toByteArray()) -> Verdict.SAME
            else -> Verdict.OTHER
        }
    }

    /**
     * What a sync session does with the [verdict] for [peer]: OTHER suspends the pair here (the other side sees the same
     * verdict and suspends its own); HOLD changes nothing. Only [Outcome.GO] lets data go either way.
     */
    fun settle(verdict: Verdict, peer: SyncPeer, pairings: SyncPairings): Outcome = when (verdict) {
        Verdict.SAME, Verdict.PENDING -> Outcome.GO
        Verdict.HOLD -> Outcome.HOLD
        Verdict.OTHER -> { pairings.suspend(peer.id); Outcome.SUSPENDED }
    }

    private fun mac(sessionKey: ByteArray, text: String): ByteArray {
        // A key of its own for this use, from the session's key.
        val k = hmac(sessionKey, "prism-sync-account-check".toByteArray())
        return hmac(k, text.toByteArray())
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}

/**
 * A sign-in as the phone sees it, for telling a switch to another account from the same one (the desktop has its own
 * AccountChange with the same rules). Only compared in memory; never stored or sent.
 */
data class SyncSession(val cookie: String, val authUser: Int, val dataSyncId: String, val email: String) {
    companion object {
        /** Null when signed out. */
        fun of(signedIn: Boolean, cookie: String, authUser: Int, dataSyncId: String, email: String): SyncSession? =
            if (signedIn) SyncSession(cookie, authUser, dataSyncId, email.trim()) else null

        /**
         * Signed in to another account straight from [before] (never through a sign-out): the same session is the same
         * account unless its channel, or a data sync id or email both know, changed; another session is the same account only when
         * the email or the data sync id both know say so (not knowing counts as another).
         */
        fun switched(before: SyncSession?, now: SyncSession?): Boolean {
            if (before == null || now == null) return false
            val a = SyncAccount.key(before.dataSyncId)
            val b = SyncAccount.key(now.dataSyncId)
            val emails = before.email.isNotEmpty() && now.email.isNotEmpty()
            // The phone saves a new session before its account info, so an email both know that changes later counts too.
            if (before.cookie == now.cookie) return before.authUser != now.authUser || (a != null && b != null && a != b) ||
                (emails && !before.email.equals(now.email, ignoreCase = true))
            val ids = a != null && b != null
            if (!emails && !ids) return true
            if (emails && !before.email.equals(now.email, ignoreCase = true)) return true
            return ids && a != b
        }
    }
}
