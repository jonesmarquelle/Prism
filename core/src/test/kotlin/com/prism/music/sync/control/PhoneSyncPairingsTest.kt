package com.prism.music.sync.control

import com.prism.music.core.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's sync marks beside its Connect pairings ("connect_handoff": k:, n:, y:) and the once-only offer flag. */
class PhoneSyncPairingsTest {
    private val prefs = MemoryStore(mapOf("me" to "phone-1", "k:pc-1" to "aa", "n:pc-1" to "Prism on DESK", "k:tv-1" to "bb", "n:tv-1" to "Living room"))

    @Test fun onlyAPairedDeviceIsMarkedAndItsNameComesFromThePairing() {
        val p = PhoneSyncPairings(prefs)
        p.mark(SyncPeer("pc-1", "ignored"))
        p.mark(SyncPeer("nobody", "Nobody"))
        assertEquals(listOf(SyncPeer("pc-1", "Prism on DESK")), p.peers.value)
        assertEquals("aa", p.keyFor("pc-1"))
        assertNull(p.keyFor("tv-1"))
        assertEquals("1", prefs.getString("y:pc-1"))
        // Read again from the prefs (a restart).
        assertEquals(listOf(SyncPeer("pc-1", "Prism on DESK")), PhoneSyncPairings(prefs).peers.value)
    }

    @Test fun forgettingRemovesThePairingAndTheMark() {
        val p = PhoneSyncPairings(prefs)
        p.mark(SyncPeer("pc-1", ""))
        p.forget("pc-1")
        assertTrue(p.peers.value.isEmpty())
        assertNull(prefs.getString("k:pc-1"))
        assertNull(prefs.getString("y:pc-1"))
        // The other pairing stays.
        assertEquals("bb", prefs.getString("k:tv-1"))
    }

    @Test fun aMarkWithoutItsPairingIsNotListed() {
        prefs.putString("y:gone", "1")
        assertTrue(PhoneSyncPairings(prefs).peers.value.isEmpty())
    }

    @Test fun whichPairingsBecomeSyncPairings() {
        // Settings → Sync's QR (y=1) to a computer: yes; the sign-in page's QR: only after the sign-in.
        assertTrue(PhoneSyncPairings.afterLinkPair(computer = true, syncAsked = true))
        assertFalse(PhoneSyncPairings.afterLinkPair(computer = true, syncAsked = false))
        assertFalse(PhoneSyncPairings.afterLinkPair(computer = false, syncAsked = true))
        // A sign-in becomes sync only when the link asked for it (s=1&y=1), never a plain sign-in or a TV.
        assertTrue(PhoneSyncPairings.afterSignIn(computer = true, syncAsked = true))
        assertFalse(PhoneSyncPairings.afterSignIn(computer = true, syncAsked = false))
        assertFalse(PhoneSyncPairings.afterSignIn(computer = false, syncAsked = true))
        // Different accounts are refused; same, or either side signed out, go ahead.
        assertTrue(PhoneSyncPairings.accountsAllow(SyncAccountCheck.Verdict.SAME))
        assertTrue(PhoneSyncPairings.accountsAllow(SyncAccountCheck.Verdict.PENDING))
        assertFalse(PhoneSyncPairings.accountsAllow(SyncAccountCheck.Verdict.OTHER))
        // Not known yet at the pairing: marked, and every session holds until it's known (then compares).
        assertTrue(PhoneSyncPairings.accountsAllow(SyncAccountCheck.Verdict.HOLD))
    }

    @Test fun anotherAccountDropsTheMarksAndSigningOutKeepsThem() {
        var account: String? = "acct-a"
        val p = PhoneSyncPairings(prefs, account = { account })
        p.mark(SyncPeer("pc-1", ""))
        assertFalse(p.accountChanged("acct-a"))
        account = null
        assertFalse(p.accountChanged(null)) // signed out: kept
        assertEquals(1, p.peers.value.size)
        assertTrue(p.accountChanged("acct-b")) // another account: dropped
        assertTrue(p.peers.value.isEmpty())
        assertNull(prefs.getString("y:pc-1"))
        assertEquals("aa", prefs.getString("k:pc-1")) // the Connect pairing itself stays
        // No real account is stored, only a hash.
        assertFalse(prefs.all().values.any { it.toString().contains("acct-") })
    }

