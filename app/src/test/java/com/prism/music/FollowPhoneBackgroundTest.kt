package com.prism.music

import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** I272 (#797): the player background "Follow the phone" is Black in dark mode, White in light mode, and a Look holds it. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class FollowPhoneBackgroundTest {
    private val context get() = org.robolectric.RuntimeEnvironment.getApplication()
    private fun repo() = SettingsRepository(context, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    @Test
    fun darkResolvesToBlackAndLightToWhite() {
        assertEquals(PlayerBackground.BLACK, PlayerBackground.FOLLOW_PHONE.resolve(phoneDark = true))
        assertEquals(PlayerBackground.WHITE, PlayerBackground.FOLLOW_PHONE.resolve(phoneDark = false))
    }

    /** The ink is dark exactly when the resolved background is White (the player's `inkLight` test). */
    @Test
    fun inkMatchesTheResolvedBackground() {
        fun darkInk(dark: Boolean) = PlayerBackground.FOLLOW_PHONE.resolve(dark) == PlayerBackground.WHITE
        assertEquals(false, darkInk(true))
        assertEquals(true, darkInk(false))
    }

    @Test
    fun everyOtherPickDrawsAsItself() {
        for (bg in PlayerBackground.entries) if (bg != PlayerBackground.FOLLOW_PHONE) {
            assertEquals(bg, bg.resolve(true))
            assertEquals(bg, bg.resolve(false))
        }
    }

    @Test
    fun aLookHoldingItRoundTrips(): Unit = runBlocking {
        val r = repo()
        val look = Look(id = "", name = "Phone", values = mapOf("player_background" to "s:FOLLOW_PHONE"))
        // Share code and the check every shared Look gets keep the name.
        val code = LookCode.encode(look)
        val decoded = LookCode.decode(code, r.lookKinds)!!
        assertEquals("s:FOLLOW_PHONE", decoded.values["player_background"])
        assertEquals(look.values, LookCode.sanitized(look, r.lookKinds).values)
        // Applying it stores it, and reading it back gives it.
        r.applyLook(look.values)
        val now = withTimeout(5_000) { r.flow.first { it.player.background == PlayerBackground.FOLLOW_PHONE } }
        assertEquals(PlayerBackground.FOLLOW_PHONE, now.player.background)
        r.applyLook(emptyMap())
    }
}
