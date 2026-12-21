package desktop.ui.screens

import android.content.FilePrefs
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.innertube.Parser
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LibraryTile
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.SpotifyTokens
import desktop.data.DesktopDatabase
import desktop.data.DesktopUploads
import desktop.data.EmptyMusicSource
import desktop.data.LibraryData
import desktop.data.MusicSource
import desktop.data.UploadsRemote
import desktop.services.SealedPrefs
import desktop.signin.Protector
import desktop.spotify.DesktopSpotify
import desktop.test.TestSettings
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * UI tests for Uploads (B9) and Spotify playlists in Library + shell playlist routing (B6),
 * all driven by fakes (no real network calls, no real tokens or cookies).
 */
@OptIn(ExperimentalTestApi::class)
class SpotifyAndUploadsUiTest {
    @get:Rule val rule = createComposeRule()

    private val dir: File = Files.createTempDirectory("spotify-uploads-ui-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private class FakeUploadsRemote(
        var songs: MutableList<Song> = mutableListOf(),
        var entities: MutableMap<String, String> = mutableMapOf(),
        var albums: List<AlbumItem> = emptyList(),
        var artists: List<ArtistItem> = emptyList(),
        /** How long the albums take to come, as over a network. */
        private val albumsDelayMs: Long = 0,
    ) : UploadsRemote {
        val deleted = CopyOnWriteArrayList<String>()
        val uploaded = CopyOnWriteArrayList<String>()

        override suspend fun songsPage(token: String?) = Parser.UploadRows(songs.toList(), songs.size, null, entities.toMap())
        override suspend fun albums(): Parser.UploadRows<AlbumItem> {
            if (albumsDelayMs > 0) kotlinx.coroutines.delay(albumsDelayMs)
            return Parser.UploadRows(albums, albums.size, null)
        }
        override suspend fun artists() = Parser.UploadRows(artists, artists.size, null)
        override suspend fun delete(entityId: String) {
            deleted += entityId
            val songId = entities.entries.firstOrNull { it.value == entityId }?.key
            if (songId != null) songs.removeAll { it.id == songId }
        }
        override suspend fun upload(fileName: String, size: Long, body: RequestBody) {
            uploaded += fileName
        }
    }

    private class LibraryOnlySource(private val library: LibraryData = LibraryData()) : MusicSource by EmptyMusicSource {
        override suspend fun library(): LibraryData = library
    }

