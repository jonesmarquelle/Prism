package com.prism.music

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.prism.music.ui.components.CountsAsOpenWindow
import com.prism.music.ui.components.OpenWindows
import com.prism.music.ui.components.PrismSheet
import com.prism.music.ui.screens.KeyboardShowsResults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9 A16 check: Search → ⋯ on a song → Add to playlist → "New playlist": tapping the name box closed the dialog and the
 * typed letters landed in the Search box. The sheet's window gives way to the dialog's, and the keyboard goes down and up
 * with window focus on the screen for a moment; Search read that as "keyboard put away", showed the results in place of
 * the typed list, and the row holding the menu (and its dialog) went with it.
 *
 * (A text box inside a dialog window never lets Robolectric's Compose rule go idle, with or without these changes, so the
 * dialog here is a window of the same kind, counted the way NewPlaylistDialog counts itself, with no box in it.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class SearchNewPlaylistFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theDialogStaysWhenTheKeyboardMovesToItsWindow() {
        var imeUp by mutableStateOf(true)
        var windowFocused by mutableStateOf(true)
        var focused by mutableStateOf(true)
        var dismissed = 0
        compose.setContent {
            MaterialTheme {
                // Search's wiring: the typed list is shown while the field has focus, and a row in it holds the menu state.
                KeyboardShowsResults(focused, imeUp, windowFocused) { focused = false }
                if (focused) {
                    var creating by remember { mutableStateOf(true) }
                    Column(Modifier.testTag("typedList")) {
                        Text("a result")
                        if (creating) {
                            CountsAsOpenWindow()
                            AlertDialog(onDismissRequest = { dismissed++; creating = false }, confirmButton = {}, text = { Text("New playlist") })
                        }
                    }
                } else Text("the results", Modifier.testTag("results"))
            }
        }
        compose.waitForIdle()
        // The sheet's window had the focus, the keyboard still up; the dialog replaces it, and the screen's window has the
        // focus for a moment with the keyboard up. A tap on the name box: the keyboard goes down (it is hidden for the
        // dialog's window) before the dialog's window has the focus, then comes up again for it.
        compose.runOnIdle { windowFocused = false }
        compose.runOnIdle { windowFocused = true }
        compose.runOnIdle { imeUp = false }
        compose.runOnIdle { windowFocused = false }
        compose.runOnIdle { imeUp = true }
        compose.waitForIdle()
        assertTrue("the typed list was swapped for the results", focused)
        compose.onNodeWithTag("typedList").assertIsDisplayed()
        compose.onNode(isDialog()).assertIsDisplayed()
        assertEquals("the dialog was dismissed", 0, dismissed)
    }

    @Test fun aSheetCountsAsAnOpenWindowWhileItIsUp() {
        var up by mutableStateOf(true)
        compose.setContent { MaterialTheme { if (up) PrismSheet(onDismiss = { up = false }) { Text("sheet") } } }
        compose.waitForIdle()
        assertEquals(1, OpenWindows.count)
        compose.runOnIdle { up = false }
        compose.waitForIdle()
        assertEquals(0, OpenWindows.count)
    }
}
