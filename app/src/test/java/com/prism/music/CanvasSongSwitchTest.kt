package com.prism.music

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.ui.player.rememberSongCanvas
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I89: when the song changes in NowPlaying, the old song's Canvas artwork must never linger under the new song's title
 * while the new song's async lookup is in flight.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CanvasSongSwitchTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchingSongShowsNewCachedCanvasOrNoneNeverOld() {
        val artA = CanvasArtwork(url = "https://example.test/songA.mp4")
        val cachedB = CanvasArtwork(url = "https://example.test/songB-cached.mp4")
        val artBRemote = CanvasArtwork(url = "https://example.test/songB-remote.mp4")

        var songId by mutableStateOf("songA")
        val cache = mapOf("songB" to cachedB)
        val pendingB = CompletableDeferred<CanvasArtwork?>()
        val pendingC = CompletableDeferred<CanvasArtwork?>()
        val seenShownOnStart = mutableMapOf<String, CanvasArtwork?>()

        compose.setContent {
            val canvas = rememberSongCanvas(songId, cache[songId]) { shown, show ->
                seenShownOnStart[songId] = shown()
                when (songId) {
                    "songA" -> show(artA)
                    "songB" -> show(pendingB.await())
                    "songC" -> show(pendingC.await())
                }
            }
            Text(canvas?.url ?: "none")
        }

        // Song A loads its canvas.
        compose.waitForIdle()
        compose.onNodeWithText(artA.url).assertIsDisplayed()

        // Switch to song B (has cached canvas; async lookup still suspended): must immediately show B's cached canvas.
        compose.runOnUiThread { songId = "songB" }
        compose.waitForIdle()
        compose.onNodeWithText(cachedB.url).assertIsDisplayed()
        compose.onNodeWithText(artA.url).assertDoesNotExist()
        assertEquals(cachedB, seenShownOnStart["songB"])

        // When B's async lookup finishes, it updates to the remote artwork.
        pendingB.complete(artBRemote)
        compose.waitForIdle()
        compose.onNodeWithText(artBRemote.url).assertIsDisplayed()

        // Switch to song C (no cached canvas; async lookup still suspended): must immediately show none, never B's.
        compose.runOnUiThread { songId = "songC" }
        compose.waitForIdle()
        compose.onNodeWithText("none").assertIsDisplayed()
        compose.onNodeWithText(artBRemote.url).assertDoesNotExist()
        assertEquals(null, seenShownOnStart["songC"])
    }
}
