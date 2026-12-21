package com.prism.music

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.SettingsIndex
import com.prism.music.ui.screens.settings.FLOATING_LYRICS_ALLOW
import com.prism.music.ui.screens.settings.FLOATING_LYRICS_ASK
import com.prism.music.ui.screens.settings.FLOATING_LYRICS_NOT_NOW
import com.prism.music.ui.screens.settings.FLOATING_LYRICS_TURN_ON
import com.prism.music.ui.screens.settings.FloatingLyricsRow
import com.prism.music.ui.screens.settings.SettingsPageId
import com.prism.music.ui.screens.settings.SettingsTags
import com.prism.music.ui.screens.settings.floatingLyricsEntry
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/**
 * L2's row (1.8.9.5, D2): turning floating lyrics on explains first and only then asks for "Display over other apps";
 * refused, it stays off and says why; off goes at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class FloatingLyricsRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var on by mutableStateOf(false)
    private val asked = mutableListOf<Boolean>()

    private fun show() {
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK), artworkColor = null) {
                Box(Modifier.width(360.dp)) { FloatingLyricsRow(on, changed = on) { asked += it; on = it } }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(text: String) = compose.onNodeWithText(text).performClick().also { compose.waitForIdle() }
    /** A tap inside the sheet, by its click action (the sheet's own window sits apart from the test's touches). */
    private fun press(tag: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitForIdle()
    }
    private fun asking() = compose.onAllNodes(hasTestTag(FLOATING_LYRICS_ASK)).fetchSemanticsNodes().isNotEmpty()
    private fun permissionPageOpened(): Boolean {
        var found = false
        while (true) {
            val next = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity ?: break
            if (next.action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION) found = true
        }
        return found
    }

    /** As if the listener went to Android's page and came back. */
    private fun backFromAndroid() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    @Test fun turningItOnExplainsFirstAndAsksNothingYet() {
        ShadowSettings.setCanDrawOverlays(false)
        show()
        tap(app(R.string.floating_lyrics))
        assertTrue("the explanation comes first", asking())
        compose.onNodeWithText(app(R.string.floating_lyrics_ask)).assertExists()
        assertTrue("nothing is asked of Android yet", !permissionPageOpened())
        assertTrue("and the setting isn't on", asked.isEmpty())
        press(FLOATING_LYRICS_NOT_NOW)
        assertTrue(!asking())
        assertTrue("Not now leaves it off", asked.isEmpty())
    }

    @Test fun refusedItStaysOffAndSaysWhy() {
        ShadowSettings.setCanDrawOverlays(false)
        show()
        tap(app(R.string.floating_lyrics))
        press(FLOATING_LYRICS_ALLOW)
        assertTrue("then Android's page is opened", permissionPageOpened())
        backFromAndroid()
        assertTrue("refused: still off", asked.isEmpty())
        assertEquals("said on the row and in the sheet", 2, compose.onAllNodes(androidx.compose.ui.test.hasText(app(R.string.floating_lyrics_refused))).fetchSemanticsNodes().size)

        // Allowed some other way meanwhile (App info): back in Prism, the sheet offers Turn on.
        ShadowSettings.setCanDrawOverlays(true)
        backFromAndroid()
        assertTrue("allowed elsewhere doesn't turn it on by itself", asked.isEmpty())
        compose.onNodeWithTag(FLOATING_LYRICS_ALLOW).assertDoesNotExist()
        press(FLOATING_LYRICS_TURN_ON)
        assertEquals(listOf(true), asked)
        assertTrue(!asking())
    }

    @Test fun allowedOnAndroidsPageItTurnsOnAsTheListenerComesBack() {
        ShadowSettings.setCanDrawOverlays(false)
        show()
        tap(app(R.string.floating_lyrics))
        press(FLOATING_LYRICS_ALLOW)
        ShadowSettings.setCanDrawOverlays(true)
        backFromAndroid()
        assertEquals(listOf(true), asked)
    }

    @Test fun alreadyAllowedTurnOnIsAllItTakes() {
        ShadowSettings.setCanDrawOverlays(true)
        show()
        tap(app(R.string.floating_lyrics))
        assertTrue(asking())
        press(FLOATING_LYRICS_TURN_ON)
        assertEquals(listOf(true), asked)
        assertTrue("nothing to ask of Android", !permissionPageOpened())
    }

    @Test fun offGoesAtOnceWithNoQuestions() {
        ShadowSettings.setCanDrawOverlays(true)
        on = true
        show()
        tap(app(R.string.floating_lyrics))
        assertEquals(listOf(false), asked)
        assertTrue(!asking())
    }

    @Test fun onWithThePermissionTakenAwayTheRowSaysSo() {
        ShadowSettings.setCanDrawOverlays(false)
        on = true
        show()
        val row = compose.onAllNodes(hasTestTag(SettingsTags.ROW_SWITCH)).fetchSemanticsNodes().single()
        assertEquals(app(R.string.floating_lyrics_needs_permission), row.config[com.prism.music.ui.screens.settings.SettingsRowValue])
    }

    @Test fun itsSearchLineOpensLyricsAndSing() {
        val e = floatingLyricsEntry("Style")
        assertEquals(SettingsPageId.LYRICS_SING, e.page)
        assertEquals(app(R.string.floating_lyrics), e.title)
        assertTrue(e.keywords.contains("over other apps"))
        assertEquals("once, on Lyrics & Sing", 1, SettingsIndex.entries.count { it.title == e.title && it.page == SettingsPageId.LYRICS_SING })
    }

    private fun app(id: Int) = RuntimeEnvironment.getApplication().getString(id)
}
