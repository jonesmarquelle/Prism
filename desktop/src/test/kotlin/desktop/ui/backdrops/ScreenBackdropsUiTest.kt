package desktop.ui.backdrops

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.theme.Backdrop
import com.prism.music.ui.theme.BackdropScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.contrastRatio
import com.prism.music.ui.theme.nowPlayingFadeMs
import desktop.player.PlayerState
import desktop.test.TestSettings
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.settings.PageContext
import desktop.ui.settings.SettingsActions
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsScreen
import desktop.ui.settings.SettingsScreenTags
import desktop.ui.settings.pages.BackdropWrites
import desktop.ui.settings.pages.ScreenBackgrounds
import desktop.ui.settings.pages.ScreenBackgroundsTags
import desktop.ui.settings.pages.saveBackdropPhoto
import desktop.ui.shared.DesktopScreenBackdrop
import desktop.ui.shared.PageBackgroundTags
import desktop.ui.shared.SharedDrawing
import desktop.ui.shared.backdropScreenOf
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files

/**
 * Screen backgrounds on the desktop: which page draws which background (the phone's screens), the solid color's ink,
 * Performance mode, and the editor on Theme & colors writing the phone's four keys.
 */
class ScreenBackdropsUiTest {
    @get:Rule val rule = createComposeRule()

    private val dark = AppSettings().copy(themeMode = ThemeMode.DARK)