    /** Round 2, E: the key is the data sync id only (never the email), with "abc||" and "abc" one account. */
    @Test fun theAccountKeyIsTheDataSyncIdOnly() {
        assertEquals("abc", SyncAccount.key("abc||"))
        assertEquals("abc", SyncAccount.key(" abc "))
        assertEquals("abc||page", SyncAccount.key("abc||page"))
        assertTrue(SyncAccount.key("abc||page") != SyncAccount.key("abc"))
        assertNull(SyncAccount.key(""))
        assertNull(SyncAccount.key("||"))
        assertNull(SyncAccount.key(null))
    }

    /** One session's check, as the runner does it on both sides (caller and receiver), with what each side decides. */
    private fun session(key: ByteArray, caller: SyncIdentity, receiver: SyncIdentity): Pair<SyncAccountCheck.Verdict, SyncAccountCheck.Verdict> {
        val fromCaller = SyncAccountCheck.prove(key, caller, caller = true)
        val fromReceiver = SyncAccountCheck.prove(key, receiver, caller = false)
        return SyncAccountCheck.verify(key, caller, fromReceiver, theyAreCaller = false) to
            SyncAccountCheck.verify(key, receiver, fromCaller, theyAreCaller = true)
    }

    /** Round 3, item 1: signed out (go), signed in with the id not known (hold: no data), known (compare), both sides. */
    @Test fun twoSidesWalkTheThreeStates() {
        val k = ByteArray(32) { 1 }
        val out = SyncIdentity.SignedOut
        val unknown = SyncIdentity.Unknown
        val a = SyncIdentity.Known("acct-a")
        val b = SyncIdentity.Known("acct-b")
        fun both(v: SyncAccountCheck.Verdict) = v to v
        // Signed out on either side: allowed, whatever the other is (an unknown id included).
        assertEquals(both(SyncAccountCheck.Verdict.PENDING), session(k, out, out))
        assertEquals(both(SyncAccountCheck.Verdict.PENDING), session(k, out, a))
        assertEquals(both(SyncAccountCheck.Verdict.PENDING), session(k, unknown, out))
        // Signed in, the id not known on either side: hold, never a pass (the desktop just signed in to B in a browser).
        assertEquals(both(SyncAccountCheck.Verdict.HOLD), session(k, a, unknown))
        assertEquals(both(SyncAccountCheck.Verdict.HOLD), session(k, unknown, b))
        assertEquals(both(SyncAccountCheck.Verdict.HOLD), session(k, unknown, unknown))
        // Known on both: compared.
        assertEquals(both(SyncAccountCheck.Verdict.SAME), session(k, a, a))
        assertEquals(both(SyncAccountCheck.Verdict.OTHER), session(k, a, b))
        // What each verdict lets a session do; only GO sends data.
        val p = MemorySyncPairings().apply { pair("pc", "k") }
        val pc = SyncPeer("pc", "PC")
        p.mark(pc)
        assertEquals(SyncAccountCheck.Outcome.GO, SyncAccountCheck.settle(SyncAccountCheck.Verdict.PENDING, pc, p))
        assertEquals(SyncAccountCheck.Outcome.GO, SyncAccountCheck.settle(SyncAccountCheck.Verdict.SAME, pc, p))
        assertEquals(SyncAccountCheck.Outcome.HOLD, SyncAccountCheck.settle(SyncAccountCheck.Verdict.HOLD, pc, p))
        assertTrue("a hold suspends nothing", p.suspended.value.isEmpty())
        assertEquals(SyncAccountCheck.Outcome.SUSPENDED, SyncAccountCheck.settle(SyncAccountCheck.Verdict.OTHER, pc, p))
        assertEquals(setOf("pc"), p.suspended.value)
    }

