package desktop.ui.sync

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.R
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.PendingSyncControl
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncCounts
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.control.SyncSetup
import com.prism.music.sync.control.SyncState
import com.prism.music.tr
import com.prism.music.ui.theme.LocalContainer
import desktop.signin.SyncPanel
import desktop.test.TestSettings
import desktop.ui.settings.SettingsActions
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsScreen
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The desktop's side of phone/desktop sync's setup: the first sync's "Bringing your Prism…" line (and its failure with
 * Try again), and Settings → Speakers, TVs & browser → Sync (devices with their last sync, Forget this device, Sync now,
 * Pair a device's QR listening only while shown, and D3's switch, on as Prism comes).
 */
class SyncUiTest {
    @get:Rule val rule = createComposeRule()

    private val phone = SyncPeer("phone-1", "Test Pixel")

    private class FakePanel(override val control: SyncControl) : SyncPanel {
        override val code = MutableStateFlow<String?>("482913")
        var opened = 0
        var closed = 0
        override fun open() { opened++ }
        override fun close() { closed++ }
        override fun link(): String? = "prism://pair?h=192.168.1.5&p=47321&n=Prism%20on%20TEST&c=${code.value}&y=1"
        override fun typedAddress(): String? = "192.168.1.5"
        override val signedOut = MutableStateFlow(false)
        override val suspended = MutableStateFlow<Set<String>>(emptySet())
    }

    @Test fun theFirstSyncsLinesInPlainWords() {
        assertEquals(tr(R.string.d_sync_bringing), syncNote(SyncState.Syncing(phone, first = true))?.text)
        assertEquals(tr(R.string.d_sync_here), syncNote(SyncState.Done(phone, SyncCounts(3, 1, 200), first = true))?.text)
        val failed = syncNote(SyncState.Failed(phone, "The phone isn't on this Wi-Fi.", first = true))
        assertTrue(failed is SyncNote.Failed)
        assertEquals(tr(R.string.d_sync_failed, "The phone isn't on this Wi-Fi."), failed!!.text)
        // Later syncs are quiet here (Settings → Sync shows them).
        assertNull(syncNote(SyncState.Syncing(phone)))
        assertNull(syncNote(SyncState.Done(phone)))
        assertNull(syncNote(SyncState.Failed(phone, "x")))
        assertNull(syncNote(SyncState.Idle))
        assertEquals(tr(R.string.syncing), syncNowLine(SyncState.Syncing(phone)))
        assertNull(syncNowLine(SyncState.Done(phone)))
        assertEquals(tr(R.string.device_sync_not_yet), lastSyncedLine(null))
        assertTrue(lastSyncedLine(1_765_000_000_000).startsWith(tr(R.string.device_sync_last, "").trim()))
    }

