package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.offline.Download
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.download.VideoDownload
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.CollectionContent
import com.prism.music.ui.screens.CollectionType
import com.prism.music.ui.screens.DownloadKind
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #397 / #537 (1.8.8.5 L9): Downloads' chips All / Songs / Videos keep music videos apart from songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp", application = Application::class)
class DownloadKindsTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @org.junit.After fun close() = made.closeAfterTest()

    private val song = Song("s1", "Plain Song", listOf(ArtistRef("Mira Vale")), durationSec = 200)
    private val withVideo = Song("s2", "Song With Video", listOf(ArtistRef("Mira Vale")), durationSec = 210)
    private val video = Song("v1", "A Music Video", listOf(ArtistRef("Mira Vale")), durationSec = 220, isVideo = true)

    @Test fun eachChipShowsItsKind() {
        val saved = setOf("s2")
        fun shown(k: DownloadKind) = listOf(song, withVideo, video).filter { k.shows(it, it.id in saved) }.map { it.id }
        assertEquals(listOf("s1", "s2", "v1"), shown(DownloadKind.ALL))
        assertEquals(listOf("s1", "s2"), shown(DownloadKind.SONGS))
        assertEquals(listOf("s2", "v1"), shown(DownloadKind.VIDEOS))
    }

    @Test fun chipsOnlyWithBothKinds() {
        assertFalse(DownloadKind.worthShowing(listOf(song, withVideo)) { false })
        assertFalse(DownloadKind.worthShowing(listOf(video)) { false })
        assertTrue(DownloadKind.worthShowing(listOf(song, video)) { false })
        assertTrue(DownloadKind.worthShowing(listOf(song, withVideo)) { it.id == "s2" })
    }

    @Test fun theDownloadsPageFiltersByChip() {
        val page = CollectionPage("downloads", CollectionKind.PLAYLIST, "Downloads", "", thumbnail = null, songs = listOf(song, withVideo, video))
        val live = LiveCollection(page, c.scope, null)
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    CollectionContent(CollectionType.DOWNLOADS, live, null, bottomPadding = 0.dp) {}
                }
            }
        }
        compose.waitForIdle()
        // After the page has started the downloads (which publish their own, empty, list of saved videos once).
        compose.waitUntil(5_000) {
            c.videoState.value = mapOf("s2" to VideoDownload("vid-s2", Download.STATE_COMPLETED, 100f, 1L))
            Thread.sleep(50)
            c.videoState.value.isNotEmpty()
        }
        compose.waitForIdle()
        listOf("Plain Song", "Song With Video", "A Music Video").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithTag("downloadKind:VIDEOS").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Plain Song").assertDoesNotExist()
        compose.onNodeWithText("Song With Video").assertExists()
        compose.onNodeWithText("A Music Video").assertExists()
        compose.onNodeWithTag("downloadKind:SONGS").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Plain Song").assertExists()
        compose.onNodeWithText("Song With Video").assertExists()
        compose.onNodeWithText("A Music Video").assertDoesNotExist()
    }
}