    /** Round 2, A/B: the sealed check: keyed by the session, so it says nothing outside it and can't be replayed or reflected. */
    @Test fun theSessionCheckMatchesOnlyTheSameAccountInTheSameSession() {
        val k1 = ByteArray(32) { 1 }
        val k2 = ByteArray(32) { 2 }
        val abc = SyncIdentity.Known("abc")
        val proof = SyncAccountCheck.prove(k1, abc, caller = true)
        assertFalse(proof.contains("abc"))
        assertEquals(SyncAccountCheck.Verdict.SAME, SyncAccountCheck.verify(k1, abc, proof, theyAreCaller = true))
        assertEquals(SyncAccountCheck.Verdict.OTHER, SyncAccountCheck.verify(k1, SyncIdentity.Known("other"), proof, theyAreCaller = true))
        // Another session (a replay): no match.
        assertEquals(SyncAccountCheck.Verdict.OTHER, SyncAccountCheck.verify(k2, abc, proof, theyAreCaller = true))
        // The receiver's own proof handed back as the caller's: no match.
        val receivers = SyncAccountCheck.prove(k1, abc, caller = false)
        assertEquals(SyncAccountCheck.Verdict.OTHER, SyncAccountCheck.verify(k1, abc, receivers, theyAreCaller = true))
        // Nothing, or garbage, is "not known": hold, never a pass.
        assertEquals(SyncAccountCheck.Verdict.HOLD, SyncAccountCheck.verify(k1, abc, "", theyAreCaller = true))
        assertEquals(SyncAccountCheck.Verdict.HOLD, SyncAccountCheck.verify(k1, abc, "zz", theyAreCaller = true))
        assertEquals(SyncIdentity.SignedOut, SyncAccount.identity(false, "abc"))
        assertEquals(SyncIdentity.Unknown, SyncAccount.identity(true, ""))
        assertEquals(abc, SyncAccount.identity(true, "abc||"))
    }

    /** Round 2, B: OTHER at a session suspends the pair (no key for the transport) until a new sync pairing lifts it. */
    @Test fun anotherAccountAtASessionSuspendsUntilPairedAgain() {
        val p = PhoneSyncPairings(prefs)
        val pc = SyncPeer("pc-1", "Prism on DESK")
        p.mark(pc)
        assertEquals(SyncAccountCheck.Outcome.SUSPENDED, SyncAccountCheck.settle(SyncAccountCheck.Verdict.OTHER, pc, p))
        assertEquals(setOf("pc-1"), p.suspended.value)
        assertNull(p.keyFor("pc-1"))
        assertEquals(listOf(pc), p.peers.value) // still listed, with the words
        assertEquals(setOf("pc-1"), PhoneSyncPairings(prefs).suspended.value) // kept across a restart
        p.mark(pc)
        assertTrue(p.suspended.value.isEmpty())
        assertEquals("aa", p.keyFor("pc-1"))
        // Not a sync pairing: nothing to suspend.
        p.suspend("tv-1")
        assertTrue(p.suspended.value.isEmpty())
        // In memory too.
        val m = MemorySyncPairings().apply { pair("x", "k") }
        m.mark(SyncPeer("x", "X"))
        m.suspend("x")
        assertNull(m.keyFor("x"))
        m.mark(SyncPeer("x", "X"))
        assertEquals("k", m.keyFor("x"))
    }

    /**
     * Round 3, item 2: marks under A, signed out, then signed in to B with its id not known yet, and a new mark made
     * then: when B's id arrives, only A's marks go; the new one takes B. A switch seen straight away drops them all.
     */
    @Test fun aMarkMadeWhileTheIdIsUnknownTakesTheNextAccountNotTheOld() {
        prefs.putString("k:pc-2", "cc"); prefs.putString("n:pc-2", "Prism on LAPTOP")
        var account: String? = "acct-a"
        val p = PhoneSyncPairings(prefs, account = { account })
        p.mark(SyncPeer("pc-1", ""))
        account = null // signed out, then signed in to B, its id not fetched yet
        assertFalse(p.accountChanged(null))
        p.mark(SyncPeer("pc-2", ""))
        assertEquals(2, p.peers.value.size)
        account = "acct-b"
        assertTrue(p.accountChanged("acct-b"))
        assertEquals(listOf("pc-2"), p.peers.value.map { it.id })
        assertFalse(p.accountChanged("acct-b"))
        // A switch to C straight from B, its id not known: every mark goes now.
        account = null
        p.accountSwitched()
        assertTrue(p.peers.value.isEmpty())
        p.mark(SyncPeer("pc-1", ""))
        assertFalse(p.accountChanged("acct-c"))
        assertEquals(listOf("pc-1"), p.peers.value.map { it.id })
    }

