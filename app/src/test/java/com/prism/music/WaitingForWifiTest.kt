package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTouchInput
import com.prism.music.download.OnceOnMobile
import com.prism.music.download.WifiHint
import com.prism.music.ui.components.LookUndoBar
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I296 (1.8.9.6, #810): a tap on Download over mobile data with "Wi-Fi only" on says "Waiting for Wi-Fi" once, with a
 * "Download now" button for that one song. The decision ([WifiHint]), the one-song rule ([OnceOnMobile]) and the bar's
 * button are tested here; the tap handlers all go through `DownloadRepository.downloadFromTap`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class WaitingForWifiTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val made = lazy { AppContainer(app) }
    private val container by made

    @After fun clear() {
        if (made.isInitialized()) runCatching { container.db.clearAllTables() }
        made.closeAfterTest()
    }

    @Test fun onMobileDataWithWifiOnlyOneHintThenNoneForAMinute() {
        var now = 1_000L
        val hint = WifiHint { now }
        assertTrue("the first tap", hint.take(wifiOnly = true, online = true, metered = true))
        now += 5_000
        assertFalse("a second tap within a minute", hint.take(true, true, true))
        now += 54_000
        assertFalse("59 s after the first", hint.take(true, true, true))
        now += 1_000
        assertTrue("a minute after the first", hint.take(true, true, true))
    }

    @Test fun peekSaysWhetherTheMenuShouldCloseWithoutUsingTheHint() {
        var now = 1_000L
        val hint = WifiHint { now }
        assertTrue(hint.peek(true, true, true))
        assertTrue("peeking again changes nothing", hint.peek(true, true, true))
        assertTrue(hint.take(true, true, true))
        assertFalse("within the minute the sheet stays open", hint.peek(true, true, true))
        now += 60_000
        assertTrue(hint.peek(true, true, true))
        assertFalse(hint.peek(false, true, true))
    }

    @Test fun noHintWhereTheDownloadIsNotWaitingForWifi() {
        val hint = WifiHint { 1_000L }
        assertFalse("Wi-Fi only off", hint.take(wifiOnly = false, online = true, metered = true))
        assertFalse("on Wi-Fi", hint.take(wifiOnly = true, online = true, metered = false))
        assertFalse("offline", hint.take(wifiOnly = true, online = false, metered = true))
        // None of those used up the hint.
        assertTrue(hint.take(true, true, true))
    }

    @Test fun downloadNowLetsOnlyThatSongUseMobileData() {
        assertTrue("the song asked for is the only one waiting", OnceOnMobile.allows(setOf("a"), setOf("a")))
        assertFalse("another song waits too: the network rule stays", OnceOnMobile.allows(setOf("a", "b"), setOf("a")))
        assertTrue(OnceOnMobile.allows(setOf("a", "b"), setOf("a", "b")))
        assertFalse("nothing waiting", OnceOnMobile.allows(emptySet(), setOf("a")))
    }

    /**
     * 1.9.0 check P2: with a music video's part waiting, "Download now" neither started the song nor let go of the others:
     * everything stood still until Wi-Fi. The parts are held like the other songs, so the one asked for comes down.
     */
    @Test fun aWaitingMusicVideoIsHeldTooAndTheSongAskedForComesDown() {
        val parts = setOf("vpic:b", "vaud:b")
        val first = OnceOnMobile.plan(songs = setOf("a", "b"), videoParts = parts, once = setOf("a"), held = emptySet())
        assertEquals(setOf("b", "vpic:b", "vaud:b"), first.hold)
        assertFalse("not before they are held", first.mobile)
        val then = OnceOnMobile.plan(setOf("a", "b"), videoParts = emptySet(), once = setOf("a"), held = first.hold)
        assertEquals(OnceOnMobile.Plan(mobile = true, hold = emptySet()), then)
        // Its own video waits for Wi-Fi as well: only the song was asked for.
        assertEquals(setOf("vpic:a"), OnceOnMobile.plan(setOf("a"), setOf("vpic:a"), setOf("a"), emptySet()).hold)
    }

    @Test fun nothingIsHeldWhenNoSongWasAskedFor() =
        assertEquals(OnceOnMobile.Plan(mobile = false, hold = emptySet()), OnceOnMobile.plan(setOf("a"), setOf("vpic:b"), emptySet(), emptySet()))

    /** The same on the real download list: the waiting video part is stopped, and the network rule lets the song through. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun downloadNowGetsPastAWaitingMusicVideoInTheDownloadList() {
        fun request(id: String) = androidx.media3.exoplayer.offline.DownloadRequest.Builder(id, android.net.Uri.parse("prism://audio/$id")).build()
        fun until(what: String, ok: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!ok()) {
                assertTrue("never: $what", System.currentTimeMillis() < end)
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
        }
        // On mobile data.
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        org.robolectric.Shadows.shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        org.robolectric.Shadows.shadowOf(caps).addTransportType(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        org.robolectric.Shadows.shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        container.settings.setDownloadWifiOnly(true)
        val downloads = container.downloads
        val manager = downloads.manager
        until("Wi-Fi only") { container.settings.current.downloadWifiOnly && manager.requirements.isUnmeteredNetworkRequired }
        manager.resumeDownloads()
        for (id in listOf("vpic:other", "other", "asked")) manager.addDownload(request(id))
        until("all three wait") { manager.currentDownloads.size == 3 && downloads.downloads.value.keys == setOf("other", "asked") }
        downloads.downloadNow(com.prism.music.data.model.Song("asked", "Asked"))
        until("the song may use mobile data") { manager.requirements.isNetworkRequired && !manager.requirements.isUnmeteredNetworkRequired }
        val index = manager.downloadIndex
        until("the others are held") { listOf("vpic:other", "other").all { index.getDownload(it)!!.stopReason == com.prism.music.download.WIFI_HOLD_STOP } }
        assertEquals(androidx.media3.exoplayer.offline.Download.STOP_REASON_NONE, index.getDownload("asked")!!.stopReason)
        // Out of the list (done, or taken out): the others wait for Wi-Fi again, held by nothing.
        manager.removeDownload("asked")
        until("the others let go") { listOf("vpic:other", "other").all { index.getDownload(it)!!.stopReason == androidx.media3.exoplayer.offline.Download.STOP_REASON_NONE } }
        until("Wi-Fi only again") { manager.requirements.isUnmeteredNetworkRequired }
    }

    @Test fun anIdThatNeverReachesTheListStopsHoldingTheOthersAfterTheGraceTime() {
        val once = mapOf("video1" to 1_000L)
        assertEquals("just asked: kept", once, OnceOnMobile.prune(once, emptySet(), 1_000L + OnceOnMobile.GRACE_MS - 1, unmetered = false))
        assertTrue("never showed up: dropped", OnceOnMobile.prune(once, emptySet(), 1_000L + OnceOnMobile.GRACE_MS, unmetered = false).isEmpty())
        assertEquals("waiting in the list: kept", once, OnceOnMobile.prune(once, setOf("video1"), 1_000L + 10 * OnceOnMobile.GRACE_MS, unmetered = false))
        assertTrue("finished (no longer waiting): dropped", OnceOnMobile.prune(once, setOf("other"), 1_000L + OnceOnMobile.GRACE_MS, unmetered = false).isEmpty())
    }

    @Test fun wifiReturningReleasesEverything() {
        val once = mapOf("a" to 1_000L, "b" to 1_000L)
        assertTrue(OnceOnMobile.prune(once, setOf("a", "b"), 1_001L, unmetered = true).isEmpty())
    }

    @Test fun theBarOffersDownloadNowAndRunsIt() {
        var downloaded = 0
        compose.setContent {
            val s by container.settings.stored.collectAsState()
            CompositionLocalProvider(LocalContainer provides container) {
                PrismTheme(s, artworkColor = null) { CompositionLocalProvider(LocalAppSettings provides s) { LookUndoBar() } }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { container.looks.offerAction(tr(R.string.waiting_for_wi_fi), tr(R.string.download_now)) { downloaded++ } }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(tr(R.string.download_now))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(tr(R.string.waiting_for_wi_fi))).assertExists()
        assertEquals("no Undo button on this one", 0, compose.onAllNodes(hasText(tr(R.string.undo))).fetchSemanticsNodes().size)
        compose.onNode(hasText(tr(R.string.download_now)) and hasClickAction()).fingerTap()
        assertEquals(1, downloaded)
    }

    /** The hold's stop reason is in the download index: after a restart (a new repository) nothing may stay held. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun aDownloadLeftHeldByARestartedAppIsLetGo() {
        val index = androidx.media3.exoplayer.offline.DefaultDownloadIndex(container.databaseProvider)
        val request = androidx.media3.exoplayer.offline.DownloadRequest.Builder("held1", android.net.Uri.parse("prism://audio/held1")).build()
        val held = androidx.media3.exoplayer.offline.Download(
            request, androidx.media3.exoplayer.offline.Download.STATE_STOPPED, 1L, 1L, -1L,
            com.prism.music.download.WIFI_HOLD_STOP, androidx.media3.exoplayer.offline.Download.FAILURE_REASON_NONE,
        )
        index.putDownload(held)
        assertEquals(com.prism.music.download.WIFI_HOLD_STOP, index.getDownload("held1")!!.stopReason)
        container.downloads // the repository starts and reads the index
        val until = System.currentTimeMillis() + 10_000
        while (index.getDownload("held1")!!.stopReason != androidx.media3.exoplayer.offline.Download.STOP_REASON_NONE && System.currentTimeMillis() < until) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        assertEquals(androidx.media3.exoplayer.offline.Download.STOP_REASON_NONE, index.getDownload("held1")!!.stopReason)
    }

    private fun SemanticsNodeInteraction.fingerTap() {
        performTouchInput {
            down(center)
            advanceEventTime(30)
            moveBy(Offset(1f, 1f))
            advanceEventTime(30)
            up()
        }
        compose.waitForIdle()
    }
}
