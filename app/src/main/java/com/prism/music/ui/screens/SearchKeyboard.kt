package com.prism.music.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.prism.music.ui.components.OpenWindows

/**
 * Search's typed list and the keyboard: the keyboard put away (Back, its own button) means "show me the results", so
 * the suggestions give way to them. Only once the keyboard has been up, so a hardware keyboard keeps the suggestions.
 */
internal object SearchKeyboard {
    /** What's known after a change: whether the keyboard has been up, and whether to show the results now. */
    data class Step(val imeWasUp: Boolean, val showResults: Boolean)

    fun step(focused: Boolean, imeUp: Boolean, imeWasUp: Boolean, windowFocused: Boolean): Step = when {
        !focused -> Step(imeWasUp = false, showResults = false)
        imeUp -> Step(imeWasUp = true, showResults = false)
        // #395: a window of its own (a result's menu, a sheet) took the focus and with it the keyboard. That isn't
        // "show me the results", and the keyboard's having been up is forgotten, so the window's focus coming back
        // before the keyboard does isn't either.
        !windowFocused -> Step(imeWasUp = false, showResults = false)
        imeWasUp -> Step(imeWasUp = false, showResults = true)
        else -> Step(imeWasUp = false, showResults = false)
    }
}

/**
 * The keyboard's part in Search's typed list, run as the field and the keyboard change: calls [showResults] when the
 * keyboard was put away. A sheet or dialog of its own up over the list (a result's menu, "Add to playlist", its "New
 * playlist" box) takes the window's focus and the keyboard with it, and hands both on again as the one gives way to the
 * next, which looked like "keyboard put away": the list was swapped for the results, the menu went with its row, and the
 * name box closed on the first tap (1.8.9, A16). While one is up, nothing is read from the keyboard.
 */
@Composable
internal fun KeyboardShowsResults(focused: Boolean, imeUp: Boolean, windowFocused: Boolean, showResults: () -> Unit) {
    var imeWasUp by remember { mutableStateOf(false) }
    val overlayUp = OpenWindows.count > 0
    LaunchedEffect(imeUp, focused, windowFocused, overlayUp) {
        val step = SearchKeyboard.step(focused, imeUp, imeWasUp, windowFocused && !overlayUp)
        imeWasUp = step.imeWasUp
        if (step.showResults) showResults()
    }
}