    @Test fun whichSignInChangesAreSwitches() {
        val a = SyncSession("cookie-1", 0, "aaa||", "a@example.com")
        assertFalse(SyncSession.switched(null, a))
        assertFalse(SyncSession.switched(a, null))
        assertFalse(SyncSession.switched(a, a.copy(dataSyncId = "")))
        assertTrue(SyncSession.switched(a, a.copy(authUser = 1)))
        assertTrue(SyncSession.switched(a, a.copy(dataSyncId = "bbb||")))
        assertTrue("the new session's account info arriving after it", SyncSession.switched(a.copy(dataSyncId = ""), a.copy(dataSyncId = "", email = "b@example.com")))
        assertFalse(SyncSession.switched(a, a.copy(email = "A@Example.com")))
        // Another session: the same account only when what both know says so.
        assertFalse(SyncSession.switched(a, a.copy(cookie = "cookie-2", dataSyncId = "")))
        assertTrue(SyncSession.switched(a, SyncSession("cookie-2", 0, "", "b@example.com")))
        assertTrue("not knowing counts as another", SyncSession.switched(a, SyncSession("cookie-2", 0, "", "")))
    }

    /** Round 2, E: marks made while the id was unknown keep when it arrives (absent → present is no change). */
    @Test fun anAccountArrivingLaterIsNoChange() {
        var account: String? = null
        val p = PhoneSyncPairings(prefs, account = { account })
        p.mark(SyncPeer("pc-1", ""))
        account = "acct-a"
        assertFalse(p.accountChanged("acct-a"))
        assertEquals(1, p.peers.value.size)
        assertTrue(p.accountChanged("acct-b"))
        assertTrue(p.peers.value.isEmpty())
    }

    @Test fun theOfferFlagIsTakenOnceEvenAcrossRestarts() {
        assertTrue(PhoneSyncPairings.offerOnce(prefs).take())
        assertFalse(PhoneSyncPairings.offerOnce(prefs).take())
        val once = PhoneSyncPairings.offerOnce(prefs)
        assertFalse(once.take())
    }
}

class SyncTypingTest {
    @Test fun addressesAsAComputerShowsThem() {
        assertEquals("192.168.1.5" to SyncTyping.DEFAULT_PORT, SyncTyping.hostAndPort(" 192.168.1.5 "))
        assertEquals("192.168.1.5" to 47322, SyncTyping.hostAndPort("192.168.1.5:47322"))
        assertNull(SyncTyping.hostAndPort("192.168.1.5:0"))
        assertNull(SyncTyping.hostAndPort("192.168.1.5:abc"))
        assertNull(SyncTyping.hostAndPort(""))
        assertNull(SyncTyping.hostAndPort("http://x/"))
        assertEquals("fe80::1" to SyncTyping.DEFAULT_PORT, SyncTyping.hostAndPort("fe80::1"))
    }

    /** Fix round 3, item 1: a phone with no sign-in to give pairs for sync in the session, even from an `s=1&y=1` QR. */
    @Test fun aSignedOutPhonePairsForSyncFromASignInQr() {
        assertTrue(PhoneSyncPairings.syncPairNow(syncAsked = true, signInAsked = false, signedIn = true))
        assertTrue(PhoneSyncPairings.syncPairNow(syncAsked = true, signInAsked = false, signedIn = false))
        assertTrue(PhoneSyncPairings.syncPairNow(syncAsked = true, signInAsked = true, signedIn = false))
        // Signed in, and the computer asked for the sign-in: the sign-in goes first, the sync pairing after it.
        assertFalse(PhoneSyncPairings.syncPairNow(syncAsked = true, signInAsked = true, signedIn = true))
        assertFalse(PhoneSyncPairings.syncPairNow(syncAsked = false, signInAsked = true, signedIn = false))
    }
}
