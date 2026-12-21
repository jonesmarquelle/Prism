package desktop.signin.connect

import com.prism.music.sync.control.PendingSyncControl
import com.prism.music.sync.control.SyncPeer
import desktop.signin.FakeSignIn
import desktop.signin.SignInController
import desktop.signin.SignInStore
import desktop.test.TestSettings
import kotlinx.coroutines.cancel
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
import java.net.InetAddress

/**
 * Phone/desktop sync's setup on the computer (plan-sync.md section Q), end to end on 127.0.0.1 with the phone's
 * protocol ([ProposedPhone]): one scan at the sign-in page pairs, signs in, records a sync pairing and starts the first
 * sync with that phone; a signed-in computer pairs for sync from Settings → Sync without a sign-in; forgetting keeps
 * the sign-in.
 */
class SyncPairingTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var store: SignInStore
    private lateinit var pairings: PairingStore
    private lateinit var control: PendingSyncControl
    private lateinit var c: SignInController

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        store = SignInStore(TestSettings.fresh(), dir)
        pairings = PairingStore(dir)
        control = PendingSyncControl(pairings.asSyncPairings())
        c = SignInController(
            store, pairings, bind = InetAddress.getLoopbackAddress(), port = 0, address = { "127.0.0.1" },
            name = "Prism on TEST-PC", allowLoopback = true, syncControl = control,
        )
    }

    @After fun tearDown() { if (::c.isInitialized) c.close() }

    private val port: Int get() = c.receiver.port!!

    /** The receiver records after answering the phone: waits briefly for it. */
    private fun soon(check: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + 3_000
        while (!check() && System.currentTimeMillis() < until) Thread.sleep(20)
        return check()
    }

    @Test fun theSignInPagesScanPairsSignsInAndStartsTheFirstSync() {
        c.openPhone()
        val link = c.link()!!
        // Sign in and sync: s=1 for the sign-in, y=1 for sync (it becomes a sync pairing once the sign-in is taken).
        assertTrue(link, "&s=1&y=1" in link)
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        // Paired, not signed in yet: not a sync pairing, nothing started.
        Thread.sleep(200)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())

        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        val peer = SyncPeer(phone.device, "Test Pixel")
        assertTrue(soon { control.firstSyncs.isNotEmpty() })
        assertTrue(pairings.isSync(phone.device))
        assertEquals(listOf(peer), c.sync.pairedPeers.value)
        assertEquals(listOf(peer), control.firstSyncs)
        // The transport gets the pairing's own key: no second pairing.
        assertEquals(phone.keys[pairings.device], c.syncPairings.keyFor(phone.device))
        // Kept sealed across starts.
        assertTrue(PairingStore(dir).isSync(phone.device))
    }

    /**
     * Both sides: the phone's own record (PhoneSyncPairings over its "connect_handoff" prefs, with Handoff's rules:
     * afterLinkPair / afterSignIn) beside the computer's, after the sign-in page's scan. Each lists the other, with the
     * same pairing key; the phone's playlists offer is asked once.
     */
    @Test fun bothSidesRecordTheSyncPairingAfterTheSignInPagesScan() {
        c.openPhone()
        val link = java.net.URI(c.link()!!)
        val query = link.rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        val phone = ProposedPhone()
        val prefs = com.prism.music.core.MemoryStore()
        val phonePairings = com.prism.music.sync.control.PhoneSyncPairings(prefs)
        val phoneControl = PendingSyncControl(phonePairings)
        var offers = 0
        val phoneSetup = com.prism.music.sync.control.SyncSetup(
            phonePairings, { phoneControl }, { com.prism.music.sync.control.MirrorOffer { offers++ } },
            com.prism.music.sync.control.PhoneSyncPairings.offerOnce(prefs),
        )
        fun keep(r: ProposedPhone.Result) {
            // What Handoff.savePairing writes once the pairing is proved.
            val done = r as ProposedPhone.Result.Done
            prefs.putString("k:${done.device}", phone.keys[done.device]!!)
            prefs.putString("n:${done.device}", "Prism on TEST-PC")
            phonePairings.refresh()
        }
        val paired = phone.ask(port, ProposedPhone.Ask.Pair) { query["c"] } as ProposedPhone.Result.Done
        keep(paired)
        val computer = paired.kind == "computer"
        val syncAsked = query["y"] == "1"
        if (com.prism.music.sync.control.PhoneSyncPairings.afterLinkPair(computer, syncAsked && query["s"] != "1")) phoneSetup.paired(SyncPeer(paired.device, "Prism on TEST-PC"))
        assertTrue("the sign-in page's QR pairs for sync only after the sign-in", phonePairings.peers.value.isEmpty())
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
        if (com.prism.music.sync.control.PhoneSyncPairings.afterSignIn(computer, syncAsked)) phoneSetup.paired(SyncPeer(paired.device, "Prism on TEST-PC"))

        assertTrue(soon { pairings.isSync(phone.device) })
        assertEquals(listOf(SyncPeer(pairings.device, "Prism on TEST-PC")), phonePairings.peers.value)
        assertEquals(listOf(SyncPeer(phone.device, "Test Pixel")), c.sync.pairedPeers.value)
        assertEquals(c.syncPairings.keyFor(phone.device), phonePairings.keyFor(pairings.device))
        assertEquals(listOf(SyncPeer(pairings.device, "Prism on TEST-PC")), phoneControl.firstSyncs)
        assertEquals(listOf(SyncPeer(phone.device, "Test Pixel")), control.firstSyncs)
        assertEquals(1, offers)
    }

    /**
     * The sign-in page's QR and Settings → Sync's (signed out) carry `s=1&y=1`, but only a signed-in phone has a sign-in
     * to send: their words promise the pairing, and the sign-in only "if your phone is signed in". The tour's card, shown
     * on a computer signed in or not, promises no sign-in at all.
     */
    @Test fun theQrWordsHoldWhetherOrNotThePhoneIsSignedIn() {
        fun tr(id: Int) = com.prism.music.tr(id)
        val r = com.prism.music.R.string
        assertEquals(tr(r.d_signin_from_phone_how_2), desktop.signin.SignInStrings.FROM_PHONE_HOW)
        for (said in listOf(desktop.signin.SignInStrings.FROM_PHONE_HOW, tr(r.d_sync_scan_signed_out_2))) {
            assertTrue(said, "pairs this computer for sync" in said && "signs it in if your phone is signed in" in said)
        }
        val card = com.prism.music.tr(r.d_whats_new_sync_2, "Settings")
        assertFalse(card, "signs in" in card)
    }

    @Test fun pairingAloneOnTheSignInPageIsNoSyncPairing() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(300)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(c.sync.pairedPeers.value.isEmpty())
        assertNull(c.syncPairings.keyFor(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
        // The page waits for the sign-in that follows.
        assertEquals(ConnectNote.Paired("Test Pixel"), c.note.value)
        assertEquals(com.prism.music.tr(com.prism.music.R.string.d_signin_paired_with, "Test Pixel"), desktop.ui.signin.pairedNote(c.note.value as ConnectNote.Paired))
    }

    @Test fun aSignedInComputerPairsForSyncFromSettingsWithoutSigningInAgain() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        val before = store.current()
        c.openSyncPairing()
        val link = c.syncLink()!!
        assertTrue(link, "&y=1" in link && "s=1" !in link)
        assertNotNull(c.typedAddress())
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.isNotEmpty() })
        assertEquals(listOf(SyncPeer(phone.device, "Test Pixel")), control.firstSyncs)
        assertTrue(pairings.isSync(phone.device))
        assertEquals(before, store.current())
        c.closeSyncPairing()
        assertNull(c.receiver.port)
    }

    /** The sign-in page and Settings → Sync share one listener: closing either leaves it on for the other. */
    @Test fun theSharedListenerStopsOnlyWhenNeitherScreenNeedsIt() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openPhone()
        c.openSyncPairing()
        val p = port
        // Settings → Sync goes: the sign-in page still listens, on the same port, and still pairs a phone.
        c.closeSyncPairing()
        assertTrue(c.listening)
        assertEquals(p, c.receiver.port)
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        // Only a pairing for the sign-in page now (Sync's QR is gone): no sync pairing without the sign-in.
        Thread.sleep(200)
        assertFalse(pairings.isSync(phone.device))
        // The other order: Sync opens again (a second open of it counts once), the sign-in page goes.
        c.openSyncPairing()
        c.openSyncPairing()
        c.closePhone()
        assertTrue(c.listening)
        val other = ProposedPhone(device = "phone-two")
        assertTrue(other.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { pairings.isSync("phone-two") })
        // The last one goes: listening stops.
        c.closeSyncPairing()
        assertFalse(c.listening)
        assertNull(c.receiver.port)
    }

    /**
     * The sign-in page puts its QR panel away (and stops listening) the moment the account is there, before the phone has
     * its answer: the phone must still hear it, or only this computer counts the two as paired for sync.
     */
    @Test fun theSignInPageGoingAwayDoesNotCutOffThePhonesAnswer() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        // As SignInScreen does when controller.account has an account: FromPhone leaves, closePhone().
        c.onAccountChange { _, now -> if (now != null) c.closePhone() }
        val r = phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null }
        assertTrue("$r", r is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        assertFalse(c.listening)
        assertTrue(soon { control.firstSyncs.isNotEmpty() })
        assertTrue(pairings.isSync(phone.device))
    }

    /** The phone never got the sign-in's answer, so it isn't paired for sync: this computer isn't either, and nothing starts. */
    @Test fun aSignInWhoseAnswerIsLostIsNoSyncPairingHere() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        phone.losesTheAnswer = true
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null }
        assertTrue(soon { store.signedIn })
        Thread.sleep(500)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
        assertTrue(store.signedIn)
        assertFalse(PairingStore(dir).isSync(phone.device))
        // Still a paired phone: the sign-in page's pairing stays.
        assertNotNull(pairings.secretFor(phone.device))
    }

    /** The same for Settings → Sync's pairing (SyncMark), and scanning again pairs both. */
    @Test fun aSyncMarkWhoseAnswerIsLostIsUndoneAndScanningAgainPairs() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val phone = ProposedPhone().apply { losesTheAnswer = true }
        phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value }
        Thread.sleep(800)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
        phone.losesTheAnswer = false
        phone.keys.clear()
        c.openSyncPairing()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.size == 1 })
        assertTrue(pairings.isSync(phone.device))
    }

    /** The phone's own code, both ways it pairs for sync, with the sign-in page going away as the account arrives. */
    @Test fun thePhonesOwnPeerSignsInAndBothSidesArePaired() {
        val local = PhoneAsSync()
        fun call(request: com.prism.music.connect.HandoffRequest, repair: Boolean) = java.net.Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            com.prism.music.connect.HandoffPeer(local).request(com.prism.music.connect.HLink(s), request, com.prism.music.connect.HandoffExpect(repair = repair)) { c.code.value }
        }
        c.openPhone()
        assertTrue(call(com.prism.music.connect.HandoffRequest.Pair, repair = true) is com.prism.music.connect.HandoffResult.Done)
        c.onAccountChange { _, now -> if (now != null) c.closePhone() }
        val r = call(com.prism.music.connect.HandoffRequest.SignIn(FakeSignIn.tagged, "listener@example.com", sync = true), repair = false)
        assertTrue("$r", r is com.prism.music.connect.HandoffResult.Done)
        assertTrue(soon { control.firstSyncs == listOf(SyncPeer(local.device, "Test Pixel")) })
        assertTrue(pairings.isSync(local.device))
        assertNull(c.syncProblem.value)
    }

    /** A phone whose Prism never says it heard (a build from before that) still pairs, both ways. */
    @Test fun aPhoneThatNeverSaysItHeardStillPairs() {
        c.openPhone()
        val phone = ProposedPhone().apply { acks = false }
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.size == 1 })
        assertTrue(pairings.isSync(phone.device))
        c.openSyncPairing()
        val other = ProposedPhone(device = "phone-two").apply { acks = false }
        assertTrue(other.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.size == 2 })
        assertTrue(pairings.isSync("phone-two"))
    }

    /**
     * The phone heard the answer and marked its side, but its word that it did was lost: this computer takes its mark off
     * (only the mark: the sign-in and the pairing stay, no address is kept, no sync starts) and says the phone didn't
     * answer; scanning again pairs both.
     */
    @Test fun aLostConfirmationTakesOnlyTheMarkOffAndScanningAgainHealsIt() {
        val addresses = mutableListOf<String>()
        c.onSyncPaired = { d, _ -> addresses += d }
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        val key = pairings.secretFor(phone.device)
        phone.confirmationIsLost = true
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
        assertTrue(soon { c.syncProblem.value == com.prism.music.tr(com.prism.music.R.string.didn_t_answer, "Test Pixel") })
        assertFalse(pairings.isSync(phone.device))
        assertTrue(store.signedIn)
        assertEquals(key, pairings.secretFor(phone.device))
        assertTrue(addresses.isEmpty())
        assertTrue(control.firstSyncs.isEmpty())
        phone.confirmationIsLost = false
        phone.keys.clear()
        c.openSyncPairing()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.size == 1 })
        assertEquals(listOf(phone.device), addresses)
        assertEquals(phone.keys[pairings.device], c.syncPairings.keyFor(phone.device))
        assertNull(c.syncProblem.value)
    }

    /** Only the mark made in that exchange comes off: a pairing that synced before keeps syncing. */
    @Test fun aLostAnswerOrARefusalLeavesAnEarlierSyncPairingAlone() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
        assertTrue(soon { control.firstSyncs.size == 1 })
        // The same sign-in again, its answer lost.
        phone.losesTheAnswer = true
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null }
        assertTrue(soon { c.syncProblem.value != null })
        assertTrue(pairings.isSync(phone.device))
        // A sync mark asked with the key it has (no code): refused, as before.
        phone.losesTheAnswer = false
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { error("no code: paired already") } is ProposedPhone.Result.Failed)
        assertTrue(pairings.isSync(phone.device))
    }

    /** The app closing ends everything, an answer on its way too: what the phone didn't confirm isn't kept. */
    @Test fun closingTheAppEndsAnAnswerOnItsWayAndKeepsNoMark() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        c.onAccountChange { _, now -> if (now != null) c.receiver.stop(all = true) }
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Failed)
        assertTrue(soon { c.syncProblem.value != null })
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
    }

    /** Taking a mark off touches only the pairing it was made on: one made since keeps its own. */
    @Test fun takingAMarkOffLeavesANewerPairingAlone() {
        pairings.save("phone-9", "Other Pixel", "11".repeat(32), kind = "phone")
        pairings.markSync("phone-9")
        pairings.save("phone-9", "Other Pixel", "22".repeat(32), kind = "phone")
        pairings.markSync("phone-9")
        pairings.unmarkSync("phone-9", "11".repeat(32))
        assertTrue(pairings.isSync("phone-9"))
        pairings.unmarkSync("phone-9", "22".repeat(32))
        assertFalse(PairingStore(dir).isSync("phone-9"))
        assertEquals("22".repeat(32), pairings.secretFor("phone-9"))
    }

    @Test fun forgettingTheDeviceRemovesTheSyncPairingButNotTheSignIn() {
        c.openPhone()
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value }
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null }
        assertTrue(soon { pairings.isSync(phone.device) })
        val peer = c.sync.pairedPeers.value.single()
        c.sync.forget(peer)
        assertTrue(c.sync.pairedPeers.value.isEmpty())
        assertNull(pairings.secretFor(phone.device))
        assertTrue(store.signedIn)
        assertFalse(PairingStore(dir).isSync(phone.device))
    }

    @Test fun pairingAgainStartsWithoutTheSyncMark() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value }
        assertTrue(soon { pairings.isSync(phone.device) })
        c.closeSyncPairing()
        // Paired again under the same id for something else: the old mark doesn't carry over to the new key.
        c.openPhone()
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertFalse(pairings.isSync(phone.device))
        assertNull(c.syncPairings.keyFor(phone.device))
        // Paired again from Settings → Sync: marked, with the new key.
        c.closePhone()
        c.openSyncPairing()
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { pairings.isSync(phone.device) })
        assertEquals(phone.keys[pairings.device], c.syncPairings.keyFor(phone.device))
    }

    /** Item 1: signed out, Settings → Sync's QR signs this computer in and syncs (s=1&y=1), as the sign-in page's. */
    @Test fun settingsSyncQrSignsASignedOutComputerIn() {
        c.openSyncPairing()
        assertTrue(c.syncLink()!!.let { "&s=1&y=1" in it })
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(200)
        // Paired only: no sync pairing until the sign-in (the phone's side waits for it too).
        assertFalse(pairings.isSync(phone.device))
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        assertTrue(soon { pairings.isSync(phone.device) })
        // Signed in now: the same panel's QR (with its fresh code) is y=1 alone.
        c.openSyncPairing()
        assertTrue(soon { c.syncLink() != null })
        assertTrue(c.syncLink()!!.let { "&y=1" in it && "s=1" !in it })
    }

    /** Item 5: a phone paired before (not for sync) proving its key while Sync's QR shows is no sync pairing. */
    @Test fun anAlreadyPairedPhoneReconnectingIsNoSyncPairing() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(300) // the receiver finishes that connection (its Ok) before Sync's QR opens
        assertFalse(pairings.isSync(phone.device))
        c.openSyncPairing()
        // The phone keeps its key, so this only proves it (no code): refused, nothing marked on either side.
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { error("no code: paired already") } is ProposedPhone.Result.Failed)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
        // A plain pairing while Sync's QR shows marks nothing either: only a sealed sync mark does.
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        Thread.sleep(300)
        assertFalse(pairings.isSync(phone.device))
        // A fresh pairing with the code (what the phone's Handoff does for a sync link) is.
        c.openSyncPairing()
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(soon { pairings.isSync(phone.device) })
    }

    /**
     * Round 2, A: no account material in the clear (hello and challenge), and the check is sealed: both signed in to
     * different accounts is refused with why, on both sides; the same account, or a phone signed out, pairs for sync.
     */
    @Test fun differentAccountsAreRefusedAndTheSameAccountSyncs() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        val mine = com.prism.music.sync.control.SyncAccount.key(FakeSignIn.plain["data_sync_id"])!!
        c.openSyncPairing()
        val other = ProposedPhone().apply { account = "another-account" }
        val refused = other.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value }
        assertEquals(ProposedPhone.Result.Failed(com.prism.music.tr(com.prism.music.R.string.device_sync_other_account, "Prism on TEST-PC")), refused)
        assertEquals(com.prism.music.tr(com.prism.music.R.string.device_sync_other_account, "Test Pixel"), c.syncProblem.value)
        assertFalse(pairings.isSync(other.device))
        // Nothing of either account went in the clear.
        assertTrue(other.clearLines.isNotEmpty())
        assertFalse(other.clearLines.any { "acct" in it || "another-account" in it || mine in it })
        val same = ProposedPhone(device = "phone-same").apply { account = mine }
        c.openSyncPairing() // a fresh code for the next phone (the panel does it by itself)
        assertTrue(same.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(pairings.isSync("phone-same"))
        assertNull(c.syncProblem.value)
        // A phone that's signed out (no proof) is fine: Prism's own data isn't the account's.
        val out = ProposedPhone(device = "phone-out")
        c.openSyncPairing()
        assertTrue(out.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(pairings.isSync("phone-out"))
    }

    /** Round 2, C: the typed code (or y=1) to a signed-out computer marks neither side; signed in, both. */
    /** Fix round 3, item 1: the typed code to a signed-out computer pairs for sync (the account check is pending). */
    @Test fun theTypedCodeToASignedOutComputerPairsForSync() {
        c.openSyncPairing()
        assertTrue(c.syncPanel.signedOut.value)
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(pairings.isSync(phone.device))
        assertTrue(soon { control.firstSyncs == listOf(SyncPeer(phone.device, "Test Pixel")) })
        assertFalse(store.signedIn)
        // No sign-in is coming: the page says it paired for sync, not that it waits for one.
        assertEquals(ConnectNote.Paired("Test Pixel", sync = true), c.note.value)
        val said = desktop.ui.signin.pairedNote(c.note.value as ConnectNote.Paired)
        assertEquals(com.prism.music.tr(com.prism.music.R.string.d_signin_paired_sync, "Test Pixel"), said)
        assertFalse(said == com.prism.music.tr(com.prism.music.R.string.d_signin_paired_with, "Test Pixel"))
    }

    /**
     * Fix round 3, item 1: both signed out, the phone scans the computer's QR (`s=1&y=1`) and has no sign-in to give: it
     * pairs for sync in the session ([com.prism.music.sync.control.PhoneSyncPairings.syncPairNow]); the computer marks
     * its side and says so, the phone marks its own on that word, and the first sync starts. From either sync QR.
     */
    @Test fun twoSignedOutDevicesPairForSyncFromEitherQr() {
        for (signInPage in listOf(false, true)) {
            val local = PhoneAsSync(if (signInPage) "test-phone-2" else "test-phone-1")
            if (signInPage) c.openPhone() else c.openSyncPairing()
            val link = if (signInPage) c.link()!! else c.syncLink()!!
            assertTrue(link, "&s=1&y=1" in link)
            val syncNow = com.prism.music.sync.control.PhoneSyncPairings.syncPairNow(syncAsked = "y=1" in link, signInAsked = "s=1" in link, signedIn = false)
            assertTrue(syncNow)
            val r = java.net.Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                com.prism.music.connect.HandoffPeer(local).request(com.prism.music.connect.HLink(s), com.prism.music.connect.HandoffRequest.SyncPair, com.prism.music.connect.HandoffExpect(repair = true)) { c.code.value }
            } as com.prism.music.connect.HandoffResult.Done
            // The phone's side: marked on the computer's word (Handoff's rule).
            assertTrue(r.peer!!.synced)
            assertTrue(com.prism.music.sync.control.PhoneSyncPairings.afterLinkPair(r.peer!!.computer, syncNow))
            // The computer's side: marked, and the first sync started.
            assertTrue(pairings.isSync(local.device))
            assertTrue(soon { control.firstSyncs.contains(SyncPeer(local.device, "Test Pixel")) })
            assertFalse(store.signedIn)
            // A signed-out phone: the page says it paired for sync (no sign-in is waited for).
            assertEquals(true, (c.note.value as? ConnectNote.Paired)?.sync)
            if (signInPage) c.closePhone() else c.closeSyncPairing()
        }
    }

    /** Round 2, E: signed in without a data sync id, the check is pending (allowed); fillIn bringing it drops nothing. */
    @Test fun aSignInWithoutItsDataSyncIdIsPendingAndFillInKeepsTheMarks() {
        val noId = FakeSignIn.tagged - "data_sync_id"
        assertTrue(store.signInFromTagged(noId) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val phone = ProposedPhone().apply { account = "some-account" }
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(pairings.isSync(phone.device))
        // fillIn brings the id (absent → present): no change, the mark stays.
        kotlinx.coroutines.runBlocking { store.fillIn({ null to "1234567890||" }, { null }) }
        assertEquals("1234567890||", store.current()!!.dataSyncId)
        assertTrue(pairings.isSync(phone.device))
        // The email is never the key: another email with the same id is the same account.
        assertEquals(com.prism.music.sync.control.SyncAccount.key("1234567890"), com.prism.music.sync.control.SyncAccount.key("1234567890||"))
    }

    /** Round 2, B: a session's check finding another account suspends the pair, with words, until a new sync pairing. */
    @Test fun aSessionCheckWithAnotherAccountSuspendsUntilPairedAgain() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        val peer = SyncPeer(phone.device, "Test Pixel")
        val key = c.syncPairings.keyFor(phone.device)!!
        // What the sync runner does at the start of a session (both sides): the phone has since signed in elsewhere.
        val session = ByteArray(32) { 3 }
        val theirs = com.prism.music.sync.control.SyncAccountCheck.prove(session, com.prism.music.sync.control.SyncIdentity.Known("elsewhere"), caller = true)
        val mine = com.prism.music.sync.control.SyncAccount.identity(true, store.current()!!.dataSyncId)
        val verdict = com.prism.music.sync.control.SyncAccountCheck.verify(session, mine, theirs, theyAreCaller = true)
        assertEquals(com.prism.music.sync.control.SyncAccountCheck.Verdict.OTHER, verdict)
        assertEquals(com.prism.music.sync.control.SyncAccountCheck.Outcome.SUSPENDED, com.prism.music.sync.control.SyncAccountCheck.settle(verdict, peer, c.syncPairings))
        assertEquals(setOf(phone.device), c.syncPanel.suspended.value)
        assertNull(c.syncPairings.keyFor(phone.device))
        assertTrue(PairingStore(dir).isSuspended(phone.device))
        // Pairing again for sync lifts it.
        c.openSyncPairing()
        phone.keys.clear()
        assertTrue(phone.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(c.syncPanel.suspended.value.isEmpty())
        assertNotNull(c.syncPairings.keyFor(phone.device))
        assertTrue(key != c.syncPairings.keyFor(phone.device))
    }

    /** Item 4: a sign-in to another account drops this computer's sync marks; signing out alone keeps them. */
    @Test fun anotherAccountDropsTheMarksAndSigningOutKeepsThem() {
        c.openPhone()
        val phone = ProposedPhone()
        phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value }
        phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null }
        assertTrue(soon { pairings.isSync(phone.device) })
        // Signing out: kept (and across a restart).
        assertTrue(c.signOut())
        assertTrue(pairings.isSync(phone.device))
        // The same account again: kept.
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        assertTrue(pairings.isSync(phone.device))
        // Another account: dropped (the Connect pairing stays; sync needs a new scan).
        val another = FakeSignIn.tagged.mapValues { (k, v) -> if (k == "data_sync_id" || k == "account_email") v.replace("1234567890", "999").replace("listener", "someone") else v }
        assertTrue(store.signInFromTagged(another) is desktop.signin.SignInResult.Done)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(c.sync.pairedPeers.value.isEmpty())
        assertNotNull(pairings.secretFor(phone.device))
        assertFalse(PairingStore(dir).isSync(phone.device))
    }

    @Test fun anOldPairingsFileStillOpens() {
        // A file written before sync (no "sync" field) reads as plain pairings.
        pairings.save("old-phone", "Old Pixel", "ab".repeat(32))
        val again = PairingStore(dir)
        assertEquals(mapOf("old-phone" to "Old Pixel"), again.paired())
        assertFalse(again.isSync("old-phone"))
        again.markSync("old-phone")
        assertEquals(listOf(SyncPeer("old-phone", "Old Pixel")), PairingStore(dir).syncPeers.value)
        // A device that isn't paired can't be marked.
        again.markSync("nobody")
        assertFalse(again.isSync("nobody"))
    }

    /** The phone's own HandoffPeer (as Handoff runs it for y=1 alone or the typed code) against this computer. */
    @Test fun thePhonesOwnPeerAsksForTheSyncMarkInsideTheSession() {
        val local = PhoneAsSync()
        fun call(request: com.prism.music.connect.HandoffRequest, repair: Boolean = true) = java.net.Socket(InetAddress.getLoopbackAddress(), port).use { s ->
            com.prism.music.connect.HandoffPeer(local).request(com.prism.music.connect.HLink(s), request, com.prism.music.connect.HandoffExpect(repair = repair)) { c.code.value }
        }
        // Signed in, another account on the phone: refused, with the words.
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        local.account = "someone-else"
        assertEquals(com.prism.music.connect.HandoffResult.Failed(com.prism.music.tr(com.prism.music.R.string.device_sync_other_account, "Prism on TEST-PC")), call(com.prism.music.connect.HandoffRequest.SyncPair))
        assertFalse(pairings.isSync(local.device))
        // The same account: marked here, and the phone's result says so (Handoff then marks its side).
        c.openSyncPairing()
        local.account = com.prism.music.sync.control.SyncAccount.key(FakeSignIn.plain["data_sync_id"])
        val r = call(com.prism.music.connect.HandoffRequest.SyncPair) as com.prism.music.connect.HandoffResult.Done
        assertTrue(r.peer!!.synced)
        assertTrue(pairings.isSync(local.device))
        // A plain pairing request never marks.
        assertFalse((call(com.prism.music.connect.HandoffRequest.Pair, repair = false) as com.prism.music.connect.HandoffResult.Done).peer!!.synced)
    }

    /**
     * Sync's first address comes from the pairing (A16 retest on d5598115: mDNS never answered, so the first sync never
     * found the phone): a phone whose code was proven is kept on this computer's sync link at the address its pairing
     * came from, on the sign-in path too; a wrong code keeps nothing; the QR carries this computer's sync port (`sp`).
     */
    @Test fun aSyncPairingSeedsThePhonesAddressAndAWrongCodeSeedsNothing() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val book = com.prism.music.sync.link.SyncAddressBook.Memory()
        val loopback = InetAddress.getLoopbackAddress() as java.net.Inet4Address
        val node = desktop.sync.DesktopSyncLink.create(
            pairings, scope, homeNow = { desktop.connect.NetworkCard.Home(loopback, 8) }, finder = { null },
            port = 0, allowLoopback = true, pollMs = 50, addresses = book, peerPort = 47_999,
        )
        try {
            desktop.sync.DesktopSyncLink.seedAtPairing(node, c)
            node.start()
            fun call(local: PhoneAsSync, code: (String) -> String?) = java.net.Socket(loopback, port).use { s ->
                com.prism.music.connect.HandoffPeer(local).request(com.prism.music.connect.HLink(s), com.prism.music.connect.HandoffRequest.SyncPair, com.prism.music.connect.HandoffExpect(repair = true), code)
            }
            // A wrong code: refused, nothing kept.
            c.openSyncPairing()
            val wrong = PhoneAsSync("test-phone-wrong")
            assertTrue(call(wrong) { _ -> c.code.value?.let { real -> if (real == "000000") "111111" else "000000" } } is com.prism.music.connect.HandoffResult.Failed)
            assertNull(book.get(wrong.device))
            assertFalse(pairings.isSync(wrong.device))
            // The right code: kept at the address its pairing came from, on the phone's sync port.
            c.openSyncPairing()
            assertTrue(soon { c.code.value != null })
            val right = PhoneAsSync("test-phone-right")
            val r = call(right) { _ -> c.code.value } as com.prism.music.connect.HandoffResult.Done
            assertTrue(r.peer!!.synced)
            assertTrue(soon { book.get(right.device) == java.net.InetSocketAddress(loopback, 47_999) })
            // The sign-in path (s=1&y=1, a signed-in phone): kept once its sign-in makes it a sync pairing.
            c.openPhone()
            val phone = ProposedPhone()
            assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
            assertNull(book.get(phone.device))
            assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = true)) { null } is ProposedPhone.Result.Done)
            assertTrue(soon { book.get(phone.device) != null })
            // Listening for sync now: the QR carries its port.
            assertTrue(soon { node.listeningPort != null })
            c.openSyncPairing()
            assertTrue(soon { c.syncLink() != null })
            assertTrue(c.syncLink()!!, "&sp=${node.listeningPort}" in c.syncLink()!!)
        } finally {
            node.close()
            scope.cancel()
        }
    }

    private class PhoneAsSync(override val device: String = "test-phone-device") : com.prism.music.connect.HandoffLocal {
        val saved = HashMap<String, String>()
        var account: String? = null
        override val name = "Test Pixel"
        override val syncIdentity: com.prism.music.sync.control.SyncIdentity
            get() = account?.let { com.prism.music.sync.control.SyncIdentity.Known(it) } ?: com.prism.music.sync.control.SyncIdentity.SignedOut
        override fun secretFor(device: String): String? = saved[device]
        override fun savePairing(device: String, name: String, secret: String) { saved[device] = secret }
        override fun forget(device: String) { saved.remove(device) }
        override fun showCode(code: String?, from: String) = Unit
        override fun snapshot(): com.prism.music.connect.HandoffSnapshot? = null
        override fun takeOver(s: com.prism.music.connect.HandoffSnapshot, from: String): String? = "no"
        override fun stepAside() = Unit
    }

    /**
     * Round 3, item 2: marks under A, signed out, then phone P2 (account B, its id not sent) signs this computer in for
     * sync: when fillIn brings B's id, A's marks go and P2's stays (it was made while B's id was unknown).
     */
    @Test fun aSignInWhoseIdArrivesLaterKeepsItsOwnMarkAndDropsTheOldAccounts() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val p1 = ProposedPhone(device = "phone-a")
        assertTrue(p1.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(pairings.isSync("phone-a"))
        c.closeSyncPairing()
        assertTrue(c.signOut())
        assertTrue(pairings.isSync("phone-a"))
        // P2 on account B, from the sign-in page, without its data sync id.
        c.openPhone()
        val b = FakeSignIn.tagged.filterKeys { it != "data_sync_id" }.mapValues { (k, v) -> if (k == "account_email") "s:someone@example.com" else v }
        val p2 = ProposedPhone(device = "phone-b")
        assertTrue(p2.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(p2.ask(port, ProposedPhone.Ask.SignIn(b, sync = true)) { null } is ProposedPhone.Result.Done)
        // Item 3: marked before the Ok came back (no waiting).
        assertTrue(pairings.isSync("phone-b"))
        assertTrue(pairings.isSync("phone-a"))
        kotlinx.coroutines.runBlocking { store.fillIn({ null to "5550001||" }, { null }) }
        assertFalse(pairings.isSync("phone-a"))
        assertTrue(pairings.isSync("phone-b"))
        assertEquals(listOf("phone-b"), PairingStore(dir).syncPeers.value.map { it.id })
    }

    /** Round 3, item 2: a sign-in to another account straight from the last drops the marks at once, id or not. */
    @Test fun aSwitchDropsTheMarksBeforeTheNewIdIsKnown() {
        assertTrue(store.signInFromTagged(FakeSignIn.tagged) is desktop.signin.SignInResult.Done)
        c.openSyncPairing()
        val p1 = ProposedPhone(device = "phone-a")
        assertTrue(p1.ask(port, ProposedPhone.Ask.SyncPair) { c.code.value } is ProposedPhone.Result.Done)
        val b = FakeSignIn.tagged.filterKeys { it != "data_sync_id" }.mapValues { (k, v) ->
            when (k) { "account_email" -> "s:someone@example.com"; "cookie" -> "s:SAPISID=other; SID=other"; else -> v }
        }
        assertTrue(store.signInFromTagged(b) is desktop.signin.SignInResult.Done)
        assertFalse(pairings.isSync("phone-a"))
    }

    /** Round 3, item 3: a sign-in whose link didn't ask for sync marks nothing. */
    @Test fun aSignInWithoutSyncMarksNothing() {
        c.openPhone()
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { c.code.value } is ProposedPhone.Result.Done)
        assertTrue(phone.ask(port, ProposedPhone.Ask.SignIn(FakeSignIn.tagged, sync = false)) { null } is ProposedPhone.Result.Done)
        assertTrue(store.signedIn)
        Thread.sleep(200)
        assertFalse(pairings.isSync(phone.device))
        assertTrue(control.firstSyncs.isEmpty())
    }
}
