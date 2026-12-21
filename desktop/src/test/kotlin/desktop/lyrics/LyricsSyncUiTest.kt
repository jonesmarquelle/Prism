package desktop.lyrics

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import desktop.lyrics.ui.LrclibShareContent
import desktop.lyrics.ui.LyricsSyncEditor
import desktop.lyrics.ui.SyncPlayer
import desktop.lyrics.ui.SyncTags
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The sync editor with the keyboard and mouse (B32), on a fake player; LRCLIB only through a fake. Made-up lines. */
@OptIn(ExperimentalTestApi::class)
class LyricsSyncUiTest {
    @get:Rule val rule = createComposeRule()

    private val song = Song("sync-song", "Made-up Song", listOf(ArtistRef("Made-up Artist")), durationSec = 200)
    private val lines = listOf(LyricLine(-1, "A made-up opening line"), LyricLine(-1, "Then a made-up middle"), LyricLine(-1, "And a made-up ending"))

    /** A player the test moves by hand. */
    private inner class Fake {
        var playingId by mutableStateOf<String?>(song.id)
        var playing by mutableStateOf(true)
        var position by mutableLongStateOf(0L)
        val seeks = ArrayList<Long>()
        var toggles = 0
        val player = SyncPlayer(
            playingId = { playingId }, playing = { playing }, positionNow = { position }, durationMs = { 200_000L },
            togglePlay = { toggles++; playing = !playing }, seekTo = { seeks += it; position = it },
        )
    }

