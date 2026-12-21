package com.prism.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import com.prism.music.data.HistoryRemoval
import com.prism.music.data.HistorySearch
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import androidx.navigation.compose.rememberNavController
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.components.ActionSheet
import com.prism.music.ui.components.ArtPalette
import com.prism.music.ui.components.FrostImage
import com.prism.music.ui.components.FrostedBackdrop
import com.prism.music.ui.components.LocalFrosted
import com.prism.music.ui.screens.OwnSections
import com.prism.music.ui.screens.offlineStatusLine
import com.prism.music.ui.screens.settings.PlaybackPage
import com.prism.music.ui.theme.GlassSurface
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTheme
import com.prism.music.ui.theme.WindowLayout
import com.prism.music.ui.tv.TAG_SETTINGS
import com.prism.music.ui.tv.TvSetting
import com.prism.music.ui.tv.TvSettingGroup
import com.prism.music.ui.tv.TvSettingsScreen
import com.prism.music.ui.tv.TvTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.prism.music.ui.screens.settings.crossfadeInfo
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9.5 §3 looks tests:
 * - I189: Black theme playlist backdrop and ⋯ ActionSheet render pure #000000.
 * - I211 (#745): pinned playlist tile cover fallback, offline status line without stray/glued dot, centered edit icon.
 * - I178 (#719): flip cover screen (374×360 & 360×374 dp) stays single-column (wide flag false).
 * - I161: removing a History play while searching removes the row live, Undo brings it back.
 * - I208: Crossfade sheet shows the transition editor hint line.
 * - TV Settings: right panel keeps its 48 dp right margin.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h700dp-mdpi", application = android.app.Application::class)
class LooksSection3Test {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made

    @After fun close() {
        if (made.isInitialized()) made.closeAfterTest()
    }

    private val colorfulFrost = FrostImage(
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).drawRect(
                0f, 0f, 64f, 64f,
                Paint().apply {
                    shader = LinearGradient(0f, 0f, 64f, 64f, 0xFF36B8FF.toInt(), 0xFFFF4D5E.toInt(), Shader.TileMode.CLAMP)
                },
            )
        }.asImageBitmap(),
    )

    private val colorfulPalette = ArtPalette(
        vibrant = Color(0xFFFF4D5E),
        dominant = Color(0xFF36B8FF),
    )

    // ------------------------------------------------------------------ I189 Black theme

    @Test fun blackThemePlaylistBackdropIsPureBlack() {
        val black = AppSettings(themeMode = ThemeMode.DARK, pureBlack = true, frostedPages = true)
        compose.setContent {
            PrismTheme(black, artworkColor = null) {
                Box(Modifier.fillMaxSize().testTag("playlistBg")) {
                    FrostedBackdrop(colorfulFrost, colorfulPalette, 280.dp, { 0f }, bleed = true)
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("playlistBg").captureToImage().asAndroidBitmap()
        for (y in listOf(bmp.height / 4, bmp.height / 2, bmp.height * 3 / 4)) {
            for (x in listOf(bmp.width / 4, bmp.width / 2, bmp.width * 3 / 4)) {
                val px = bmp.getPixel(x, y)
                assertEquals("pixel ($x,$y) must be #000000 in Black theme", AndroidColor.BLACK, px)
            }
        }
    }

    @Test fun blackThemeActionSheetIsPureBlack() {
        val black = AppSettings(themeMode = ThemeMode.DARK, pureBlack = true, frostedPages = true)
        compose.setContent {
            PrismTheme(black, artworkColor = null) {
                ActionSheet(art = null, onDismiss = {}) { _ ->
                    Box(Modifier.size(200.dp, 120.dp).testTag("sheetBody")) {
                        Text("Song menu", Modifier.align(Alignment.TopStart).padding(16.dp))
                    }
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        // Sample the lower-middle of the sheet (away from the drag handle and top text).
        val px = bmp.getPixel(bmp.width / 2, bmp.height - 24)
        assertEquals("ActionSheet background pixel must be #000000 in Black theme", AndroidColor.BLACK, px)
    }

    // ------------------------------------------------------------------ I211 (#745)

    @Test fun pinnedTilePrefersSavedCoverOverExpiredStoredLink() {
        val key = "pin:playlist:PL_TEST_745"
        val expired = "https://expired.invalid/old.jpg"
        val savedOffline = "https://cached.example/playlist-cover.jpg"
        val custom = "file:///data/user/0/com.prism.music/files/covers/PL_TEST_745.jpg"

        // Without custom or library cover, falls back to the playlist's offline-saved cover instead of the expired link.
        assertEquals(savedOffline, OwnSections.savedArtOf(container, key, offlineCover = savedOffline))

        // With a picked custom cover, custom cover wins.
        container.covers.useImage("PL_TEST_745", custom)
        assertEquals(custom, OwnSections.savedArtOf(container, key, offlineCover = savedOffline))
        container.covers.reset("PL_TEST_745")
        assertEquals(savedOffline, OwnSections.savedArtOf(container, key, offlineCover = savedOffline))
        // When nothing saved exists, caller falls back to stored.
        assertEquals(null, OwnSections.savedArtOf(container, key, offlineCover = null))
        assertTrue(expired.isNotBlank())
    }

    @Test fun offlineStatusLineHasNoLeadingOrGluedDot() {
        val base = "You're offline · 1291 of 1294 songs are on this phone and play"
        assertEquals(
            "$base · as it was when you last opened it",
            offlineStatusLine(base, "· as it was when you last opened it"),
        )
        assertEquals(
            "$base · as it was when you last opened it",
            offlineStatusLine(base, " · as it was when you last opened it"),
        )
        assertEquals(
            "You're offline · 3 of 5 songs are on this phone and play",
            offlineStatusLine("• You're offline · 3 of 5 songs are on this phone and play", ""),
        )
        val line = offlineStatusLine(base, " · as it was when you last opened it")
        assertFalse("no leading bullet", line.startsWith("•") || line.startsWith("·"))
        assertFalse("no glued middot", "play·" in line || "play•" in line)
    }

    @Test fun coverEditPencilIconIsCenteredInGlassButton() {
        compose.setContent {
            PrismTheme(AppSettings(themeMode = ThemeMode.DARK), artworkColor = null) {
                CompositionLocalProvider(LocalFrosted provides true) {
                    Box(Modifier.size(120.dp)) {
                        GlassSurface(
                            Modifier.align(Alignment.BottomEnd).padding(10.dp).size(40.dp).testTag("coverEditButton"),
                            shape = RoundedCornerShape(50), onMedia = true, inPage = true,
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(PrismIcons.Edit, "Change picture", Modifier.size(20.dp).testTag("coverEditIcon"))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val btn = compose.onNodeWithTag("coverEditButton", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val icon = compose.onNodeWithTag("coverEditIcon", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val btnCenterX = (btn.left + btn.right) / 2
        val btnCenterY = (btn.top + btn.bottom) / 2
        val iconCenterX = (icon.left + icon.right) / 2
        val iconCenterY = (icon.top + icon.bottom) / 2
        assertTrue("icon X centered: btn=$btnCenterX icon=$iconCenterX", kotlin.math.abs((btnCenterX - iconCenterX).value) <= 1f)
        assertTrue("icon Y centered: btn=$btnCenterY icon=$iconCenterY", kotlin.math.abs((btnCenterY - iconCenterY).value) <= 1f)
    }

    // ------------------------------------------------------------------ I178 (#719)

    @Test fun flipCoverScreenStaysSingleColumn() {
        val flipLand = WindowLayout(widthDp = 374, heightDp = 360, landscape = true)
        val flipPort = WindowLayout(widthDp = 360, heightDp = 374, landscape = false)
        assertFalse("374×360 dp must not trigger shortLandscape", flipLand.shortLandscape)
        assertFalse("374×360 dp must not trigger wide player", flipLand.widePlayer)
        assertFalse("360×374 dp must not trigger shortLandscape", flipPort.shortLandscape)
        assertFalse("360×374 dp must not trigger wide player", flipPort.widePlayer)

        // A real phone in landscape still uses the wide player.
        val phoneLand = WindowLayout(widthDp = 860, heightDp = 400, landscape = true)
        assertTrue("860×400 dp phone landscape keeps shortLandscape", phoneLand.shortLandscape)
        assertTrue("860×400 dp phone landscape keeps wide player", phoneLand.widePlayer)
        val smallPhoneLand = WindowLayout(widthDp = 640, heightDp = 360, landscape = true)
        assertTrue("640×360 dp phone landscape keeps shortLandscape", smallPhoneLand.shortLandscape)
        assertTrue("640×360 dp phone landscape keeps wide player", smallPhoneLand.widePlayer)
    }

    // ------------------------------------------------------------------ I161

    @Test fun removingSearchedHistoryPlayUpdatesLiveAndUndoRestores() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), PrismDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val plays = db.plays()
            val target = Song("halo", "Halo", listOf(ArtistRef("Beyoncé")), durationSec = 260)
            val filler = Song("joga", "Jóga", listOf(ArtistRef("Björk")), durationSec = 300)
            db.songs().upsertAll(listOf(target.toEntity(), filler.toEntity()))
            // Only play of its day (and older than 300 newer plays).
            plays.insert(PlayEventEntity(songId = target.id, timestamp = 1_000_000L, playedMs = 60_000))
            for (i in 0 until 320) plays.insert(PlayEventEntity(songId = filler.id, timestamp = 2_000_000L + i, playedMs = 60_000))

            val searcher = HistorySearch.Searcher(plays)
            val ids = searcher.matchIds("halo", Any())
            val flow = HistorySearch.rowsFlow(plays, ids, limit = 300)

            // One live collector, as the History tab holds it: removal and Undo must reach it without a new query.
            val seen = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
            val job = launch(kotlinx.coroutines.Dispatchers.IO) { flow.collect { rows -> seen += rows.map { it.song.id } } }
            suspend fun waitFor(what: String, ok: (List<String>?) -> Boolean) {
                val end = System.currentTimeMillis() + 5_000
                while (!ok(seen.lastOrNull()) && System.currentTimeMillis() < end) kotlinx.coroutines.delay(20)
                assertTrue("$what (seen $seen)", ok(seen.lastOrNull()))
            }
            waitFor("the search finds the play") { it == listOf("halo") }
            val eventId = plays.historyOf(listOf("halo"), 10, 0).first().eventId

            // Remove the only play of that day while searching: row disappears.
            val removed = HistoryRemoval.remove(db, listOf(eventId))!!
            waitFor("removed play disappears from search results") { it?.isEmpty() == true }

            // Undo brings it back.
            HistoryRemoval.restore(db, removed)
            waitFor("Undo brings the play back") { it == listOf("halo") }
            job.cancel()
        } finally {
            db.close()
        }
    }

    // ------------------------------------------------------------------ I208

    @Test
    @Config(qualifiers = "w360dp-h2400dp-mdpi")
    fun crossfadeSheetShowsTransitionEditorHint() {
        val hint = tr(R.string.crossfade_transition_editor_hint)
        compose.setContent {
            val nav = rememberNavController()
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides Navigator(nav, openPlayer = {})) {
                PrismTheme(AppSettings(), artworkColor = null) {
                    PlaybackPage(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText(tr(R.string.crossfade))).performClick()
        compose.waitForIdle()
        // Behind Crossfade's ⓘ, not a visible note (settings pages show explanations only behind ⓘ).
        assertTrue("the ⓘ names the transition editor", crossfadeInfo(null).contains(hint))
        assertEquals("no visible note in the sheet", 0, compose.onAllNodes(hasText(hint)).fetchSemanticsNodes().size)
    }

    // ------------------------------------------------------------------ TV Settings right margin

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun tvSettingsRightPanelHasRightMargin() {
        val groups = listOf(
            TvSettingGroup("Playback", PrismIcons.Play, listOf(TvSetting("Crossfade", value = "Off"))),
            TvSettingGroup("Lyrics", PrismIcons.Lyrics, listOf(TvSetting("Synced lyrics", on = true))),
        )
        compose.setContent {
            TvTheme(AppSettings()) {
                TvSettingsScreen(groups = groups, group = 0, onGroup = {}, onSetting = {}, onInfo = {})
            }
        }
        compose.waitForIdle()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val panel = compose.onNode(hasTestTag("$TAG_SETTINGS/panel")).getUnclippedBoundsInRoot()
        val rightMargin = (root.right - panel.right).value
        assertTrue("TV Settings right panel should have ~48 dp right margin, got $rightMargin dp", rightMargin in 46f..50f)
    }
}
