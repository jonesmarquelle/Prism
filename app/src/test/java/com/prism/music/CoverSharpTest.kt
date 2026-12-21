package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.player.sharpBlurKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** I302 (1.9.0, #815): the Blurred cover background drawn sharp; off by default, stored apart from the Looks, read back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CoverSharpTest {
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun fresh() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    private fun read(cond: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { repo.stored.first(cond) } }

    @Test fun offByDefaultSoTheCoverStaysBlurred() {
        assertFalse(AppSettings().player.coverSharp)
        assertFalse(read { true }.player.coverSharp)
    }

    @Test fun storedAndReadBackBothWays() {
        repo.setPlayerCoverSharp(true)
        assertTrue(read { it.player.coverSharp }.player.coverSharp)
        repo.setPlayerCoverSharp(false)
        assertFalse(read { !it.player.coverSharp }.player.coverSharp)
        // How soft the blurred one is stays as it was.
        assertEquals(1f, read { true }.player.blur, 0f)
    }

    @Test fun isStoredAndKeptOutOfLooks() {
        assertTrue("player_cover_sharp" in repo.allKeyNames)
        assertTrue("player_cover_sharp" in repo.notLookNames)
        assertFalse("player_cover_sharp" in repo.lookKinds)
    }

    @Test fun theSharpCoverHasItsOwnPictureNextToTheBlurredOnes() {
        val url = "https://example.com/cover.jpg"
        assertEquals(url, sharpBlurKey(url, 10, false))
        assertEquals("$url@14", sharpBlurKey(url, 14, false))
        // One sharp picture whatever the softness is.
        assertEquals(sharpBlurKey(url, 10, true), sharpBlurKey(url, 14, true))
        assertNotEquals(sharpBlurKey(url, 10, false), sharpBlurKey(url, 10, true))
    }
}
