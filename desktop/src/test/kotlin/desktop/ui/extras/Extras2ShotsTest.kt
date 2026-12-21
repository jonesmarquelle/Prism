package desktop.ui.extras

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.prism.music.data.SongVersions
import com.prism.music.data.innertube.SongFacts
import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.looks.GalleryEntry
import com.prism.music.data.looks.GalleryLook
import com.prism.music.data.looks.LookStore
import com.prism.music.data.looks.Season
import com.prism.music.data.looks.Seasons
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import desktop.data.extras.ExtrasKit
import desktop.data.extras.FakeExtrasSource
import desktop.data.extras.LocalSongExtras
import desktop.data.extras.OwnCovers
import desktop.data.extras.SongExtras
import desktop.player.PlayerState
import desktop.test.TestSettings
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.player.PlayerTestKit
import desktop.ui.screens.FullPlayerView
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsScreen
import desktop.ui.settings.pages.CommunityGallery
import desktop.ui.settings.pages.HolidayModeDialog
import desktop.ui.settings.pages.communityGallery
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Pictures of what desktop/extras2 added, light and dark, into `desktop/build/shots/extras2/` for judging by eye: the
 * full player's About tab, the song extras' dialogs, the Looks page in December (the season's card), Community Looks
 * and Holiday Mode. Made-up songs and credits; covers are Prism's drawn test covers (nothing is fetched).
 */
class Extras2ShotsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir = File(System.getProperty("prism.shots") ?: "build/shots/extras2").apply { mkdirs() }

    @After fun reset() {
        OwnCovers.shared = null
        SongVersions.shared = null
        Seasons.clock = null
        communityGallery.value = CommunityGallery.Loading
    }

    private fun base(dark: Boolean) = AppSettings().copy(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun shot(name: String, s: AppSettings, extras: SongExtras? = null, width: Int = 1400, height: Int = 860, content: @Composable () -> Unit): File {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            CompositionLocalProvider(LocalDesktopImageLoader provides PlayerTestKit.imageLoader(), LocalSongExtras provides extras) {
                PrismDesktopTheme(settings = s, systemDark = s.themeMode == ThemeMode.DARK) {
                    Box(Modifier.fillMaxSize().background(PrismDesktopTheme.colors.material.background)) { content() }
                }
            }
        }
        return try {
            var t = 0L
            var img = scene.render(0)
            while (t < 1_500) { Thread.sleep(10); t += 50; img.close(); img = scene.render(t * 1_000_000L) }
            val file = File(dir, "$name.png")
            file.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            img.close()
            assertTrue(file.length() > 5_000)
            file
        } finally { scene.close() }
    }

    private val song = ExtrasKit.song("s1", thumb = "https://lh3.googleusercontent.com/test-cover-a")
    private val live = ExtrasKit.song("live", title = "Paper Lanterns (Live)", album = "Made-up Live", thumb = "https://lh3.googleusercontent.com/test-cover-b")
    private val source = FakeExtrasSource(
        creditsById = mapOf(
            "s1" to listOf("Performed by" to listOf("Lumen Bay"), "Written by" to listOf("A. Made-up", "B. Made-up"), "Produced by" to listOf("C. Made-up")),
            "live" to listOf("Performed by" to listOf("Lumen Bay")),
        ),
        found = listOf(song, live, ExtrasKit.song("cover", title = "Paper Lanterns", artist = "Harbor Choir", album = "Made-up Covers", thumb = "https://lh3.googleusercontent.com/test-cover-c")),
        facts = SongFacts(count = 4_123_456, releasedOn = LocalDate.of(2021, 5, 14)),
    )

    private fun extras(): SongExtras = ExtrasKit.extras(tmp.newFolder(), source, plays = 37)

    @Test fun songExtras() {
        listOf(false, true).forEach { dark ->
            val m = mode(dark)
            val ex = extras()
            ex.bestParts.set("s1", 61_000)
            val state = PlayerState(queue = listOf(song, live), index = 0, positionMs = 42_000, durationMs = 214_000, volume = 0f)
            shot("about-tab-$m", base(dark), ex) {
                FullPlayerView(state, false, FullPlayerTab.ABOUT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
            }
            ex.versions.set("s1", SongVersions.Pick("live", SongExtras.versionLabel(live), live))
            shot("about-tab-version-picked-$m", base(dark), ex) {
                FullPlayerView(state, false, FullPlayerTab.ABOUT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
            }
            shot("versions-$m", base(dark), ex, width = 900, height = 760) { SongVersionsDialog(song, ex, {}) {} }
            shot("credits-$m", base(dark), ex, width = 900, height = 760) { SongCreditsDialog(song, ex) {} }
            shot("details-$m", base(dark), ex, width = 900, height = 760) { SongDetailsDialog(song, ex) {} }
            shot("change-cover-$m", base(dark), ex, width = 900, height = 760) { ChangeCoverDialog(CoverTarget.of(song), ex, {}, {}) }
            shot("artist-photo-$m", base(dark), ex, width = 900, height = 760) { ChangeCoverDialog(CoverTarget.artist("UC1", "Lumen Bay", "https://lh3.googleusercontent.com/test-cover-d"), ex, {}, {}) }
            shot("best-part-$m", base(dark), ex, width = 900, height = 760) {
                BestPartDialog(song, 214_000, automatic = 58_000, positionNow = { 42_000 }, onListen = {}, extras = ex, onMessage = {}) {}
            }
        }
    }

    private fun lookStore() = TestSettings.fresh().let { repo ->
        repo to LookStore(android.content.FilePrefsContext(TestSettings.newDir()), repo, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    }

    @Test fun looks() {
        Seasons.clock = Clock.fixed(LocalDate.of(2026, 12, 12).atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneId.of("UTC"))
        listOf(false, true).forEach { dark ->
            val m = mode(dark)
            val (repo, looks) = lookStore()
            shot("looks-december-$m", base(dark), height = 1300) { SettingsScreen(repo, SettingsPage.LOOKS, {}, looks) }
            shot("holiday-mode-$m", base(dark), width = 900, height = 760) { HolidayModeDialog(Season.HOLIDAY) {} }
            // The gallery as it shows once downloaded (made-up Looks from Prism's own).
            communityGallery.value = CommunityGallery.Shown(listOf("paper" to "Made-up Paper", "midnight" to "Made-up Midnight", "prism" to "Made-up Glow").mapIndexed { i, (id, name) ->
                GalleryLook(GalleryEntry("look$i", name, by = "someone$i", code = ""), BuiltInLooks.of(id)!!.copy(id = "gallery-look$i", name = name))
            })
            val gallery = com.prism.music.data.looks.LookGallery(okhttp3.OkHttpClient(), TestSettings.newDir(), { repo.lookKinds })
            shot("community-looks-$m", base(dark), width = 1100, height = 860) {
                desktop.ui.settings.pages.CommunityLooksDialog(gallery, looks, null, {}, {}, {})
            }
        }
    }
}
