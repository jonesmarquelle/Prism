package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.AddSongsSheet
import com.prism.music.ui.screens.CollectionContent
import com.prism.music.ui.screens.CollectionType
import com.prism.music.ui.screens.HeaderDetails
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9.5: the playlist page. I209 (PR #472, TedjaSatedji): an Add songs button in the top bar that opens the search
 * sheet, and a picked song goes into the playlist; the bar's four icons fit 320 dp. I217 (#750): the length
 * ("3 days, 1 hour, 16 minutes") shows whole at phone width.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp", application = Application::class)
class PlaylistPageTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @org.junit.After fun close() = made.closeAfterTest()

    private fun song(id: String, title: String) = Song(id, title, listOf(ArtistRef("Mira Vale")), durationSec = 200)
    private val found = listOf(song("s1", "Tidewater"), song("s2", "Low Light"))

    private fun page(id: String, owned: Boolean, songs: List<Song> = emptyList()) =
        CollectionPage(id, CollectionKind.PLAYLIST, "Road trip", "Mira Vale", thumbnail = null, songs = songs, owned = owned, playlistId = id)

    private fun showPage(type: CollectionType, p: CollectionPage) {
        val live = LiveCollection(p, c.scope, null)
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    CollectionContent(type, live, null, bottomPadding = 150.dp) {}
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theAddSongsButtonOpensTheSearchSheet() {
        val id = c.prismLibrary.create("Road trip")
        showPage(CollectionType.PRISM, page(id, owned = false))
        val before = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size
        compose.onNodeWithContentDescription("Add songs").performClick()
        compose.waitForIdle()
        assertEquals("the sheet's search field joined the page", before + 1, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
    }

    @Test fun aSmartPlaylistHasNoAddSongsButton() {
        val id = c.prismLibrary.createSmart("Fresh", com.prism.music.data.SmartRules())
        showPage(CollectionType.PRISM, page(id, owned = false))
        compose.onNodeWithContentDescription("Add songs").assertDoesNotExist()
    }

    @Test fun aPickedSongGoesIntoThePlaylist() {
        val id = c.prismLibrary.create("Road trip")
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    AddSongsSheet(id, "Road trip", search = { found }) {}
                }
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("tide")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Tidewater").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Tidewater").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(listOf("s1"), c.prismLibrary.list(id)!!.songs.map { it.id })
        // Picking it again adds nothing twice.
        compose.onNodeWithText("Tidewater").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, c.prismLibrary.list(id)!!.songs.size)
    }

    @Config(qualifiers = "w320dp-h800dp")
    @Test fun theTopBarsIconsFitAt320dp() {
        showPage(CollectionType.PLAYLIST, page("PL_owned", owned = true, songs = listOf(song("a", "A"), song("b", "B"))))
        // An owned playlist's bar: Back, Download all, Add songs, Share, More.
        val names = listOf("Back", "Download all", "Add songs", "Share", "More")
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        // Rows below have their own More button: the bar's icon is the topmost one of each name.
        val boxes = names.map { n ->
            val all = compose.onAllNodesWithContentDescription(n)
            (0 until all.fetchSemanticsNodes().size).map { all[it].getUnclippedBoundsInRoot() }.minByOrNull { it.top }!!
        }
        boxes.forEachIndexed { i, b -> assertTrue("${names[i]} is in the top bar (top ${b.top})", b.top < 120.dp) }
        boxes.forEachIndexed { i, b ->
            assertTrue("${names[i]} starts inside the bar", b.left >= 0.dp)
            assertTrue("${names[i]} (right edge ${b.right}) ends inside ${root.width}", b.right <= root.width)
        }
        // The icons in a row, left to right, never over one another.
        val row = names.indices.sortedBy { boxes[it].left }
        for (k in 0 until row.lastIndex) assertTrue("${names[row[k]]} clear of ${names[row[k + 1]]}", boxes[row[k]].right <= boxes[row[k + 1]].left)
    }

    @Test fun aPlaylistsLengthShowsWholeAtPhoneWidth() {
        val p = CollectionPage(
            "PL_long", CollectionKind.PLAYLIST, "Everything", "Mira Vale", thumbnail = null, songs = emptyList(), secondSubtitle = "3 days, 1 hour, 16 minutes",
            playlistId = "PL_long", owned = true,
        )
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    HeaderDetails(p, centred = true, privacy = "UNLISTED", saved = null, onSaved = {})
                }
            }
        }
        val node = compose.onNodeWithTag("collectionLength").assertIsDisplayed()
        compose.onNodeWithText("3 days, 1 hour, 16 minutes").assertIsDisplayed()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        assertTrue(node.getUnclippedBoundsInRoot().right <= root.width)
        // Its own line, holding only the length (Robolectric's fake font metrics can't tell a cut line, so the line's own
        // node, its whole text and its place inside the page are what is checked).
        assertEquals(listOf("3 days, 1 hour, 16 minutes"), node.fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)!!.map { it.text })
    }

    @Test fun hoursAndMinutesChoiceConvertsDaysToHoursInPlaylistHeader() {
        val hoursOnly = com.prism.music.data.prefs.PlaylistLengthFormat.HOURS_AND_MINUTES
        val defaultFmt = com.prism.music.data.prefs.PlaylistLengthFormat.DAYS_AND_HOURS
        assertEquals("3 days, 1 hour, 16 minutes", com.prism.music.ui.screens.formatPlaylistLength("3 days, 1 hour, 16 minutes", defaultFmt))
        assertEquals("73 hr 16 min", com.prism.music.ui.screens.formatPlaylistLength("3 days, 1 hour, 16 minutes", hoursOnly))
        assertEquals("72 hr 57 min", com.prism.music.ui.screens.formatPlaylistLength("3 days, 57 minutes", hoursOnly))
        assertEquals("1,294 tracks · 73 hr 16 min", com.prism.music.ui.screens.formatPlaylistLength("1,294 tracks • 3 days, 1 hour, 16 minutes", hoursOnly))
        assertEquals("813 songs · 73 hr 16 min", com.prism.music.ui.screens.formatPlaylistLength("859 tracks • 3 days, 1 hour, 16 minutes", hoursOnly, playableCount = 813))
        assertEquals("1 view · 813 songs · 3 days, 57 minutes", com.prism.music.ui.screens.formatPlaylistLength("1 view • 1,294 tracks • 3 days, 57 minutes", defaultFmt, playableCount = 813))
        assertEquals("859 tracks · 3 days, 1 hour, 16 minutes", com.prism.music.ui.screens.formatPlaylistLength("859 tracks • 3 days, 1 hour, 16 minutes", defaultFmt, playableCount = 859))
        assertEquals("48 hr", com.prism.music.ui.screens.formatPlaylistLength("2 days", hoursOnly))
        assertEquals("3 hours, 12 minutes", com.prism.music.ui.screens.formatPlaylistLength("3 hours, 12 minutes", hoursOnly))

        val p = CollectionPage(
            "PL_long", CollectionKind.PLAYLIST, "Everything", "Mira Vale", thumbnail = null, songs = emptyList(), secondSubtitle = "3 days, 1 hour, 16 minutes",
            playlistId = "PL_long", owned = true,
        )
        compose.setContent {
            PrismTheme(AppSettings(library = com.prism.music.data.prefs.LibraryPrefs(playlistLength = hoursOnly)), artworkColor = null) {
                val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    HeaderDetails(p, centred = true, privacy = "UNLISTED", saved = null, onSaved = {})
                }
            }
        }
        compose.onNodeWithTag("collectionLength").assertIsDisplayed()
        compose.onNodeWithText("73 hr 16 min").assertIsDisplayed()
    }

    @Test fun aPlaylistRowShowsEachSongsLength() {
        val track = Song(
            "s1", "Tidewater", listOf(ArtistRef("Mira Vale")),
            album = com.prism.music.data.model.AlbumRef("al1", "Salt Air"),
            durationSec = 200,
        )
        showPage(CollectionType.PLAYLIST, page("PL_len", owned = false, songs = listOf(track)))
        compose.onNodeWithText("3:20", substring = true).assertIsDisplayed()
    }

    @Test fun playlistHeaderShowsPlayableCountWhenLoadedAndDiffers() {
        val s1 = song("s1", "Tidewater")
        val s2 = song("s2", "Low Light")
        val grayed = song("s3", "Gone").copy(unavailable = true)
        val p = CollectionPage(
            "PL_big", CollectionKind.PLAYLIST, "Everything", "Mira Vale", thumbnail = null,
            songs = listOf(s1, s2, grayed),
            secondSubtitle = "859 songs • 3 days, 1 hour, 16 minutes",
            playlistId = "PL_big",
        )
        showPage(CollectionType.PLAYLIST, p)
        compose.onNodeWithTag("collectionLength").assertIsDisplayed()
        compose.onNodeWithText("2 songs · 3 days, 1 hour, 16 minutes").assertIsDisplayed()
    }

    @Test fun playlistHeaderKeepsYouTubeCountWhileLoadingMore() {
        val s1 = song("s1", "Tidewater")
        val s2 = song("s2", "Low Light")
        val p = CollectionPage(
            "PL_loading", CollectionKind.PLAYLIST, "Everything", "Mira Vale", thumbnail = null,
            songs = listOf(s1, s2),
            secondSubtitle = "859 songs • 3 days, 1 hour, 16 minutes",
            continuation = "tok1",
            playlistId = "PL_loading",
        )
        val gate = kotlinx.coroutines.CompletableDeferred<com.prism.music.data.innertube.YouTubeMusic.PlaylistChunk>()
        val live = LiveCollection(p, c.scope, loadMore = { gate.await() })
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    CollectionContent(CollectionType.PLAYLIST, live, null, bottomPadding = 150.dp) {}
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("collectionLength").assertIsDisplayed()
        compose.onNodeWithText("859 songs · 3 days, 1 hour, 16 minutes").assertIsDisplayed()
        gate.cancel()
    }
}
