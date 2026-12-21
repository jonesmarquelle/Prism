package com.prism.music

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.connect.Handoff
import com.prism.music.data.prefs.AppSettings
import com.prism.music.sync.control.MirrorOffer
import com.prism.music.sync.control.PendingSyncControl
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.control.SyncState
import com.prism.music.sync.control.SyncTyping
import com.prism.music.sync.control.SyncAccountCheck.Outcome
import com.prism.music.sync.control.SyncAccountCheck.Verdict
import com.prism.music.sync.control.SyncIdentity
import com.prism.music.ui.screens.SettingsIndex
import com.prism.music.ui.screens.settings.SettingsPageId
import com.prism.music.ui.screens.settings.SettingsTags
import com.prism.music.ui.screens.settings.lastSyncedLine
import com.prism.music.ui.screens.settings.syncNowValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phone/desktop sync on the phone (plan-sync.md section Q, D1-D3): a computer paired for sync is recorded beside its
 * Connect pairing, the playlists offer is asked once ever, the first sync starts with that computer; Settings →
 * Speakers, TVs & browser → Sync lists it with its last sync, Sync now and Forget this device (the sign-in stays), Pair
 * a device (scan, or type the address and code), and "Keep look and settings the same", on as Prism comes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class SyncSettingsTest : ListeningPageHarness(SettingsPageId.SPEAKERS_TVS_BROWSER) {
    private val pc = SyncPeer("pc-1", "Prism on DESK")
    private val control get() = container.sync as PendingSyncControl

    /** The app's real sync is the adapters' runner (AppContainer.sync); these screens are checked against a stand-in. */
    @Before fun standIn() {
        container.sync = PendingSyncControl(container.handoff.syncPairings)
    }

    private fun pairComputer(peer: SyncPeer = pc) {
        container.handoff.savePairing(peer.id, peer.name, "ab".repeat(32))
        container.handoff.syncSetup.paired(peer)
    }

    @Test fun aSyncPairingIsRecordedTheOfferAskedOnceAndTheFirstSyncStarted() {
        // The offer is the playlist mirror's own sheet (AppContainer.mirrorOffer), asked while signed in.
        kotlinx.coroutines.runBlocking { container.settings.fromBackup(mapOf("cookie" to "s:SAPISID=test; SID=test", "account_name" to "s:Test Listener"), settings = false, accounts = true) }
        compose.waitUntil(5_000) { container.settings.current.isLoggedIn }
        assertFalse(container.playlistMirror.offer.value)
        pairComputer()
        assertEquals(listOf(pc), container.handoff.syncPairings.peers.value)
        assertEquals(listOf(pc), control.pairedPeers.value)
        assertEquals(listOf(pc), control.firstSyncs)
        assertTrue(container.playlistMirror.offer.value)
        assertEquals("ab".repeat(32), container.handoff.syncPairings.keyFor(pc.id))
        // Not now: the switch stays off, and the offer (playlist_mirror_offered) is never asked again.
        container.playlistMirror.answer(false)
        compose.waitUntil(5_000) { container.settings.current.library.mirrorOffered }
        assertFalse(container.settings.current.library.mirror)
        // Another computer, and the same one again: the offer isn't asked again; each pairing starts its first sync.
        val other = SyncPeer("pc-2", "Prism on LAPTOP")
        pairComputer(other)
        pairComputer()
        assertFalse(container.playlistMirror.offer.value)
        assertEquals(listOf(pc, other, pc), control.firstSyncs)
        // A plain Connect pairing (a tablet, a TV) is no sync pairing.
        container.handoff.savePairing("tv-1", "Living room TV", "cd".repeat(32))
        assertEquals(listOf(pc, other), control.pairedPeers.value)
    }

    @Test fun signedOutTheOfferWaitsForAPairingSignedIn() {
        var asked = 0
        val real = container.mirrorOffer
        container.mirrorOffer = MirrorOffer { asked++; real.ask() }
        pairComputer()
        // Asked at the pairing, but not shown signed out (nothing to keep the playlists in), and not used up.
        assertEquals(1, asked)
        assertFalse(container.playlistMirror.offer.value)
        assertFalse(container.settings.current.library.mirrorOffered)
    }

    @Test fun forgettingRemovesTheSyncPairingButNotTheSignIn() {
        pairComputer()
        runCatching { kotlinx.coroutines.runBlocking { container.settings.fromBackup(mapOf("cookie" to "SAPISID=test; SID=test", "account_name" to "Test Listener"), settings = false, accounts = true) } }
        val signedIn = stored.cookie
        control.forget(pc)
        assertTrue(control.pairedPeers.value.isEmpty())
        assertNull(container.handoff.secretFor(pc.id))
        assertEquals(signedIn, stored.cookie)
        // Forgetting through handoff's own list takes the mark with it.
        pairComputer()
        container.handoff.forget(pc.id)
        assertTrue(container.handoff.syncPairings.peers.value.isEmpty())
    }

    @Test fun theSyncGroupOnAFreshInstall() {
        assertTrue(AppSettings().behavior.syncLookSettings)
        show()
        assertBudgets("defaults")
        val pair = tr(R.string.device_sync_pair)
        assertEquals(SettingsTags.ROW_LINK, typeOf(pair))
        assertEquals(tr(R.string.device_sync_scan), valueOf(pair))
        assertFalse(hasRow(tr(R.string.device_sync_now)))
        assertFalse(hasRow(tr(R.string.device_sync_devices)))
        assertEquals(SettingsTags.ROW_SWITCH, typeOf(tr(R.string.device_sync_look)))
        tap(tr(R.string.device_sync_look))
        until("sync_look_settings off") { !it.behavior.syncLookSettings }
        // Pair a device: the camera hint and where the computer's QR is.
        tap(pair)
        compose.onNode(hasText(tr(R.string.device_sync_scan)) and hasTestTag("settings:connect:text")).assertExists()
        compose.onNode(hasText(tr(R.string.settings), substring = true) and hasText(tr(R.string.device_sync_pair), substring = true) and hasTestTag("settings:connect:text")).assertExists()
    }

    @Test fun aPairedComputerShowsWithItsLastSyncAndCanBeForgotten() {
        pairComputer()
        control.setLastSynced(pc, 1_765_000_000_000)
        show()
        assertBudgets("a computer paired")
        val devices = tr(R.string.device_sync_devices)
        assertEquals(pc.name, valueOf(devices))
        assertEquals(lastSyncedLine(1_765_000_000_000), valueOf(tr(R.string.device_sync_now)))
        tap(tr(R.string.device_sync_now))
        compose.waitUntil(5_000) { control.syncNows == 1 }
        control.setState(SyncState.Failed(pc, "No answer"))
        compose.waitUntil(5_000) { valueOf(tr(R.string.device_sync_now)) == tr(R.string.device_sync_failed, "No answer") }
        tap(devices)
        compose.onNode(hasText(lastSyncedLine(1_765_000_000_000))).assertExists()
        compose.onNode(hasText(tr(R.string.device_sync_forget))).performScrollTo().performClick()
        compose.waitUntil(5_000) { control.pairedPeers.value.isEmpty() }
        assertNull(container.handoff.secretFor(pc.id))
    }

    @Test fun theWordsAndSearch() {
        assertEquals(tr(R.string.device_sync_not_yet), lastSyncedLine(null))
        assertEquals(tr(R.string.syncing), syncNowValue(SyncState.Syncing(pc), null))
        assertTrue(SettingsIndex.search("sync computer").any { it.page == SettingsPageId.SPEAKERS_TVS_BROWSER && it.group == tr(R.string.device_sync) })
        assertTrue(SettingsIndex.search(tr(R.string.device_sync_look)).any { it.title == tr(R.string.device_sync_look) })
        // The phone's Connect port is the one a computer leaves out of its address.
        assertEquals(Handoff.PORT, SyncTyping.DEFAULT_PORT)
    }

    @Test fun aSyncQrLinkAndTypedCodes() {
        container.handoff.pairFromLink(android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=Prism%20on%20DESK&c=482913&y=1"))
        compose.waitUntil(5_000) { container.handoff.linkPair.value != null }
        val ask = container.handoff.linkPair.value!!
        assertTrue(ask.sync)
        assertFalse(ask.signIn)
        container.handoff.answerLinkPair(false)
        // The sign-in page's QR, and Settings → Sync's on a signed-out computer (s=1&y=1): sign in, then sync.
        container.handoff.pairFromLink(android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=Prism&c=482913&s=1&y=1"))
        compose.waitUntil(5_000) { container.handoff.linkPair.value != null }
        container.handoff.linkPair.value!!.let { assertTrue(it.sync); assertTrue(it.signIn) }
        container.handoff.answerLinkPair(false)
        // A plain sign-in link (s=1 alone, an older computer) is no sync link.
        container.handoff.pairFromLink(android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=Prism&c=482913&s=1"))
        compose.waitUntil(5_000) { container.handoff.linkPair.value != null }
        assertFalse(container.handoff.linkPair.value!!.sync)
        container.handoff.answerLinkPair(false)
        // Typed: six digits and an address, or what's wrong.
        assertEquals(tr(R.string.device_sync_six_digits), container.handoff.pairForSync("192.168.1.20", "12345"))
        assertEquals(tr(R.string.device_sync_type_address), container.handoff.pairForSync("not an address", "123456"))
    }

    /** The pairing ask says in plain words when the link is for sync, and what the computer gets. */
    @Test fun theAskSaysWhenItIsForSync() {
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(com.prism.music.ui.theme.LocalContainer provides container) {
                com.prism.music.ui.theme.PrismTheme(stored, artworkColor = null) { com.prism.music.ui.components.HandoffDialogs() }
            }
        }
        container.handoff.pairFromLink(android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=DESK&c=482913&y=1"))
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(tr(R.string.device_sync_pair_title, "DESK"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(tr(R.string.device_sync_pair_body), substring = true)).assertExists()
        container.handoff.answerLinkPair(false)
        compose.waitForIdle()
        // Not for sync: the plain ask, no sync words.
        container.handoff.pairFromLink(android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=DESK&c=482913"))
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(tr(R.string.pair_with_2, "DESK"))).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasText(tr(R.string.device_sync_pair_body), substring = true)).fetchSemanticsNodes().isEmpty())
        container.handoff.answerLinkPair(false)
    }

    /** A sign-in to another YouTube account drops the phone's sync marks; signing out keeps them. */
    @Test fun anotherAccountDropsTheMarksAndSigningOutKeepsThem() {
        fun signIn(id: String) = kotlinx.coroutines.runBlocking { container.settings.saveAccount("SAPISID=test; SID=test", "", "$id||") }
        signIn("acct-a")
        compose.waitUntil(5_000) { stored.dataSyncId.startsWith("acct-a") }
        Thread.sleep(300)
        pairComputer()
        assertEquals(listOf(pc), container.handoff.syncPairings.peers.value)
        // Signed out: kept.
        container.settings.logout()
        compose.waitUntil(5_000) { stored.dataSyncId.isEmpty() }
        Thread.sleep(300)
        assertEquals(listOf(pc), container.handoff.syncPairings.peers.value)
        // The same account again: kept; another: dropped, the Connect pairing stays.
        signIn("acct-a")
        Thread.sleep(300)
        assertEquals(listOf(pc), container.handoff.syncPairings.peers.value)
        signIn("acct-b")
        compose.waitUntil(5_000) { container.handoff.syncPairings.peers.value.isEmpty() }
        assertEquals("ab".repeat(32), container.handoff.secretFor(pc.id))
    }

    /** Round 2, B: a pair suspended by a session's account check says so, and has no key for the transport. */
    @Test fun aSuspendedComputerSaysSo() {
        pairComputer()
        val check = com.prism.music.sync.control.SyncAccountCheck
        assertEquals(Outcome.GO, check.settle(Verdict.SAME, pc, container.handoff.syncPairings))
        assertEquals(Outcome.HOLD, check.settle(Verdict.HOLD, pc, container.handoff.syncPairings))
        assertEquals(Outcome.SUSPENDED, check.settle(Verdict.OTHER, pc, container.handoff.syncPairings))
        assertNull(container.handoff.syncPairings.keyFor(pc.id))
        show()
        val devices = tr(R.string.device_sync_devices)
        assertTrue(valueOf(devices).contains(tr(R.string.device_sync_suspended)))
        tap(devices)
        compose.onNode(hasText(tr(R.string.device_sync_suspended))).assertExists()
        // Pairing again lifts it.
        pairComputer()
        assertEquals("ab".repeat(32), container.handoff.syncPairings.keyFor(pc.id))
    }

    /** Round 3, items 1-2: the phone's identity has three states, and a switch drops the marks before the id is known. */
    @Test fun aSwitchOnThePhoneDropsTheMarksBeforeTheIdIsKnown() {
        assertEquals(SyncIdentity.SignedOut, container.handoff.syncIdentity)
        kotlinx.coroutines.runBlocking { container.settings.saveAccount("SAPISID=one; SID=one", "", "") }
        compose.waitUntil(5_000) { stored.isLoggedIn }
        assertEquals(SyncIdentity.Unknown, container.handoff.syncIdentity)
        kotlinx.coroutines.runBlocking { container.settings.saveIdentity(0, "acct-a||") }
        compose.waitUntil(5_000) { container.handoff.syncIdentity == SyncIdentity.Known("acct-a") }
        container.settings.saveAccountInfo("A", "a@example.com", null)
        Thread.sleep(300)
        pairComputer()
        assertEquals(listOf(pc), container.handoff.syncPairings.peers.value)
        // Another account's session, its id not fetched (the fetch failed): dropped now.
        kotlinx.coroutines.runBlocking { container.settings.saveAccount("SAPISID=two; SID=two", "", "") }
        container.settings.saveAccountInfo("B", "b@example.com", null)
        compose.waitUntil(5_000) { container.handoff.syncPairings.peers.value.isEmpty() }
        assertEquals(SyncIdentity.Unknown, container.handoff.syncIdentity)
    }

    private fun showHandoffDialogs() = compose.setContent {
        androidx.compose.runtime.CompositionLocalProvider(com.prism.music.ui.theme.LocalContainer provides container) {
            com.prism.music.ui.theme.PrismTheme(stored, artworkColor = null) { com.prism.music.ui.components.HandoffDialogs() }
        }
    }

    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /**
     * A new Prism playlist (signed out) says where it's kept: on this phone alone with no sync pairing, and on the
     * devices it syncs with too once a computer is paired. The empty list's line says the same.
     */
    @Test fun aNewPrismPlaylistSaysItSyncsOnlyWhenPaired() {
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(com.prism.music.ui.theme.LocalContainer provides container) {
                com.prism.music.ui.theme.PrismTheme(stored, artworkColor = null) {
                    // NewPlaylistDialog's own line, without its text field (whose cursor never lets Robolectric idle).
                    androidx.compose.material3.Text(com.prism.music.ui.components.keptWhereNote(com.prism.music.ui.components.syncPaired()))
                }
            }
        }
        compose.waitUntil(5_000) { shows(tr(R.string.kept_on_this_phone_and_in)) }
        assertFalse(shows(tr(R.string.kept_on_this_phone_and_synced)))
        pairComputer()
        compose.waitUntil(5_000) { shows(tr(R.string.kept_on_this_phone_and_synced)) }
        assertFalse(shows(tr(R.string.kept_on_this_phone_and_in)))
        assertEquals(tr(R.string.make_your_first_playlist_it_s), com.prism.music.ui.components.firstPlaylistNote(false))
        assertEquals(tr(R.string.make_your_first_playlist_synced), com.prism.music.ui.components.firstPlaylistNote(true))
        assertTrue(tr(R.string.kept_on_this_phone_and_synced) != tr(R.string.kept_on_this_phone_and_in))
    }

    /**
     * A computer's QR that asks for a sign-in too (s=1&y=1): a signed-out phone says it only pairs for sync, never that
     * it signs the computer in; a signed-in one says the sign-in is asked next. Either way the note says computer, not TV.
     */
    @Test fun theSyncAskPromisesASignInOnlyWhenThisPhoneHasOne() {
        showHandoffDialogs()
        val link = android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=DESK&c=482913&s=1&y=1")
        assertFalse(container.settings.current.isLoggedIn)
        container.handoff.pairFromLink(link)
        compose.waitUntil(5_000) { shows(tr(R.string.device_sync_pair_title, "DESK")) }
        assertTrue(shows(tr(R.string.device_sync_pair_signed_out, "DESK")))
        assertFalse(shows(tr(R.string.device_sync_pair_then_sign_in, "DESK")))
        assertTrue(shows(tr(R.string.device_sync_pair_note, "DESK", "192.168.1.20")))
        assertFalse(shows(tr(R.string.tv_link_pair_note, "DESK", "192.168.1.20")))
        container.handoff.answerLinkPair(false)
        compose.waitForIdle()
        // Signed in: the sign-in is asked for next.
        kotlinx.coroutines.runBlocking { container.settings.fromBackup(mapOf("cookie" to "s:SAPISID=test; SID=test", "account_name" to "s:Test Listener"), settings = false, accounts = true) }
        compose.waitUntil(5_000) { container.settings.current.isLoggedIn }
        container.handoff.pairFromLink(link)
        compose.waitUntil(5_000) { shows(tr(R.string.device_sync_pair_then_sign_in, "DESK")) }
        assertFalse(shows(tr(R.string.device_sync_pair_signed_out, "DESK")))
        container.handoff.answerLinkPair(false)
        compose.waitForIdle()
        // Settings → Sync's QR on a signed-in computer (y=1 alone): no word about a sign-in either way.
        container.handoff.pairFromLink(android.net.Uri.parse("prism://pair?h=192.168.1.20&p=47321&n=DESK&c=482913&y=1"))
        compose.waitUntil(5_000) { shows(tr(R.string.device_sync_pair_title, "DESK")) }
        assertFalse(shows(tr(R.string.device_sync_pair_then_sign_in, "DESK")))
        assertFalse(shows(tr(R.string.device_sync_pair_signed_out, "DESK")))
        container.handoff.answerLinkPair(false)
    }
}