    private fun waitFor(tag: String) = rule.waitUntil(15_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun uploadsScreenSignedOutPromptsSignIn() {
        val remote = FakeUploadsRemote()
        val uploads = DesktopUploads(remote, FilePrefs(File(dir, "u1.json")), File(dir, "k1.json"), account = { null })
        var signInClicked = false
        rule.setContent {
            PrismDesktopTheme(darkTheme = true) {
                UploadsScreen(
                    uploads = uploads, isLoggedIn = false, onPlaySongs = { _, _ -> }, onNavigate = {},
                    pickFile = { null }, onSignIn = { signInClicked = true },
                )
            }
        }
        waitFor("uploads_signed_out")
        rule.onNodeWithTag("uploads_sign_in").performClick()
        assertTrue(signInClicked)
    }

    /**
     * 14 Dec: the screen's first load ran in an effect keyed on the load's own state, so the load's "Loading" or "Ready"
     * restarted the effect and cancelled the load: the songs' first page showed, and albums still on their way never came.
     */
    @Test
    fun albumsStillOnTheirWayArriveAfterTheSongsShow() {
        val song = Song("u_song_1", "Morning Tape", listOf(ArtistRef("Home Band", "ar_home")), durationSec = 185)
        val remote = FakeUploadsRemote(
            songs = mutableListOf(song), entities = mutableMapOf("u_song_1" to "ent_1"),
            albums = listOf(AlbumItem("alb_up", "Cassette Tapes", "Home Band", null)), albumsDelayMs = 500,
        )
        val uploads = DesktopUploads(remote, FilePrefs(File(dir, "u3.json")), File(dir, "k3.json"), account = { "0|sync" })
        rule.setContent {
            PrismDesktopTheme(darkTheme = true) {
                UploadsScreen(uploads = uploads, isLoggedIn = true, onPlaySongs = { _, _ -> }, onNavigate = {}, pickFile = { null })
            }
        }
        waitFor(UploadsTags.song("u_song_1"))
        rule.onNodeWithTag(UploadsTags.tab(UploadsTab.ALBUMS)).performClick()
        waitFor(UploadsTags.item("alb_up"))
    }

    @Test
    fun uploadsScreenListsTabsPlaysUploadsAndDeletesWithConfirmation() {
        val songA = Song("u_song_1", "Morning Tape", listOf(ArtistRef("Home Band", "ar_home")), durationSec = 185)
        val songB = Song("u_song_2", "Attic Demo", listOf(ArtistRef("Home Band", "ar_home")), durationSec = 210)
        val remote = FakeUploadsRemote(
            songs = mutableListOf(songA, songB),
            entities = mutableMapOf("u_song_1" to "ent_1", "u_song_2" to "ent_2"),
            albums = listOf(AlbumItem("alb_up", "Cassette Tapes", "Home Band", null)),
            artists = listOf(ArtistItem("ar_up", "Home Band", "2 songs", null)),
        )
        val uploads = DesktopUploads(remote, FilePrefs(File(dir, "u2.json")), File(dir, "k2.json"), account = { "0|sync" })
        val mp3 = File(dir, "fresh-demo.mp3").apply { writeBytes(ByteArray(128) { 1 }) }
        var played: Pair<List<Song>, Int>? = null
        val navigated = mutableListOf<Route>()

        rule.setContent {
            PrismDesktopTheme(darkTheme = true) {
                UploadsScreen(
                    uploads = uploads,
                    isLoggedIn = true,
                    onPlaySongs = { list, idx -> played = list to idx },
                    onNavigate = { navigated += it },
                    pickFile = { mp3 },
                )
            }
        }

        // Songs tab loads and plays
        waitFor(UploadsTags.song("u_song_1"))
        rule.onNodeWithTag(UploadsTags.PLAY).performClick()
        assertEquals(listOf(songA, songB) to 0, played)

        // Upload a file via file picker
        rule.onNodeWithTag(UploadsTags.UPLOAD).performClick()
        waitFor(UploadsTags.MESSAGE)
        assertEquals(listOf("fresh-demo.mp3"), remote.uploaded)
        rule.onNodeWithText("fresh-demo.mp3", substring = true).assertIsDisplayed()

        // Delete with confirmation
        rule.onNodeWithTag(UploadsTags.delete("u_song_1")).performClick()
        waitFor(UploadsTags.DELETE_YES)
        rule.onNodeWithTag(UploadsTags.DELETE_YES).performClick()
        rule.waitUntil(15_000) { remote.deleted == listOf("ent_1") }
        rule.waitUntil(15_000) { rule.onAllNodesWithTag(UploadsTags.song("u_song_1")).fetchSemanticsNodes().isEmpty() }

        // Albums & Artists tabs navigate
        rule.onNodeWithTag(UploadsTags.tab(UploadsTab.ALBUMS)).performClick()
        waitFor(UploadsTags.item("alb_up"))
        rule.onNodeWithTag(UploadsTags.item("alb_up")).performClick()
        assertEquals(Route.Album("alb_up", "Cassette Tapes"), navigated.last())

        rule.onNodeWithTag(UploadsTags.tab(UploadsTab.ARTISTS)).performClick()
        waitFor(UploadsTags.item("ar_up"))
        rule.onNodeWithTag(UploadsTags.item("ar_up")).performClick()
        assertEquals(Route.Artist("ar_up", "Home Band"), navigated.last())
    }

    @Test
    fun libraryShowsUploadsTileOnlyWhenAccountHasUploadsAndNavigates() {
        val repo = TestSettings.fresh()
        val remote = FakeUploadsRemote(
            songs = mutableListOf(Song("u1", "Demo Track", listOf(ArtistRef("Artist")), durationSec = 100)),
            entities = mutableMapOf("u1" to "e1"),
        )
        val uploads = DesktopUploads(
            remote = remote,
            prefs = FilePrefs(File(dir, "u3.json")),
            keptFile = File(dir, "k3.json"),
            account = { "0|sync" },
            onFirstFound = {
                val cur = repo.current.library.tiles
                if (LibraryTile.UPLOADS !in cur) repo.setLibraryTiles(cur + LibraryTile.UPLOADS)
            },
        )
        val navigated = mutableListOf<Route>()

        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                LibraryScreen(
                    isLoggedIn = true,
                    musicSource = LibraryOnlySource(LibraryData(playlists = listOf(PlaylistItem("p1", "My List", "", null)))),
                    onPlaySongs = { _, _ -> },
                    onNavigate = { navigated += it },
                    extras = LibraryExtras(uploads = uploads),
                )
            }
        }

