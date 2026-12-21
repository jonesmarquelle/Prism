package com.prism.music

import com.prism.music.sync.control.DeferredSyncControl
import com.prism.music.sync.control.SyncPeer
import com.prism.music.ui.screens.settings.SettingsPageId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The phone's sync as the app wires it (AppContainer.sync, AppContainer.phoneSync): Settings → Sync opened with nothing
 * paired builds nothing on the main thread; a sync pairing builds the real runner, off it (review item 4).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class PhoneSyncWiringTest : ListeningPageHarness(SettingsPageId.SPEAKERS_TVS_BROWSER) {
    @Test fun openingSyncWithNothingPairedBuildsNothing() {
        show()
        assertTrue(container.sync is DeferredSyncControl)
        compose.waitForIdle()
        Thread.sleep(300)
        assertFalse(container.phoneSyncMade)
    }

    @Test fun aSyncPairingBuildsTheRealRunner() {
        val pc = SyncPeer("pc-1", "Prism on DESK")
        container.handoff.savePairing(pc.id, pc.name, "ab".repeat(32))
        container.handoff.syncSetup.paired(pc)
        compose.waitUntil(10_000) { container.phoneSyncMade }
        compose.waitUntil(10_000) { (container.sync as DeferredSyncControl).made }
        assertTrue(container.sync.pairedPeers.value == listOf(pc))
    }
}
