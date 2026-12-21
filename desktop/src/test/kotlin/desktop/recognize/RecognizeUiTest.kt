package desktop.recognize

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.R
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.recognize.ShazamResult
import com.prism.music.tr
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Recognize by the search box: the microphone button opens it and it listens at once (to made-up sound here, never the
 * microphone), shows the song found, and plays it from where it was heard; a blocked microphone offers Windows' page.
 */
class RecognizeUiTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun cleanUp() = scope.cancel()

    private fun node(tag: String): SemanticsNodeInteraction = rule.onNodeWithTag(tag, useUnmergedTree = true)
    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private val tones = Microphone {
        object : MicStream {
            override val rate = 16_000
            var at = 0L
            override fun read(buf: ShortArray, off: Int, len: Int): Int {
                for (i in 0 until len) buf[off + i] = (0.3 * sin(2 * PI * 660 * (at + i) / 16_000.0) * 32767).toInt().toShort()
                at += len
                Thread.sleep(2)
                return len
            }
            override fun close() {}
        }
    }

    private val song = Song("yt1", "Made-up Title", listOf(ArtistRef("Made-up Artist")), durationSec = 200)

    private fun shell(parts: RecognizeParts, player: FakePlayer = FakePlayer()) {
        rule.setContent {
            CompositionLocalProvider(LocalRecognize provides parts) {
                PrismDesktopTheme { PrismDesktopShell(player = player, searchSource = SearchSource { SearchSections() }) }
            }
        }
        rule.waitForIdle()
    }

    private fun waitUntil(tag: String) = rule.waitUntil(15_000) { exists(tag) }

    @Test fun theButtonListensAndPlaysTheSongFromWhereItWasHeard() {
        val played = ArrayList<Pair<String, Long>>()
        val r = DesktopRecognizer(
            tones, { ShazamResult.Match("Made-up Title", "Made-up Artist", null, null, "k", null, offsetMs = 20_000) },
            findSong = { song }, history = { null }, scope = scope,
        )
        shell(RecognizeParts(r, play = { s, ms -> played += s.id to ms }))
        node(RecognizeTags.BUTTON).performClick()
        rule.waitForIdle()
        assertTrue(exists(RecognizeTags.DIALOG))
        waitUntil(RecognizeTags.FOUND)
        rule.onNode(hasText("Made-up Title") and hasAnyAncestor(hasTestTag(RecognizeTags.FOUND)), useUnmergedTree = true).assertExists()
        node(RecognizeTags.PLAY).performClick()
        rule.waitForIdle()
        assertEquals("yt1", played.single().first)
        assertTrue("from where it was heard (${played.single().second})", played.single().second >= 20_000)
        assertFalse("closed after", exists(RecognizeTags.DIALOG))
    }

    @Test fun aBlockedMicrophoneOffersWindowsSettings() {
        var opened = 0
        val r = DesktopRecognizer(Microphone { throw MicProblem.Blocked() }, { ShazamResult.NoMatch }, { null }, { null }, scope)
        shell(RecognizeParts(r, play = { _, _ -> }, openMicSettings = { opened++ }))
        node(RecognizeTags.BUTTON).performClick()
        waitUntil(RecognizeTags.MIC_SETTINGS)
        node(RecognizeTags.MESSAGE).assertTextContains(tr(R.string.d_mic_blocked))
        node(RecognizeTags.MIC_SETTINGS).performClick()
        rule.waitForIdle()
        assertEquals(1, opened)
    }

    @Test fun withoutRecognitionThereIsNoButton() {
        rule.setContent { PrismDesktopTheme { PrismDesktopShell(player = FakePlayer(), searchSource = SearchSource { SearchSections() }) } }
        rule.waitForIdle()
        assertFalse(exists(RecognizeTags.BUTTON))
    }
}