        // check() runs on load, finds uploads, adds the tile via onFirstFound, and Library shows it.
        waitFor("library_tile_uploads")
        rule.onNodeWithTag("library_tile_uploads").performScrollTo().performClick()
        assertEquals(Route.Uploads, navigated.last())
    }

    @Test
    fun libraryListsSpotifyPlaylistAndShellOpensAndPlaysIt() {
        val db = DesktopDatabase.open(File(dir, "shell-spotify.db"))
        try {
            val protector = object : Protector {
                override fun protect(plain: ByteArray) = plain
                override fun unprotect(sealed: ByteArray) = sealed
            }
            val store = SpotifyStore(
                SealedPrefs(File(dir, "accounts/spotify_auth.bin"), protector),
                FilePrefs(File(dir, "prefs/spotify.json")),
                DesktopSpotify.PlainBox,
            ).apply {
                clientId = "0123456789abcdef0123456789abcdef"
                saveTokens(SpotifyTokens("ACCESS-shell", "REFRESH-shell", System.currentTimeMillis() + 3_600_000L, "playlist-read-private"))
                userId = "mina"
                userName = "Mina"
            }
            val trackJson = """{"type":"track","uri":"spotify:track:Lanterns","name":"Paper Lanterns","duration_ms":200000,"explicit":false,"is_local":false,"external_ids":{"isrc":"XX1"},"artists":[{"name":"Velvet Orchard"}],"album":{"name":"Orchard","images":[]}}"""
            val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                val p = chain.request().url.encodedPath
                val body = when (p) {
                    "/v1/me/playlists" -> """{"next":null,"total":1,"items":[{"id":"plSpot","name":"Night Train","owner":{"id":"mina","display_name":"Mina"},"collaborative":false,"snapshot_id":"sn1","tracks":{"total":1},"images":[],"description":"late ride"}]}"""
                    "/v1/playlists/plSpot/items" -> """{"next":null,"total":1,"items":[{"is_local":false,"item":$trackJson}]}"""
                    "/v1/playlists/plSpot" -> """{"snapshot_id":"sn1","name":"Night Train","description":"late ride"}"""
                    else -> "{}"
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }).build()
            val spotify = DesktopSpotify(
                store = store,
                http = http,
                dir = File(dir, "spotify-shell"),
                database = { db.db },
                importer = HistoryImporter(db),
                search = { emptyList() },
                scope = scope,
                openBrowser = { true },
                port = 0,
                apiPause = {},
                matchPause = {},
                matchForTest = { t -> Song("yt_lanterns", t.title, listOf(ArtistRef(t.artist)), durationSec = 200) },
            )
            runBlocking { spotify.setPlaylists(true).join() }
            assertEquals(1, spotify.shown.value.size)
            val shelfId = spotify.shown.value.first().item.id

            val player = FakePlayer()
            val navigator = DesktopNavigator(Route.Library)
            rule.setContent {
                PrismDesktopTheme(darkTheme = true) {
                    PrismDesktopShell(
                        player = player,
                        searchSource = SearchSource { SearchSections() },
                        musicSource = LibraryOnlySource(),
                        navigator = navigator,
                        isLoggedIn = true,
                        libraryExtras = LibraryExtras(spotify = spotify),
                    )
                }
            }

            // Spotify playlist appears in Library
            waitFor("library_playlists_item_$shelfId")
            rule.onNodeWithTag("library_playlists_item_$shelfId").performScrollTo().performClick()

            // Shell routes it to LocalPlaylistScreen with its matched YouTube Music song
            waitFor("screen_playlist")
            waitForText("Night Train")
            waitForText("Paper Lanterns")
            rule.onNodeWithTag("playlist_play").performClick()
            assertEquals("yt_lanterns", player.state.value.current?.id)
        } finally {
            db.close()
        }
    }
}