    private fun show(fake: Fake, onSave: suspend (String) -> Boolean = { true }, publish: (suspend (LrclibPayload, (LrclibPublisher.Step) -> Unit) -> LrclibPublisher.Result)? = null, onClose: () -> Unit = {}) {
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings()) {
                LyricsSyncEditor(song, lines, fake.player, onSave, publish, onClose)
            }
        }
        rule.waitForIdle()
    }

    private fun press(key: Key) = rule.onNodeWithTag(SyncTags.EDITOR).performKeyInput { pressKey(key) }

    @Test fun spaceMarksEachLineAtTheHeardPlaceAndArrowsMoveThem() {
        val fake = Fake()
        show(fake)
        fake.position = 1_000; press(Key.Spacebar)
        fake.position = 4_500; press(Key.Enter)
        rule.onNodeWithTag(SyncTags.lineTime(0), useUnmergedTree = true).assertTextEquals("0:01.00")
        rule.onNodeWithTag(SyncTags.lineTime(1), useUnmergedTree = true).assertTextEquals("0:04.50")
        rule.onNodeWithTag(SyncTags.lineTime(2), useUnmergedTree = true).assertTextEquals("–:––.––")
        rule.onNodeWithTag(SyncTags.PROGRESS).assertTextEquals("2 of 3 lines")

        // ← moves the line just marked 0.1 s earlier, Shift + → 0.25 s later.
        press(Key.DirectionLeft)
        rule.onNodeWithTag(SyncTags.lineTime(1), useUnmergedTree = true).assertTextEquals("0:04.40")
        rule.onNodeWithTag(SyncTags.EDITOR).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) } }
        rule.onNodeWithTag(SyncTags.lineTime(1), useUnmergedTree = true).assertTextEquals("0:04.65")
        // ↑ picks the first line; Alt + ← moves every marked line 0.25 s earlier.
        press(Key.DirectionUp); press(Key.DirectionRight)
        rule.onNodeWithTag(SyncTags.lineTime(0), useUnmergedTree = true).assertTextEquals("0:01.10")
        rule.onNodeWithTag(SyncTags.EDITOR).performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionLeft) } }
        rule.onNodeWithTag(SyncTags.lineTime(0), useUnmergedTree = true).assertTextEquals("0:00.85")
        rule.onNodeWithTag(SyncTags.lineTime(1), useUnmergedTree = true).assertTextEquals("0:04.40")
        rule.onNodeWithTag(SyncTags.SHIFTED).assertTextEquals("Shifted −0.25 s")
        // Backspace takes the last mark back.
        press(Key.Backspace)
        rule.onNodeWithTag(SyncTags.lineTime(1), useUnmergedTree = true).assertTextEquals("–:––.––")
    }

    @Test fun clickingAMarkedLinePlaysFromItAndPAndCtrlArrowsDriveThePlayer() {
        val fake = Fake()
        show(fake)
        fake.position = 2_000; press(Key.Spacebar)
        fake.position = 7_000
        rule.onNodeWithTag(SyncTags.line(0)).performClick()
        assertEquals(listOf(2_000L), fake.seeks)
        rule.onNodeWithTag(SyncTags.line(2)).performClick() // not marked yet: picked, no seek
        assertEquals(1, fake.seeks.size)
        press(Key.P)
        assertEquals(1, fake.toggles)
        rule.onNodeWithTag(SyncTags.EDITOR).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionRight) } }
        assertEquals(7_000L, fake.seeks.last())
        press(Key.MoveHome)
        assertEquals(0L, fake.seeks.last())
    }

    @Test fun nothingIsMarkedWhileAnotherSongPlays() {
        val fake = Fake()
        fake.playingId = "another"
        show(fake)
        fake.position = 3_000; press(Key.Spacebar)
        rule.onNodeWithTag(SyncTags.PROGRESS).assertTextEquals("0 of 3 lines")
        press(Key.P)
        assertEquals(0, fake.toggles)
    }

    @Test fun ctrlSSavesTheLrcThenOffersLrclibAndSendsOnlyThroughTheFake() {
        val fake = Fake()
        var saved: String? = null
        val sent = ArrayList<LrclibPayload>()
        show(fake, onSave = { saved = it; true }, publish = { p, onStep ->
            sent += p; onStep(LrclibPublisher.Step.Publishing); LrclibPublisher.Result.Published
        })
        for (t in listOf(1_000L, 4_000L, 8_000L)) { fake.position = t; press(Key.Spacebar) }
        rule.onNodeWithTag(SyncTags.EDITOR).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.S) } }
        rule.waitForIdle()
        assertEquals("[00:01.00]A made-up opening line\n[00:04.00]Then a made-up middle\n[00:08.00]And a made-up ending", saved)
        rule.onNodeWithTag(SyncTags.LRCLIB).assertExists()
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag(SyncTags.LRCLIB_SEND).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.LRCLIB_DONE).assertExists()
        assertEquals(1, sent.size)
        assertEquals(200, sent[0].duration)
        assertEquals("A made-up opening line\nThen a made-up middle\nAnd a made-up ending", sent[0].plainLyrics)
    }

    @Test fun aPartSaveClosesAndAFailedSaveSaysSo() {
        val fake = Fake()
        var closed = false
        var ok = false
        show(fake, onSave = { ok }, publish = { _, _ -> LrclibPublisher.Result.Published }, onClose = { closed = true })
        fake.position = 1_000; press(Key.Spacebar)
        rule.onNodeWithTag(SyncTags.SAVE).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.SAVE_FAILED).assertExists()
        assertFalse(closed)
        ok = true
        rule.onNodeWithTag(SyncTags.SAVE).performClick()
        rule.waitForIdle()
        assertTrue("not every line marked: no LRCLIB offer, the editor closes", closed)
    }

    @Test fun escAsksBeforeMarksAreLost() {
        val fake = Fake()
        var closed = false
        show(fake, onClose = { closed = true })
        press(Key.Escape)
        assertTrue("nothing marked: closes at once", closed)
    }

    @Test fun escWithMarksAsksAndKeepTimingStays() {
        val fake = Fake()
        var closed = false
        show(fake, onClose = { closed = true })
        fake.position = 1_000; press(Key.Spacebar)
        press(Key.Escape)
        rule.onNodeWithTag(SyncTags.KEEP).performClick()
        assertFalse(closed)
        rule.onNodeWithTag(SyncTags.lineTime(0), useUnmergedTree = true).assertTextEquals("0:01.00")
        press(Key.Escape)
        rule.onNodeWithTag(SyncTags.DISCARD).performClick()
        assertTrue(closed)
    }

    @Test fun lrclibFailureKeepsTheLyricsAndSaysWhy() {
        var result: LrclibPublisher.Result = LrclibPublisher.Result.Failed("Made-up refusal")
        val payload = LrclibPayload("Made-up Song", "Made-up Artist", "", 200, "a made-up line", "[00:01.00]a made-up line")
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings()) { LrclibShareContent(payload, justSaved = false, onPublish = { _, _ -> result }, onClose = {}) }
        }
        rule.onNodeWithTag(SyncTags.LRCLIB_SEND).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.LRCLIB_FAILED).assertExists()
        // Try again sends once more.
        result = LrclibPublisher.Result.Published
        rule.onNodeWithText("Try again").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.LRCLIB_DONE).assertExists()
    }

    @Test fun keyboardFocusSurvivesClickingUndoStartOverAndTransport() {
        val fake = Fake()
        show(fake)
        fake.position = 1_000; press(Key.Spacebar)
        rule.onNodeWithTag(SyncTags.UNDO).performClick()
        rule.waitForIdle()
        fake.position = 2_000; press(Key.Spacebar)
        rule.onNodeWithTag(SyncTags.lineTime(0), useUnmergedTree = true).assertTextEquals("0:02.00")
        rule.onNodeWithTag(SyncTags.START_OVER).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.PLAY).performClick()
        rule.waitForIdle()
        fake.position = 3_500; press(Key.Spacebar)
        rule.onNodeWithTag(SyncTags.lineTime(0), useUnmergedTree = true).assertTextEquals("0:03.50")
    }

    @Test fun lrclibCancelWhileSendingReturnsToConfirm() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var lateStep: ((LrclibPublisher.Step) -> Unit)? = null
        val payload = LrclibPayload("Made-up Song", "Made-up Artist", "", 200, "a made-up line", "[00:01.00]a made-up line")
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings()) {
                LrclibShareContent(
                    payload, justSaved = false,
                    onPublish = { _, onStep ->
                        lateStep = onStep
                        onStep(LrclibPublisher.Step.Solving(1))
                        gate.await()
                        LrclibPublisher.Result.Published
                    },
                    onClose = {},
                )
            }
        }
        rule.onNodeWithTag(SyncTags.LRCLIB_SEND).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.LRCLIB_STEP).assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        // A late progress callback from the cancelled worker cannot put Sending back.
        lateStep?.invoke(LrclibPublisher.Step.Solving(25_000))
        rule.waitForIdle()
        rule.onNodeWithTag(SyncTags.LRCLIB_SEND).assertExists()
    }
}
