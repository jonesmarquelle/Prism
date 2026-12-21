package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.SearchScreen
import com.prism.music.ui.screens.SearchTabRetap
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #648 (1.8.9): tapping the Search tab a second time while already on Search focuses the search box and opens the
 * keyboard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp", application = PrismApp::class)
class SearchRetapKeyboardTest {
    @get:Rule val compose = createComposeRule()

    @Before fun reset() = SearchTabRetap.reset()
    @After fun tearDown() = SearchTabRetap.reset()

    @Test fun secondTapOnSearchOpensKeyboard() {
        val app = RuntimeEnvironment.getApplication() as PrismApp
        var shown = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() { shown++ }
            override fun hide() {}
        }
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                val nav = rememberNavController()
                CompositionLocalProvider(
                    LocalContainer provides app.container,
                    LocalNavigator provides remember(nav) { Navigator(nav, {}) },
                    LocalSoftwareKeyboardController provides keyboard,
                ) {
                    SearchScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitForIdle()
        assertEquals("keyboard should not open on initial render when searchKeyboard is off", 0, shown)

        SearchTabRetap.trigger()
        compose.waitForIdle()
        assertEquals("second tap on Search should open the keyboard", 1, shown)
    }
}