    private fun everywhere(style: String) = BackdropScreen.entries.associate { it.name to style }

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { stored.first(ok) } }

    // ------------------------------------------------------------------ Which page draws what

    @Test
    fun eachPageIsOneOfThePhonesScreens() {
        assertEquals(BackdropScreen.HOME, backdropScreenOf(Route.Home))
        assertEquals(BackdropScreen.SEARCH, backdropScreenOf(Route.Search("q")))
        assertEquals(BackdropScreen.SEARCH, backdropScreenOf(Route.Explore))
        assertEquals(BackdropScreen.LIBRARY, backdropScreenOf(Route.Library))
        assertEquals(BackdropScreen.REPLAY, backdropScreenOf(Route.Replay))
        assertEquals(BackdropScreen.SETTINGS, backdropScreenOf(Route.Settings()))
        assertEquals(BackdropScreen.SETTINGS, backdropScreenOf(Route.About))
        // Album, artist and playlist pages draw their own page colors, as on the phone.
        assertNull(backdropScreenOf(Route.Album("a1")))
    }

    @Test
    fun theShellDrawsEachPagesOwnBackground() {
        val settings = dark.copy(backdrops = mapOf(BackdropScreen.HOME.name to "AURORA", BackdropScreen.LIBRARY.name to "WAVES"))
        val navigator = DesktopNavigator(Route.Home)
        rule.setContent {
            PrismDesktopTheme(settings = settings, systemDark = true) {
                PrismDesktopShell(player = FakePlayer.withDemoQueue(), searchSource = desktop.ui.state.SearchSource { desktop.ui.state.SearchSections() }, navigator = navigator, darkTheme = true)
            }
        }
        rule.onNodeWithTag(PageBackgroundTags.of(BackdropScreen.HOME, Backdrop.AURORA)).assertExists()
        rule.runOnIdle { navigator.navigate(Route.Library) }
        rule.onNodeWithTag(PageBackgroundTags.of(BackdropScreen.LIBRARY, Backdrop.WAVES)).assertExists()
        rule.onNodeWithTag(PageBackgroundTags.of(BackdropScreen.HOME, Backdrop.AURORA)).assertDoesNotExist()
        rule.runOnIdle { navigator.navigate(Route.Album("a1")) }
        rule.onNodeWithTag(PageBackgroundTags.of(BackdropScreen.LIBRARY, Backdrop.WAVES)).assertDoesNotExist()
    }

    private fun showBackdrop(settings: AppSettings, screen: BackdropScreen = BackdropScreen.HOME, inside: @androidx.compose.runtime.Composable () -> Unit = {}) {
        rule.setContent {
            PrismDesktopTheme(settings = settings, systemDark = settings.themeMode == ThemeMode.DARK) {
                SharedDrawing(PlayerState(), { 0L }, {}) { DesktopScreenBackdrop(screen) { inside() } }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun ambientIsTheFrostFromWhatsPlayingAndGlassCopiesIt() {
        var frosted = false
        var haze: Any? = null
        showBackdrop(dark) {
            frosted = com.prism.music.ui.components.LocalFrosted.current
            haze = com.prism.music.ui.theme.LocalHazeState.current
        }
        rule.onNodeWithTag(PageBackgroundTags.ambient(BackdropScreen.HOME)).assertExists()
        assertEquals("the page's panels go see-through over it", true, frosted)
        assertTrue("the sidebar's and bar's glass has the frost to copy", haze != null)
    }

    @Test
    fun ambientWithFrostedPagesOffOrPureBlackKeepsTheWindowsOwnLight() {
        var settings by mutableStateOf(dark)
        var frosted = true
        var haze: Any? = "unset"
        rule.setContent {
            PrismDesktopTheme(settings = settings, systemDark = true) {
                SharedDrawing(PlayerState(), { 0L }, {}) {
                    DesktopScreenBackdrop(BackdropScreen.HOME) {
                        frosted = com.prism.music.ui.components.LocalFrosted.current
                        haze = com.prism.music.ui.theme.LocalHazeState.current
                    }
                }
            }
        }
        for (s in listOf(dark.copy(frostedPages = false), dark.copy(pureBlack = true), dark.copy(performanceMode = true).effective())) {
            settings = s
            rule.waitForIdle()
            rule.onNodeWithTag(PageBackgroundTags.ambient(BackdropScreen.HOME)).assertDoesNotExist()
            assertEquals("the page's panels stay as they are", false, frosted)
            assertEquals("and the bars stay solid", null, haze)
        }
    }

    @Test
    fun withGlassOffABackgroundIsntCopied() {
        var haze: Any? = "unset"
        showBackdrop(dark.copy(frostedGlass = false, liquidGlass = false, backdrops = mapOf(BackdropScreen.HOME.name to "OCEAN"))) {
            haze = com.prism.music.ui.theme.LocalHazeState.current
        }
        assertEquals(null, haze)
    }

    @Test
    fun overAPickedBackgroundThePanelsGoSeeThrough() {
        var frosted = false
        showBackdrop(dark.copy(backdrops = mapOf(BackdropScreen.HOME.name to "OCEAN"))) { frosted = com.prism.music.ui.components.LocalFrosted.current }
        assertEquals(true, frosted)
    }

    @Test
    fun performanceModeKeepsOnlyPhotosAndColors() {
        val picked = dark.copy(
            performanceMode = true,
            backdrops = mapOf(BackdropScreen.HOME.name to "AURORA", BackdropScreen.SEARCH.name to "COLOR|#224466"),
        ).effective()
        assertEquals(setOf(BackdropScreen.SEARCH.name), picked.backdrops.keys)
        assertEquals(false, picked.backdropMotion)
        showBackdrop(picked)
        rule.onNodeWithTag(PageBackgroundTags.of(BackdropScreen.HOME, Backdrop.AURORA)).assertDoesNotExist()
    }

    @Test
    fun theRealStoreHandsTheDrawingPerformanceModesSettings() {
        val repo = TestSettings.fresh()
        repo.setBackdrops(everywhere("AURORA"))
        // The store writes in the background: the picks first, then Performance mode (raced before: "kept: the picks" null).
        runBlocking { withTimeout(5_000) { repo.stored.first { it.backdrops[BackdropScreen.HOME.name] == "AURORA" } } }
        repo.setPerformanceMode(true)
        runBlocking { withTimeout(5_000) { repo.flow.first { it.performanceMode } } }
        assertTrue("drawn: plain pages", repo.flow.value.backdrops.isEmpty())
        assertEquals("kept: the picks", "AURORA", repo.stored.value.backdrops[BackdropScreen.HOME.name])
    }

    @Test
    fun aSolidColorsPageInksTheDesktopsOwnColorsToReadOnIt() {
        var ink = Color.Unspecified
        var page = Color.Unspecified
        showBackdrop(dark.copy(backdrops = mapOf(BackdropScreen.HOME.name to "COLOR|#FFE600"))) {
            ink = PrismDesktopTheme.colors.material.onBackground
            page = PrismDesktopTheme.colors.material.background
        }
        rule.onNodeWithTag(PageBackgroundTags.of(BackdropScreen.HOME, Backdrop.COLOR)).assertExists()
        assertEquals(Color(0xFFFFE600), page)
        assertTrue("dark text on yellow in the dark theme: ${ink.luminance()}", ink.luminance() < 0.2f)
        assertTrue(contrastRatio(ink, page) >= 4.5f)
    }

    @Test
    fun theNowPlayingFadeFollowsItsSwitchAndReduceMotion() {
        assertNull(nowPlayingFadeMs(dark))
        val on = dark.copy(view = dark.view.copy(backdropFade = true))
        assertNotNull(nowPlayingFadeMs(on))
        assertNull(nowPlayingFadeMs(on.copy(reduceMotion = true)))
    }

    // ------------------------------------------------------------------ The editor

    private fun showSettings(repo: SettingsRepository) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            var page by remember { mutableStateOf(SettingsPage.THEME_COLORS) }
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, page, { page = it })
                }
            }
        }
        rule.waitForIdle()
    }

    private fun open() {
        rule.onNodeWithTag(ScreenBackgroundsTags.LINK).performScrollTo().performClick()
        rule.onNodeWithTag(ScreenBackgroundsTags.PAGE).assertExists()
    }

    @Test
    fun themeAndColorsOpensScreenBackgroundsAndBack() {
        showSettings(TestSettings.fresh())
        open()
        rule.onNodeWithTag(ScreenBackgroundsTags.BACK).performClick()
        rule.onNodeWithTag(ScreenBackgroundsTags.PAGE).assertDoesNotExist()
        rule.onNodeWithTag(SettingsScreenTags.PAGE_TITLE).assertExists()
    }

    @Test
    fun aPickGoesOnEveryScreenThenOnOne() {
        val repo = TestSettings.fresh()
        showSettings(repo)
        open()
        rule.onNodeWithTag(ScreenBackgroundsTags.tile(Backdrop.AURORA)).performScrollTo().performClick()
        assertEquals(everywhere("AURORA"), repo.readsBack { it.backdrops.size == 5 }.backdrops)
        // One screen of its own: Library gets Waves, the rest keep Aurora.
        rule.onNodeWithTag(ScreenBackgroundsTags.EVERYWHERE).performScrollTo().performClick()
        rule.onNodeWithTag(ScreenBackgroundsTags.screen(BackdropScreen.LIBRARY)).performScrollTo().performClick()
        rule.onNodeWithTag(ScreenBackgroundsTags.tile(Backdrop.WAVES)).performScrollTo().performClick()
        val s = repo.readsBack { it.backdrops[BackdropScreen.LIBRARY.name] == "WAVES" }
        assertEquals("AURORA", s.backdrops[BackdropScreen.HOME.name])
        // Ambient takes Library back to the default.
        rule.onNodeWithTag(ScreenBackgroundsTags.tile(Backdrop.DEFAULT)).performScrollTo().performClick()
        assertNull(repo.readsBack { BackdropScreen.LIBRARY.name !in it.backdrops }.backdrops[BackdropScreen.LIBRARY.name])
        // Reset all to Ambient.
        rule.onNodeWithTag(ScreenBackgroundsTags.RESET).performScrollTo().performClick()
        assertTrue(repo.readsBack { it.backdrops.isEmpty() }.backdrops.isEmpty())
    }

    @Test
    fun gentleMotionAndTheNowPlayingFadeWriteTheirKeys() {
        val repo = TestSettings.fresh()
        showSettings(repo)
        open()
        rule.onNodeWithTag(ScreenBackgroundsTags.MOTION).performScrollTo().performClick()
        assertEquals(false, repo.readsBack { !it.backdropMotion }.backdropMotion)
        // The fade is offered only while a screen shows Now playing.
        rule.onNodeWithTag(ScreenBackgroundsTags.FADE).assertDoesNotExist()
        rule.onNodeWithTag(ScreenBackgroundsTags.tile(Backdrop.ARTWORK)).performScrollTo().performClick()
        rule.onNodeWithTag(ScreenBackgroundsTags.FADE).performScrollTo().performClick()
        assertEquals(true, repo.readsBack { it.view.backdropFade }.view.backdropFade)
    }

    @Test
    fun aPhotoIsKeptInPrismsFolderAndPicked() {
        val repo = TestSettings.fresh()
        val dir = Files.createTempDirectory("backdrops-").toFile()
        val src = Files.createTempFile("pick-", ".png").toFile().apply { writeBytes(png(2400, 1200)) }
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    ScreenBackgrounds(
                        PageContext(s, repo, null, SettingsActions()),
                        BackdropWrites(repo::setBackdrops, repo::setBackdropDim, repo::setBackdropMotion, repo::setBackdropFade),
                        onBack = {}, pickPhoto = { src }, photoDir = { dir },
                    )
                }
            }
        }
        rule.onNodeWithTag(ScreenBackgroundsTags.tile(Backdrop.PHOTO)).performScrollTo().performClick()
        val home = repo.readsBack { it.backdrops.size == 5 }.backdrops.getValue(BackdropScreen.HOME.name)
        val (style, path) = Backdrop.parse(home)
        assertEquals(Backdrop.PHOTO, style)
        val kept = java.io.File(path!!)
        assertEquals(dir.canonicalPath, kept.parentFile.canonicalPath)
        val image = Image.makeFromEncoded(kept.readBytes())
        assertEquals("scaled to 1600 on its longer side", 1600, image.width)
        assertEquals(800, image.height)
    }

    @Test
    fun aFileThatIsntAPictureIsNotKept() {
        val dir = Files.createTempDirectory("backdrops-").toFile()
        val src = Files.createTempFile("pick-", ".txt").toFile().apply { writeText("not a picture") }
        assertNull(saveBackdropPhoto(src, dir, "all"))
    }

    @Test
    fun performanceModeIsSaidOnTheEditor() {
        val repo = TestSettings.fresh()
        repo.setPerformanceMode(true)
        showSettings(repo)
        open()
        rule.onNodeWithTag(ScreenBackgroundsTags.PAGE).assertExists()
        rule.onNode(androidx.compose.ui.test.hasText(com.prism.music.tr(com.prism.music.R.string.turn_off))).performClick()
        assertEquals(false, repo.readsBack { !it.performanceMode }.performanceMode)
    }

    private fun png(w: Int, h: Int): ByteArray {
        val surface = Surface.makeRasterN32Premul(w, h)
        surface.canvas.clear(0xFF3366CC.toInt())
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }
}
