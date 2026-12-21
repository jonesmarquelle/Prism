package desktop.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.prism.music.data.db.SongTraitsEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.library.OwnLibrary
import desktop.podcasts.DesktopPodcasts
import desktop.podcasts.PodcastSource
import desktop.ui.PrismDesktopShell
import desktop.ui.components.SongActions
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SmartAndTagsUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private lateinit var own: OwnLibrary

    private val fastSong = Song("s-fast", "Made-Up Sprint", listOf(ArtistRef("Tempo Trio")), durationSec = 200)
    private val unmeasuredSong = Song("s-plain", "Made-Up Drift", listOf(ArtistRef("Quiet Duo")), durationSec = 210)

    @Before
    fun setup() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        own = OwnLibrary(tmp.root, db)
        val now = System.currentTimeMillis()
        runBlocking {
            db.write { r ->
                r.songs().upsert(fastSong.toEntity().copy(liked = true, likedAt = now))
                r.songs().upsert(unmeasuredSong.toEntity().copy(liked = true, likedAt = now))
                r.traits().put(SongTraitsEntity(fastSong.id, 132.0, true, null, "8A", null, 0.85f, true, now))
            }
        }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun smartEditorCreatesFastAndLikedAndViewerDisplaysSongs() {
        var savedId by mutableStateOf<String?>(null)

        rule.setContent {
            PrismDesktopTheme {
                val id = savedId
                if (id == null) {
                    SmartEditorDialog(
                        own = own,
                        listId = null,
                        currentSongId = null,
                        onSaved = { savedId = it },
                        onDismiss = {},
                    )
                } else {
                    SmartPlaylistScreen(
                        listId = id,
                        initialTitle = "",
                        own = own,
                        currentSongId = null,
                        songActions = SongActions.None,
                        onPlaySongs = { _, _ -> },
                        onNavigate = {},
                        onBack = {},
                    )
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("dialog_smart_editor").assertIsDisplayed()
        rule.onNodeWithTag("smart_starter_fast_liked").performClick()

        // Wait for live preview to compute match count and unmeasured note.
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("smart_unmeasured_note").performScrollTo().assertIsDisplayed(); true }.getOrDefault(false)
        }
        rule.onNodeWithTag("smart_save").performClick()

        rule.waitUntil(5_000) { savedId != null }
        assertNotNull(savedId)
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithText("Made-Up Sprint").assertIsDisplayed(); true }.getOrDefault(false)
        }
        rule.onNodeWithTag("smart_playlist_unmeasured").assertIsDisplayed()
    }

    @Test
    fun tagPickerAddsTagAndTagScreenListsSong() {
        var showTagPage by mutableStateOf(false)

        rule.setContent {
            PrismDesktopTheme {
                if (!showTagPage) {
                    TagPickerDialog(
                        own = own,
                        songs = listOf(fastSong),
                        title = fastSong.title,
                        onDismiss = { showTagPage = true },
                    )
                } else {
                    TagScreen(
                        tag = "late night",
                        own = own,
                        songActions = SongActions.None,
                        onPlaySongs = { _, _ -> },
                        onNavigate = {},
                        onBack = {},
                    )
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("dialog_tag_picker").assertIsDisplayed()
        rule.onNodeWithTag("tag_new_input").performTextInput("late night")
        rule.onNodeWithTag("tag_add_confirm").performClick()

        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithTag("tag_chip_late night").assertIsDisplayed(); true }.getOrDefault(false)
        }
        assertEquals(listOf("late night"), runBlocking { own.tagsOf(fastSong.id).first() })

        showTagPage = true
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithText("Made-Up Sprint").assertIsDisplayed(); true }.getOrDefault(false)
        }
    }

    @Test
    fun shellWiresPodcastsAndSmartEditorFromLibrary() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None)
        val nav = DesktopNavigator(Route.Library)
        val player = FakePlayer()

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = SearchSource { SearchSections() },
                    navigator = nav,
                    podcasts = podcasts,
                    ownLibrary = own,
                )
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("library_podcasts").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_podcasts").assertIsDisplayed()

        nav.back()
        rule.waitForIdle()
        rule.onNodeWithTag("library_new_smart").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("dialog_smart_editor").assertIsDisplayed()
    }
}
