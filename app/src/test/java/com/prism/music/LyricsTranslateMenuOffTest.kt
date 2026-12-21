package com.prism.music

import android.app.Application
import com.prism.music.ui.player.translateMenuItems
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9 (I126): when automatic lyrics translation is on and keeps failing, the player and Immersive
 * menus offer both "Try again" and turning translation off so the listener is never stuck retrying.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsTranslateMenuOffTest {
    private var prevResources: android.content.res.Resources? = null

    @Before fun setUp() {
        prevResources = Strings.resources
        Strings.resources = RuntimeEnvironment.getApplication().resources
    }

    @After fun tearDown() {
        Strings.resources = prevResources
    }

    @Test fun failedTranslationOffersBothRetryAndTurnOff() {
        var retried = 0
        var lastSet: Boolean? = null
        val items = translateMenuItems(
            translating = true,
            translateFailed = true,
            translateInto = "Spanish",
            onRetry = { retried++ },
            onSetTranslate = { lastSet = it },
        )

        assertEquals("Failed state should show both retry and turn-off rows", 2, items.size)
        assertEquals("Try again", items[0].value)
        assertEquals("Turn off translation", items[1].label)
        assertEquals("Off", items[1].value)

        // First row retries without changing the setting.
        items[0].onClick()
        assertEquals(1, retried)
        assertEquals(null, lastSet)

        // Second row turns translation off.
        items[1].onClick()
        assertEquals(false, lastSet)
    }

    @Test fun healthyOrOffTranslationShowsSingleToggleRow() {
        var lastSet: Boolean? = null
        val onItems = translateMenuItems(
            translating = true,
            translateFailed = false,
            translateInto = "Spanish",
            onRetry = {},
            onSetTranslate = { lastSet = it },
        )
        assertEquals(1, onItems.size)
        assertTrue(onItems[0].active)
        onItems[0].onClick()
        assertEquals(false, lastSet)

        val offItems = translateMenuItems(
            translating = false,
            translateFailed = true,
            translateInto = "Spanish",
            onRetry = {},
            onSetTranslate = { lastSet = it },
        )
        assertEquals(1, offItems.size)
        assertFalse(offItems[0].active)
        offItems[0].onClick()
        assertEquals(true, lastSet)
    }
}
