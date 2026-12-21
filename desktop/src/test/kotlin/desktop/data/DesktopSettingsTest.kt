package desktop.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsStyle
import com.prism.music.data.prefs.NewInstall
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import desktop.signin.FakeSignIn
import desktop.signin.Protector
import desktop.signin.SignInStore
import desktop.test.TestSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The phone's own settings model (Settings.kt) on the desktop, in the phone's DataStore file. */
class DesktopSettingsTest {
    /** Waits for everything asked of [repo] so far to be in its file (writes run in order; editNow waits its turn). */
    private fun SettingsRepository.landed() = runBlocking { editNow { } }

    /** Waits until [repo]'s settings read [ok]. */
    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean) = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    /**
     * The settings file of [dataDir] copied into a new data folder: opened there, it is read from disk (a store already
     * open in this process keeps its values in memory, so reading the same folder again would prove nothing).
     */
    private fun copiedFrom(dataDir: File): File {
        val to = TestSettings.newDir()
        DesktopSettings.file(dataDir).copyTo(DesktopSettings.file(to))
        return to
    }

    /** What is in a settings file, by key name, read with DataStore itself (from a copy, never the open file). */
    private fun storedIn(dataDir: File): Map<String, Any> {
        val copy = File(TestSettings.newDir(), "read.preferences_pb")
        DesktopSettings.file(dataDir).copyTo(copy)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val p: Preferences = runBlocking { PreferenceDataStoreFactory.create(scope = scope) { copy }.data.first() }
            return p.asMap().mapKeys { it.key.name }
        } finally {
            scope.cancel()
        }
    }

    @Test fun settingsChangedInSeveralGroupsComeBackFromTheFile() {
        val dir = TestSettings.newDir()
        val repo = DesktopSettings.open(dir)
        repo.setThemeMode(ThemeMode.DARK)          // the look
        repo.setLyricsStyle(LyricsStyle.entries.last()) // the lyrics' look
        repo.setAutoplay(false)                    // playback
        repo.setRadioSongsOnly(false)              // radios
        repo.setCrossfadeMark(true)                // the Mix's mark in the queue
        repo.landed()

        val again = DesktopSettings.open(copiedFrom(dir)).current
        assertEquals(ThemeMode.DARK, again.themeMode)
        assertEquals(LyricsStyle.entries.last(), again.lyricsStyle)
        assertFalse(again.autoplay)
        assertFalse(again.radioSongsOnly)
        assertEquals(repo.readsBack { it.themeMode == ThemeMode.DARK && !it.radioSongsOnly && !it.autoplay }, again)
    }

    @Test fun keysAreStoredUnderThePhonesNames() {
        val dir = TestSettings.newDir()
        val repo = DesktopSettings.open(dir)
        // The phone's key names, as its K object holds them (its Look list and its not-a-Look list).
        for (name in listOf("theme_mode", "lyrics_style", "crossfade_mark", "canvas_brightness")) assertTrue(name, name in repo.lookKinds)
        for (name in listOf("autoplay", "radio_songs_only", "cookie", "audio_quality")) assertTrue(name, name in repo.notLookNames)

        repo.setThemeMode(ThemeMode.LIGHT)
        repo.setLyricsStyle(LyricsStyle.entries.first())
        repo.setAutoplay(false)
        repo.landed()
        val stored = storedIn(dir)
        assertEquals("LIGHT", stored["theme_mode"])
        assertEquals(LyricsStyle.entries.first().name, stored["lyrics_style"])
        assertEquals(false, stored["autoplay"])
        assertEquals("the file is at the phone's path and name", "prism_settings.preferences_pb", DesktopSettings.file(dir).name)
    }

    @Test fun aFreshDesktopHasThePhonesDefaults() {
        val repo = TestSettings.fresh()
        val d = AppSettings()
        assertEquals(d, repo.stored.value)
        assertEquals(d.behavior, repo.current.behavior)
        assertEquals(d.lyrics, repo.current.lyrics)
        assertEquals(d.player, repo.current.player)
        assertEquals(d.mix, repo.current.mix)
        assertEquals(d.sound, repo.current.sound)
        assertEquals(d.themeMode, repo.current.themeMode)
        // Nothing is written for a fresh start: no file until something changes.
        assertFalse(DesktopSettings.file(TestSettings.newDir()).exists())
    }

    @Test fun aLookFromThePhoneKeepsWhatTheDesktopCannotUseYet() {
        val repo = TestSettings.fresh()
        // A Look as a phone shares it: made-up values, one of them Canvas's (no Canvas on the desktop yet).
        val code = LookCode.encode(
            Look(
                id = "", name = "Made-up Look",
                values = mapOf(
                    "theme_mode" to "s:DARK",
                    "lyrics_style" to "s:${LyricsStyle.entries.last().name}",
                    "canvas_brightness" to "f:0.42",
                    "crossfade_mark" to "b:1",
                ),
            ),
        )
        val look = LookCode.decode(code, repo.lookKinds) ?: error("the Look code did not read back")
        assertEquals("f:0.42", look.values["canvas_brightness"])

        runBlocking { repo.applyLook(look.values) }
        repo.readsBack { it.themeMode == ThemeMode.DARK }
        assertEquals(LyricsStyle.entries.last(), repo.current.lyricsStyle)

        // Exported again: the Canvas value is still there, as it came.
        val out = runBlocking { withTimeout(5_000) { repo.lookValues.first { it["theme_mode"] == "s:DARK" } } }
        assertEquals("f:0.42", out["canvas_brightness"])
        assertEquals("b:1", out["crossfade_mark"])
        val back = LookCode.decode(LookCode.encode(Look(id = "", name = "Again", values = out)), repo.lookKinds)!!
        assertEquals("f:0.42", back.values["canvas_brightness"])
        assertEquals("s:DARK", back.values["theme_mode"])
    }

    @Test fun theSignInIsNeverInTheSettingsFileAndStillSignsInAfterARestart() {
        val signInDir = TestSettings.newDir()
        val dir = TestSettings.newDir()
        val repo = DesktopSettings.open(dir)
        val store = SignInStore(repo, signInDir, FakeProtector)
        assertTrue(store.signInFrom(FakeSignIn.plain) is desktop.signin.SignInResult.Done)
        assertEquals(FakeSignIn.COOKIE, repo.current.cookie)
        assertTrue(repo.current.isLoggedIn)
        repo.setThemeMode(ThemeMode.DARK)
        repo.landed()

        val bytes = DesktopSettings.file(dir).readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        for (secret in listOf("SAPISID", "test-sapisid", "test-3p", "test-sid", "CgtUZXN0VmlzaXRvcg", "1234567890||", "listener@example.com", "Test Listener")) {
            assertFalse("\"$secret\" is in the settings file", text.contains(secret))
        }
        assertFalse(String(bytes, Charsets.UTF_16LE).contains("SAPISID"))
        val stored = storedIn(dir)
        assertEquals("DARK", stored["theme_mode"])
        assertTrue("no sign-in key in the file: ${stored.keys}", stored.keys.none { it in androidx.datastore.preferences.SecretKeys.NAMES })

        // A restart: the settings come from the file (nothing signed in there), the sign-in from sign-in.bin.
        val restarted = DesktopSettings.open(copiedFrom(dir))
        assertEquals("", restarted.current.cookie)
        assertEquals(ThemeMode.DARK, restarted.current.themeMode)
        assertTrue(SignInStore(restarted, signInDir, FakeProtector).load())
        assertEquals(FakeSignIn.COOKIE, restarted.current.cookie)
        assertEquals(1, restarted.current.authUser)
        assertTrue(restarted.current.isLoggedIn)
    }

    @Test fun signingOutTakesTheSignInOutOfTheSettings() {
        val repo = TestSettings.fresh()
        val store = SignInStore(repo, TestSettings.newDir(), FakeProtector)
        store.signInFrom(FakeSignIn.plain)
        assertTrue(repo.current.isLoggedIn)
        assertTrue(store.signOut())
        assertEquals("", repo.current.cookie)
        assertEquals("", repo.current.dataSyncId)
        assertEquals(0, repo.current.authUser)
    }

    @Test fun firstRunAppliesNewInstallDefaultsOnceAndKeepsStoredValuesWhenAlreadyOnboarded() {
        val freshDir = TestSettings.newDir()
        val fresh = DesktopSettings.open(freshDir)
        assertFalse(fresh.current.onboarded)
        assertFalse(fresh.current.behavior.canvas.useVideos)
        assertFalse(fresh.current.behavior.newInstallLook)

        desktop.app.applyFirstRunDefaults(fresh)
        fresh.landed()

        val afterFirstRun = DesktopSettings.open(copiedFrom(freshDir))
        assertTrue(afterFirstRun.current.onboarded)
        assertTrue(afterFirstRun.current.behavior.canvas.useVideos)
        assertTrue(afterFirstRun.current.behavior.newInstallLook)
        val stored = storedIn(freshDir)
        for (name in NewInstall.on + NewInstall.motion) {
            assertEquals("new-install key $name should be true", true, stored[name])
        }
        // The desktop's own (owner 2026-12-14): Previous shows on the player bar, and is how the desktop comes.
        assertTrue("Previous on the player bar", afterFirstRun.current.miniPrevButton)
        assertTrue(desktop.app.DesktopDefaults.comes(afterFirstRun.current).miniPrevButton)

        // An already-onboarded folder keeps its stored values (even when turned off by the listener).
        val onboardedDir = TestSettings.newDir()
        val existing = DesktopSettings.open(onboardedDir)
        existing.setOnboarded(true)
        existing.setCanvasUseVideos(false)
        existing.setPauseFade(false)
        existing.setMiniPrevButton(false)
        existing.landed()

        val reopened = DesktopSettings.open(copiedFrom(onboardedDir))
        assertTrue(reopened.current.onboarded)
        assertFalse(reopened.current.behavior.canvas.useVideos)
        assertFalse(reopened.current.sound.pauseFade)
        desktop.app.applyFirstRunDefaults(reopened)
        reopened.landed()
        assertFalse(reopened.current.behavior.canvas.useVideos)
        assertFalse(reopened.current.sound.pauseFade)
        assertFalse("Previous turned off stays off", reopened.current.miniPrevButton)
    }

    /** Reset look puts the desktop's own default back with the phone's (Previous on the player bar). */
    @Test fun resetLookKeepsTheDesktopsPreviousButton() {
        val dir = TestSettings.newDir()
        val s = DesktopSettings.open(dir)
        desktop.app.applyFirstRunDefaults(s)
        s.setMiniPrevButton(false)
        s.landed()
        assertFalse(s.current.miniPrevButton)
        runBlocking { desktop.ui.theme.DesktopLooks(s).reset() }
        s.landed()
        assertTrue("Reset look", s.current.miniPrevButton)
        s.setMiniPrevButton(false)
        s.landed()
        runBlocking { desktop.ui.settings.resetKeys(s, listOf("mini_play_button")) }
        s.landed()
        assertFalse("a reset of other keys leaves it", s.current.miniPrevButton)
        runBlocking { desktop.ui.settings.resetKeys(s, listOf(desktop.app.DesktopDefaults.PREVIOUS)) }
        s.landed()
        assertTrue("Reset this page", s.current.miniPrevButton)
    }

    /** Not Windows' protection: these tests check the settings file, not the sealing (SignInStoreTest does that). */
    private object FakeProtector : Protector {
        override fun protect(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun unprotect(sealed: ByteArray): ByteArray = sealed.reversedArray()
    }
}