    @Test fun aFailureShowsWithTryAgainWhichStartsTheFirstSyncAgain() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        rule.setContent { PrismDesktopTheme { SyncStatusOverlay(control) } }
        control.setState(SyncState.Syncing(phone, first = true))
        rule.onNodeWithText(tr(R.string.d_sync_bringing)).assertIsDisplayed()
        control.setState(SyncState.Failed(phone, "No answer", first = true))
        rule.onNodeWithText(tr(R.string.d_sync_failed, "No answer")).assertIsDisplayed()
        rule.onNodeWithTag(SyncTags.TRY_AGAIN).performClick()
        rule.waitForIdle()
        assertEquals(listOf(phone), control.firstSyncs)
        control.setState(SyncState.Done(phone, first = true))
        rule.onNodeWithText(tr(R.string.d_sync_here)).assertIsDisplayed()
    }

    /** Item 5: Close puts the card away in every state, and "Bringing" gives up into the failure with Try again. */
    @Test fun theCardClosesAndGivesUpAfterAWhile() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        rule.mainClock.autoAdvance = false
        rule.setContent { PrismDesktopTheme { SyncStatusOverlay(control, giveUpMs = 5_000) } }
        control.setState(SyncState.Syncing(phone, first = true))
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText(tr(R.string.d_sync_bringing)).assertIsDisplayed()
        rule.onNodeWithTag(SyncTags.TRY_AGAIN).assertDoesNotExist()
        rule.mainClock.advanceTimeBy(6_000)
        rule.onNodeWithText(tr(R.string.d_sync_failed, tr(R.string.d_sync_too_long))).assertIsDisplayed()
        rule.onNodeWithTag(SyncTags.TRY_AGAIN).performClick()
        rule.mainClock.advanceTimeBy(100)
        assertEquals(listOf(phone), control.firstSyncs)
        // Close, while still bringing: gone, and the app goes on.
        control.setState(SyncState.Syncing(phone, first = true))
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag(SyncTags.CLOSE).performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag(SyncTags.STATUS).assertDoesNotExist()
        assertEquals(GIVE_UP_MS, 120_000L)
    }

    private fun showSettings(panel: SyncPanel?, repo: com.prism.music.data.prefs.SettingsRepository) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, SettingsPage.SPEAKERS_TVS_BROWSER, {}, actions = SettingsActions(sync = panel))
                }
            }
        }
    }

    @Test fun settingsSyncListsTheDeviceAndForgetsIt() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        SyncSetup(pairings, { control }).paired(phone)
        control.setLastSynced(phone, 1_765_000_000_000)
        val panel = FakePanel(control)
        val repo = TestSettings.fresh()
        showSettings(panel, repo)
        rule.onNodeWithText(phone.name).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(lastSyncedLine(1_765_000_000_000)).assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.device_sync_now)).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(1, control.syncNows)
        rule.onNodeWithText(phone.name).performScrollTo().performClick()
        rule.onNodeWithText(tr(R.string.device_sync_forget)).performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(control.pairedPeers.value.isEmpty())
        assertFalse(pairings.isPaired(phone.id))
        rule.onNodeWithText(tr(R.string.device_sync_now)).assertDoesNotExist()
    }

    /** Round 2, C: signed out here, the panel says to scan (typing the code can't sign this computer in). */
    @Test fun signedOutThePanelSaysToScanInsteadOfTyping() {
        val panel = FakePanel(PendingSyncControl(MemorySyncPairings())).apply { signedOut.value = true }
        showSettings(panel, TestSettings.fresh())
        rule.onNodeWithText(tr(R.string.device_sync_pair)).performScrollTo().performClick()
        rule.onNodeWithTag(SyncTags.SIGNED_OUT).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.d_sync_scan_signed_out_2)).assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.d_sync_typed, tr(R.string.device_sync_type), "192.168.1.5", "482 913")).assertDoesNotExist()
        // Signed in: the typed line comes back.
        panel.signedOut.value = false
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.SIGNED_OUT).assertDoesNotExist()
        rule.onNodeWithText(tr(R.string.d_sync_typed, tr(R.string.device_sync_type), "192.168.1.5", "482 913")).assertExists()
    }

    /** Round 2, B: a suspended pair is listed with what to do. */
    @Test fun aSuspendedPairSaysSo() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        SyncSetup(pairings, { control }).paired(phone)
        val panel = FakePanel(control).apply { suspended.value = setOf(phone.id) }
        showSettings(panel, TestSettings.fresh())
        rule.onNodeWithText(tr(R.string.device_sync_suspended)).performScrollTo().assertIsDisplayed()
    }

    /** Round 3, item 4: a pair that never finished a session waits for the phone (scan again), never reads as synced. */
    @Test fun aPairThatNeverSyncedWaitsForThePhone() {
        val pairings = MemorySyncPairings().apply { pair(phone.id, "aa") }
        val control = PendingSyncControl(pairings)
        SyncSetup(pairings, { control }).paired(phone)
        showSettings(FakePanel(control), TestSettings.fresh())
        rule.onNodeWithText(tr(R.string.d_sync_waiting)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.device_sync_not_yet)).assertDoesNotExist()
    }

    @Test fun pairADeviceShowsTheQrAndListensOnlyWhileShown() {
        val panel = FakePanel(PendingSyncControl(MemorySyncPairings()))
        showSettings(panel, TestSettings.fresh())
        rule.onNodeWithTag(SyncTags.QR_PANEL).assertDoesNotExist()
        assertEquals(0, panel.opened)
        // Fix round 3, item 5: Windows' network prompt and a Private home network, said on the Sync page and with the QR.
        rule.onNodeWithTag(SyncTags.FIREWALL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.d_sync_firewall)).assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.device_sync_pair)).performScrollTo().performClick()
        rule.onNodeWithTag(SyncTags.QR_PANEL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag(SyncTags.FIREWALL).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("signin_qr").assertIsDisplayed()
        rule.onNodeWithText(tr(R.string.d_sync_typed, tr(R.string.device_sync_type), "192.168.1.5", "482 913")).assertIsDisplayed()
        assertEquals(1, panel.opened)
        rule.onNodeWithText(tr(R.string.device_sync_pair)).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.QR_PANEL).assertDoesNotExist()
        assertEquals(1, panel.closed)
    }

    @Test fun keepLookAndSettingsTheSameIsOnAsPrismComesAndSwitchesOff() {
        val repo = TestSettings.fresh()
        assertTrue(repo.current.behavior.syncLookSettings)
        // Without sync's controls (no sign-in controller) only the switch shows.
        showSettings(null, repo)
        rule.onNodeWithText(tr(R.string.device_sync_pair)).assertDoesNotExist()
        rule.onNodeWithText(tr(R.string.device_sync_look)).performScrollTo().performClick()
        rule.waitUntil(5_000) { !repo.current.behavior.syncLookSettings }
    }
}
