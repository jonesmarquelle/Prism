package desktop.ui.extras

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.prism.music.R
import com.prism.music.data.SongVersions
import com.prism.music.data.innertube.SongFacts
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.tr
import desktop.data.extras.ExtrasKit
import desktop.data.extras.FakeExtrasSource
import desktop.data.extras.LocalSongExtras
import desktop.data.extras.OwnCovers
import desktop.data.extras.SongExtras
import desktop.player.PlayerState
import desktop.ui.components.SongActions
import desktop.ui.components.SongMenuButton
import desktop.ui.screens.FullPlayerView
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

/** B12 in use: the song menu's extras, their dialogs, the full player's About tab and ⋯ menu, your own best part. */
class SongExtrasUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @After fun clearShared() {
        OwnCovers.shared = null
        SongVersions.shared = null
    }

    private val song = ExtrasKit.song("s1")
    private val live = ExtrasKit.song("live", title = "Paper Lanterns (Live)", album = "Made-up Live")
    private val source = FakeExtrasSource(
        creditsById = mapOf("s1" to listOf("Performed by" to listOf("Lumen Bay"), "Written by" to listOf("A. Made-up", "B. Made-up"))),
        found = listOf(song, live, ExtrasKit.song("x", title = "Harbor Lights")),
        facts = SongFacts(count = 1_234_567, releasedOn = LocalDate.of(2021, 5, 14)),
    )

    private fun show(extras: SongExtras, content: @Composable () -> Unit) {
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings().copy(themeMode = ThemeMode.LIGHT), systemDark = false) {
                CompositionLocalProvider(LocalSongExtras provides extras) { content() }
            }
        }
        rule.waitForIdle()
    }

    @Test fun theSongMenuOpensCreditsWithTheirNames() {
        val ex = ExtrasKit.extras(tmp.root, source)
        show(ex) { SongMenuButton(song, SongActions(enabled = true), expanded = true, onExpandedChange = {}) }
        listOf("credits", "details", "versions", "cover").forEach { rule.onNodeWithTag("song_menu_$it").assertIsDisplayed() }
        rule.onNodeWithTag("song_menu_credits").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("A. Made-up\nB. Made-up")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag(ExtrasTags.CREDITS).assertIsDisplayed()
        rule.onNodeWithText("PERFORMED BY").assertIsDisplayed()
    }

    @Test fun noExtrasNoMenuItems() {
        rule.setContent {
            PrismDesktopTheme(settings = AppSettings(), systemDark = false) {
                SongMenuButton(song, SongActions(enabled = true), expanded = true, onExpandedChange = {})
            }
        }
        rule.onAllNodesWithTag("song_menu_credits").assertCountEquals(0)
    }

    @Test fun detailsShowPlaysDatesAndYourPlays() {
        val ex = ExtrasKit.extras(tmp.root, source, plays = 12)
        show(ex) { SongDetailsDialog(song, ex) {} }
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(wholeNumber(1_234_567))).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(longDate(LocalDate.of(2021, 5, 14))).assertIsDisplayed()
        rule.onNodeWithText("12").assertIsDisplayed()
    }

    @Test fun pickingAVersionPlaysItAndSaysSo() {
        val replayed = mutableListOf<String>()
        val ex = ExtrasKit.extras(tmp.root, source, replayed = replayed)
        var message: String? = null
        var closed = false
        show(ex) { SongVersionsDialog(song, ex, { message = it }) { closed = true } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ExtrasTags.version("live")).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag(ExtrasTags.version("x")).assertCountEquals(0)
        rule.onNodeWithTag(ExtrasTags.version("live")).performClick()
        assertEquals("live", ex.versions.of("s1"))
        assertEquals(tr(R.string.plays_as_this_version_from_now), message)
        assertTrue(closed)
        assertEquals(listOf("s1"), replayed)
    }

    @Test fun typedWordsThatFitNothingSearchYouTube() {
        val ex = ExtrasKit.extras(tmp.root, source)
        show(ex) { SongVersionsDialog(song, ex, {}) {} }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ExtrasTags.version("live")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag(ExtrasTags.VERSIONS_FILTER).performTextInput("harbor")
        rule.onAllNodesWithTag(ExtrasTags.version("live")).assertCountEquals(0)
        rule.onNodeWithTag(ExtrasTags.VERSIONS_SEARCH).performClick()
        // YouTube's answer for the typed words offers any song but the song itself.
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ExtrasTags.version("x")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(source.asked.contains("search:harbor"))
    }

    @Test fun aPhotoFromWindowsDialogBecomesTheCoverAndTheOriginalComesBack() {
        val ex = ExtrasKit.extras(tmp.root, source)
        val photo = ExtrasKit.picture(tmp.root, 1600, 1000)
        var message: String? = null
        var open = true
        show(ex) {
            if (open) ChangeCoverDialog(CoverTarget.of(song), ex, { message = it }, { open = false }, pickFile = { photo })
        }
        rule.onNodeWithTag(ExtrasTags.COVER_PHOTO).performClick()
        rule.waitUntil(5_000) { ex.covers.custom(OwnCovers.songKey("s1")) != null }
        rule.waitUntil(5_000) { message == tr(R.string.cover_changed) }
        assertTrue(song.let { ex.covers.art(it) }!!.startsWith("file:"))
        open = true
        rule.waitForIdle()
        rule.onNodeWithTag(ExtrasTags.COVER_RESET).performClick()
        assertNull(ex.covers.custom(OwnCovers.songKey("s1")))
        assertEquals(tr(R.string.its_own_cover_again), message)
    }

    @Test fun anotherVersionsCoverIsOneClick() {
        val withCovers = FakeExtrasSource(found = listOf(ExtrasKit.song("o1", thumb = "https://lh3.googleusercontent.com/O1=w120")))
        val ex = ExtrasKit.extras(tmp.root, withCovers)
        show(ex) { ChangeCoverDialog(CoverTarget.of(song), ex, {}, {}) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag(ExtrasTags.OTHER_COVER).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag(ExtrasTags.OTHER_COVER).performClick()
        assertEquals("https://lh3.googleusercontent.com/O1=w120", ex.covers.custom(OwnCovers.songKey("s1")))
    }

    @Test fun yourBestPartIsSetFromNowAndSaved() {
        val ex = ExtrasKit.extras(tmp.root, source)
        var closed = false
        show(ex) { BestPartDialog(song, 200_000, automatic = 60_000, positionNow = { 95_400 }, onListen = {}, extras = ex, onMessage = {}) { closed = true } }
        rule.onNodeWithText(tr(R.string.the_part_people_replay_most)).assertIsDisplayed()
        rule.onNodeWithTag(ExtrasTags.BEST_PART_NOW).performClick()
        rule.onNodeWithText("1:35").assertIsDisplayed()
        rule.onNodeWithTag(ExtrasTags.BEST_PART_SAVE).performClick()
        assertEquals(95_400L, ex.bestParts.mine("s1"))
        assertTrue(closed)
    }

    @Test fun forgetMyBestPart() {
        val ex = ExtrasKit.extras(tmp.root, source)
        ex.bestParts.set("s1", 30_000)
        show(ex) { BestPartDialog(song, 200_000, automatic = null, positionNow = { 0 }, onListen = {}, extras = ex, onMessage = {}) {} }
        rule.onNodeWithText(tr(R.string.your_pick)).assertIsDisplayed()
        rule.onNodeWithTag(ExtrasTags.BEST_PART_FORGET).performClick()
        assertNull(ex.bestParts.mine("s1"))
    }

    private fun state() = PlayerState(queue = listOf(song, live), index = 0, positionMs = 10_000, durationMs = 214_000, volume = 0f)

    @Test fun theFullPlayersAboutTabShowsTheSongsExtras() {
        val ex = ExtrasKit.extras(tmp.root, source, plays = 3)
        ex.versions.set("s1", SongVersions.Pick("live", SongExtras.versionLabel(live), live))
        ex.bestParts.set("s1", 61_000)
        show(ex) {
            FullPlayerView(state(), false, FullPlayerTab.ABOUT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
        }
        rule.onNodeWithTag(AboutTags.PANEL).assertIsDisplayed()
        // The song as it plays: its picked version's name; and what's set.
        rule.onAllNodes(hasText("Paper Lanterns (Live)")).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        rule.onNodeWithText(SongExtras.versionLabel(live)).assertIsDisplayed()
        rule.onNodeWithText("1:01").assertIsDisplayed()
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("A. Made-up\nB. Made-up")).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(wholeNumber(1_234_567))).fetchSemanticsNodes().isNotEmpty() }
        // Details are the playing recording's.
        assertTrue(source.asked.contains("facts:live"))
        // Your best part opens its dialog.
        rule.onNodeWithTag(AboutTags.BEST_PART).performScrollTo().performClick()
        rule.onNodeWithTag(ExtrasTags.BEST_PART).assertIsDisplayed()
    }

    @Test fun theFullPlayersMenuHasTheExtras() {
        val ex = ExtrasKit.extras(tmp.root, source)
        show(ex) {
            FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
        }
        rule.onNodeWithTag("full_player_menu").performClick()
        rule.waitForIdle()
        val tags = listOf("credits", "details", "version", "cover", "best_part")
        // Each is in the menu (some may be folded under More, as Settings → Player → Edit this menu has them).
        if (rule.onAllNodesWithTag("player_menu_more").fetchSemanticsNodes().isNotEmpty()) rule.onNodeWithTag("player_menu_more").performClick()
        tags.forEach { t ->
            val n = rule.onAllNodesWithTag("player_menu_$t").fetchSemanticsNodes().size + rule.onAllNodesWithTag("player_menu_tile_$t").fetchSemanticsNodes().size
            assertEquals("menu item $t", 1, n)
        }
        rule.onNodeWithTag("player_menu_credits").performClick()
        rule.onNodeWithTag(ExtrasTags.CREDITS).assertIsDisplayed()
    }

    @Test fun anAlbumsPageCoverButtonKeepsAPick() {
        val ex = ExtrasKit.extras(tmp.root, source)
        show(ex) { ChangePictureButton(CoverTarget.album("MP1", "Made-up Tides", null), {}) }
        rule.onNodeWithTag("change_picture").performClick()
        rule.onNodeWithTag(ExtrasTags.COVER).assertIsDisplayed()
        assertNotNull(rule.onNodeWithText(tr(R.string.change_cover)))
    }
}
