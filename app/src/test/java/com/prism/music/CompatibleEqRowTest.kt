package com.prism.music

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.prism.music.ui.screens.CompatibleEqRow
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * I103 (1.8.9.5): the Equalizer screen's "Compatible equalizer" switch. Off on a fresh install, turned on only by the
 * listener's tap (stored as `eq_compatible`), with its ⓘ saying when to try it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-mdpi", application = android.app.Application::class)
class CompatibleEqRowTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val made = lazy { AppContainer(app) }
    private val container by made

    @Before fun ready() {
        runBlocking { container.settings.editNow { it.clear(); it[booleanPreferencesKey("onboarded")] = true } }
        val until = System.currentTimeMillis() + 5_000
        while (!container.settings.stored.value.onboarded && System.currentTimeMillis() < until) Thread.sleep(10)
    }

    @After fun clear() {
        runCatching { runBlocking { container.settings.editNow { it.clear() } } }
        made.closeAfterTest()
    }

    @Test fun offUntilTheListenerTurnsItOn() {
        compose.setContent {
            val s by container.settings.stored.collectAsState()
            CompositionLocalProvider(LocalContainer provides container) {
                PrismTheme(s, artworkColor = null) {
                    CompositionLocalProvider(LocalAppSettings provides s) {
                        Column { CompatibleEqRow(s.sound.eqCompatible) { container.settings.setEqCompatible(it) } }
                    }
                }
            }
        }
        compose.waitForIdle()
        val title = tr(R.string.compatible_equalizer)
        compose.onNodeWithText(title).assertIsOff()
        assertEquals(false, container.settings.stored.value.sound.eqCompatible)
        compose.onNodeWithText(title).performClick()
        val until = System.currentTimeMillis() + 5_000
        while (!container.settings.stored.value.sound.eqCompatible && System.currentTimeMillis() < until) Thread.sleep(10)
        compose.waitForIdle()
        assertTrue(container.settings.stored.value.sound.eqCompatible)
        compose.onNodeWithText(title).assertIsOn()
        // Its ⓘ says when to try it.
        assertTrue(tr(R.string.compatible_equalizer_info).contains("no sound"))
        assertTrue(compose.onAllNodes(hasText(title)).fetchSemanticsNodes().size == 1)
    }
}
