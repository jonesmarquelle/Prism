package com.prism.music

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.ui.player.rememberSongCanvas
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 1.8.9, battery: a song change while Prism is off screen (another app in front, the screen off) asks for no canvas, and
 * hands the player none to decode. A real activity and its own recomposer, which goes on recomposing while stopped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CanvasOffScreenTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private var songId by mutableStateOf("a")

    /** The songs the canvas was asked for, in order. */
    private val asked = ArrayList<String>()
    /** What the player would draw now. */
    private var drawn: String? = null
    /** A song here waits for its canvas until completed. */
    private val pending = HashMap<String, CompletableDeferred<Unit>>()

    private fun url(id: String) = "https://example.test/$id.mp4"

    private fun start() {
        activity.get().setContent {
            val id = songId
            // Every song has a cached canvas too (an animated cover looked up before).
            val canvas = rememberSongCanvas(id, CanvasArtwork(url = "cached-$id")) { _, show ->
                asked += id
                pending[id]?.await()
                show(CanvasArtwork(url = url(id)))
            }
            SideEffect { drawn = canvas?.url }
        }
        idle()
    }

    private fun idle() {
        Snapshot.sendApplyNotifications()
        repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
    }

    private fun leave() { activity.pause().stop(); idle() }
    private fun comeBack() { activity.restart().start().resume(); idle() }
    private fun skipTo(id: String) { songId = id; idle() }

    @Test fun aSkipOffScreenAsksForNothingUntilPrismIsBack() {
        start()
        assertEquals(listOf("a"), asked)
        leave()
        skipTo("b")
        skipTo("c")
        assertEquals(listOf("a"), asked)
        assertEquals(null, drawn)
        comeBack()
        assertEquals(listOf("a", "c"), asked)
        assertEquals(url("c"), drawn)
    }

    @Test fun theSongThatWasUpStaysUpWithoutBeingAskedAgain() {
        start()
        leave()
        assertEquals(url("a"), drawn)
        comeBack()
        assertEquals(listOf("a"), asked)
        assertEquals(url("a"), drawn)
    }

    @Test fun skippingBackToItOffScreenStillHandsThePlayerNothing() {
        start()
        leave()
        skipTo("b")
        skipTo("a")
        assertEquals(null, drawn)
        assertEquals(listOf("a"), asked)
        comeBack()
        assertEquals(listOf("a", "a"), asked)
        assertEquals(url("a"), drawn)
    }

    @Test fun aLookUpCutOffByLeavingIsMadeAgain() {
        pending["a"] = CompletableDeferred()
        start()
        leave()
        pending.remove("a")!!.complete(Unit)
        idle()
        assertEquals("cached-a", drawn)
        comeBack()
        assertEquals(listOf("a", "a"), asked)
        assertEquals(url("a"), drawn)
    }
}
