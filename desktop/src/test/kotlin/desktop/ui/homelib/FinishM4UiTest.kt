package desktop.ui.homelib

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.R
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.SectionStyle
import com.prism.music.tr
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.player.QueuePanel
import desktop.ui.screens.AlbumScreen
import desktop.ui.screens.OwnSections
import desktop.ui.screens.PlaylistScreen
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The follow-ups of milestone 4 (desktop/finish-m4): Pin to Home from album and playlist pages, Customize Home's
 * "Add a section" list, a genre card's Liked songs on that genre, and Smart Shuffle's picks marked in the queue.
 */
@OptIn(ExperimentalTestApi::class)
class FinishM4UiTest {
    @get:Rule val rule = createComposeRule()

    private var s by mutableStateOf(AppSettings())

    private fun exists(tag: String, useUnmergedTree: Boolean = false) =
        rule.onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree).fetchSemanticsNodes().isNotEmpty()
    private fun hasText(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    // ------------------------------------------------------------------ The rules

    @Test fun anAlbumOrAPlaylistPinsAsThePhonePinsIt() {
        val album = OwnSections.pinFor(album = true, id = "MPREb_made", title = "Made-up album", art = "https://example.invalid/a.jpg")
        assertEquals(HomeSections.pinKey("album", "MPREb_made"), album.key)
        assertEquals(SectionStyle.LIST, album.style)
        assertEquals("https://example.invalid/a.jpg", album.art)
        assertEquals(HomeSections.pinKey("playlist", "PLmade"), OwnSections.pinFor(false, "PLmade", "Made-up list", null).key)
        assertEquals(HomeSections.pinKey("mix", "RDmadeup"), OwnSections.pinFor(false, "RDmadeup", "Made-up mix", null).key)

        val layout = listOf(HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks"))
        val pinned = OwnSections.togglePin(layout, album)
        assertEquals(album.key, pinned.first().key)
        assertEquals(layout, OwnSections.togglePin(pinned, album))
        // As one tile only where the pin has a page of its own.
        assertTrue(OwnSections.togglePin(layout, album, tile = true).first().tile)
    }

    @Test fun addASectionOffersPrismsOwnAndTheRulesNotOnHomeYet() {
        val layout = listOf(HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks"), HomeSectionConfig(HomeSections.yearKey(2025), "Most played in 2025"))
        val add = OwnSections.addable(layout, years = listOf(2024, 2026, 2025))
        val prism = add.prism.map { it.key }
        listOf(HomeSections.NEW_RELEASES, HomeSections.SEASONAL, HomeSections.REPLAY, HomeSections.NEW_TO_YOU).forEach { assertTrue(it, it in prism) }
        assertFalse(HomeSections.QUICK_PICKS in prism)
        // Downloads waits for downloads on the desktop.
        assertFalse(HomeSections.DOWNLOADS in prism)
        assertEquals(listOf(HomeSections.LIKED_MONTH, HomeSections.yearKey(2026), HomeSections.yearKey(2024)), add.own.map { it.key })
        // Speed dial goes in at the top, the rest at the bottom, shown.
        val dial = OwnSections.add(layout, HomeSectionConfig(HomeSections.SPEED_DIAL, "Speed dial", visible = false))
        assertEquals(HomeSections.SPEED_DIAL, dial.first().key)
        assertTrue(dial.first().visible)
        assertEquals(HomeSections.REPLAY, OwnSections.add(layout, add.prism.first { it.key == HomeSections.REPLAY }).last().key)
    }

    // ------------------------------------------------------------------ Pin to Home

    @Test fun pinToHomeFromAnAlbumPageAndTakeItOffAgain() {
        val source = FakeSource(onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "Made-up album", "Made-up Band", thumbnail = null, songs = listOf(song(1), song(2))) })
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                AlbumScreen("alb1", "Made-up album", source, onPlaySongs = { _, _ -> }, onNavigate = {}, onSetHomeLayout = { s = s.copy(home = s.home.copy(layout = it)) })
            }
        }
        rule.waitUntil(10_000) { exists("album_pin") }
        assertTrue(hasText(tr(R.string.pin_to_home)))
        rule.onNodeWithTag("album_pin").performClick()
        rule.waitForIdle()
        assertEquals(HomeSections.pinKey("album", "alb1"), s.home.layout.first().key)
        assertTrue(hasText(tr(R.string.unpin_from_home)))
        rule.onNodeWithTag("album_pin").performClick()
        rule.waitForIdle()
        assertFalse(s.home.layout.any { it.key == HomeSections.pinKey("album", "alb1") })
    }

    @Test fun withoutAWayToSaveHomeThereIsNoPinButton() {
        val source = FakeSource(onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Made-up list", "You", thumbnail = null, songs = listOf(song(1), song(2))) })
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = false) { PlaylistScreen("pl1", "Made-up list", source, onPlaySongs = { _, _ -> }, onNavigate = {}) } }
        rule.waitUntil(10_000) { exists("playlist_shuffle") }
        assertFalse(exists("playlist_pin"))
    }

    // ------------------------------------------------------------------ A genre card's Liked songs

    @Test fun likedSongsOpenedOnAGenreShowThatGenreOnlyUntilAllIsPicked() {
        val songs = listOf(song(1, title = "Made-up jazz one"), song(2, title = "Made-up rock one"), song(3, title = "Made-up jazz two"))
        val listening = FakeListening(genres = mapOf("s1" to "jazz", "s2" to "rock", "s3" to "jazz"))
        val source = FakeSource(onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Liked songs", "You", thumbnail = null, songs = songs) })
        // Genres in lists are off: the chips show anyway, so the filter can be seen and undone.
        s = AppSettings().let { it.copy(behavior = it.behavior.copy(playlistGenres = false)) }
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                PlaylistScreen("LM", "Liked songs", source, onPlaySongs = { _, _ -> }, onNavigate = {}, listening = listening, initialGenre = "jazz")
            }
        }
        rule.waitUntil(10_000) { exists("playlist_genre_all") }
        assertTrue(hasText("Made-up jazz one"))
        assertTrue(hasText("Made-up jazz two"))
        assertFalse(hasText("Made-up rock one"))
        rule.onNodeWithTag("playlist_genre_all").performClick()
        rule.waitUntil(10_000) { hasText("Made-up rock one") }
    }

    // ------------------------------------------------------------------ Smart Shuffle's picks

    @Test fun smartShufflesPicksAreMarkedInTheQueue() {
        val queue = (1..4).map { song(it) }
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = true) {
                QueuePanel(queue, 0, onSkipTo = {}, onRemoveAt = {}, onMove = { _, _ -> }, smartPicks = setOf(2))
            }
        }
        rule.waitForIdle()
        assertTrue(exists("queue_pick_2", useUnmergedTree = true))
        assertFalse(exists("queue_pick_1", useUnmergedTree = true))
        assertFalse(exists("queue_pick_3", useUnmergedTree = true))
        rule.onNodeWithTag("queue_pick_2", useUnmergedTree = true).assertTextEquals(tr(R.string.pick))
    }
}
