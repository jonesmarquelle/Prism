package com.prism.music.playback

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.local.LocalMusic
import com.prism.music.data.model.Song
import com.prism.music.data.SavedAlbum
import com.prism.music.data.SavedPlaylist
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.PlaylistItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reddit (1.8.8): "My library isn't showing up on Android Auto like it does in the app." The car's Library now has the
 * app's Albums and Artists, the YouTube playlists saved on the phone without an account, leaves out playlists hidden
 * from Library, and is told to read itself again when the library changes after it was opened.
 */
@RunWith(RobolectricTestRunner::class)
class AutoLibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()

    @Test fun libraryHasAlbumsArtistsAndSavedPlaylistsButNotHiddenOnes() {
        val c = app.container
        c.prismLibrary.saveAlbum(SavedAlbum("MPREsaved", "Saved album", "Album • Someone", savedAt = 1))
        c.library.albums.value = listOf(AlbumItem("MPREaccount", "Account album", "Album • Other", null))
        c.library.artists.value = listOf(ArtistItem("UCartist", "An artist", "Artist", null))
        c.prismLibrary.savePlaylist(SavedPlaylist("PLsavedHere", "Saved playlist", "Someone", savedAt = 1))
        c.library.playlists.value = listOf(PlaylistItem("VLPLsecret", "Secret", "", null), PlaylistItem("VLPLshown", "Shown", "", null))
        c.library.setHidden("VLPLsecret", true)
        val tree = MediaTree(c)

        val library = runBlocking { tree.children(MediaTree.LIBRARY) }.map { it.mediaId }
        assertTrue(library.toString(), MediaTree.ALBUMS in library && MediaTree.ARTISTS in library)
        assertTrue("saved on the phone, signed out: $library", "pl:PLsavedHere" in library)
        assertTrue(library.toString(), "pl:VLPLshown" in library)
        assertFalse("hidden from Library: $library", "pl:VLPLsecret" in library)

        val albums = runBlocking { tree.children(MediaTree.ALBUMS) }
        assertEquals(listOf("al:MPREsaved", "al:MPREaccount"), albums.map { it.mediaId })
        assertTrue(albums.all { it.mediaMetadata.isBrowsable == true })
        assertEquals(listOf("ar:UCartist"), runBlocking { tree.children(MediaTree.ARTISTS) }.map { it.mediaId })
    }

    @Test fun aChangeToTheLibraryTellsTheCar() {
        val c = app.container
        val tree = MediaTree(c)
        val told = CopyOnWriteArrayList<Pair<String, Int>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            tree.watchLibrary(scope, settle = 10) { id, n -> told += id to n }
            Thread.sleep(1_000)
            assertEquals("the lists as they were: nothing to tell", emptyList<Pair<String, Int>>(), told.toList())

            c.library.albums.value = listOf(AlbumItem("MPREnew", "New album", "Album", null))
            waitFor { told.any { it.first == MediaTree.ALBUMS } }
            assertEquals(MediaTree.ALBUMS to 1, told.first { it.first == MediaTree.ALBUMS })
            assertFalse("only the albums changed: $told", told.any { it.first == MediaTree.LIBRARY })

            c.library.playlists.value = listOf(PlaylistItem("VLPLlate", "Late", "", null))
            waitFor { told.any { it.first == MediaTree.LIBRARY } }

            // The same list again is no change.
            val before = told.size
            c.library.albums.value = listOf(AlbumItem("MPREnew", "New album", "Album", null))
            Thread.sleep(300)
            assertEquals(before, told.size)
        } finally {
            scope.cancel()
        }
    }

    /** Puts [songs] in the container's local music, as a scan would (`LocalMusic.publish` is private). */
    private fun hasLocalMusic(c: com.prism.music.AppContainer, songs: List<Song>) {
        val tracks = songs.map { LocalMusic.Track(it, Uri.parse("content://media/external/audio/media/1"), 1L, 1, 2020, 0L, "audio/mpeg", 1L) }
        val m = LocalMusic::class.java.getDeclaredMethod("publish", List::class.java).apply { isAccessible = true }
        m.invoke(c.localMusic, tracks)
    }

    /** I271: the music files on the phone are a "Local files" folder in the car's Library, only when there are some. */
    @Test fun libraryListsLocalFilesOnlyWhenThereIsLocalMusic() {
        val c = app.container
        val tree = MediaTree(c)
        assertFalse("no local music, no folder", runBlocking { tree.children(MediaTree.LIBRARY) }.any { it.mediaId == MediaTree.LOCAL })

        hasLocalMusic(c, listOf(Song("local:1", "First file"), Song("local:2", "Second file")))
        val library = runBlocking { tree.children(MediaTree.LIBRARY) }
        val local = library.first { it.mediaId == MediaTree.LOCAL }
        assertTrue(local.mediaMetadata.isBrowsable == true)
        val songs = runBlocking { tree.children(MediaTree.LOCAL) }.filter { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable != true }
        assertTrue(songs.toString(), songs.map { it.mediaId }.containsAll(listOf("local:1", "local:2")))
    }

    /** I262 (#791): the root is the usual four folders, or exactly the chosen ones in the chosen order; each has its own tile. */
    @Test fun theRootListsExactlyTheChosenFolders() = runBlocking {
        val c = app.container
        val tree = MediaTree(c)
        val usual = listOf(MediaTree.HOME, MediaTree.MADE_FOR_YOU, MediaTree.RECENT, MediaTree.LIBRARY)
        assertEquals(usual, tree.children(MediaTree.ROOT).map { it.mediaId })
        // Each has a tile of its own, not the plain playlist one (the car drew a white square for those).
        val tiles = tree.children(MediaTree.ROOT).map { item ->
            String(android.util.Base64.decode(item.mediaMetadata.artworkUri!!.lastPathSegment!!, android.util.Base64.URL_SAFE))
        }
        assertEquals(listOf("res:ic_auto_home", "res:ic_auto_foryou", "res:ic_auto_recent", "res:ic_auto_library"), tiles)

        // With Recent hidden: three folders.
        c.settings.setCarFolders("home,foryou,library")
        waitFor { c.settings.current.behavior.carFolders == "home,foryou,library" }
        assertEquals(listOf(MediaTree.HOME, MediaTree.MADE_FOR_YOU, MediaTree.LIBRARY), tree.children(MediaTree.ROOT).map { it.mediaId })

        // In the listener's order; an id that isn't a folder, and a repeat, are left out.
        c.settings.setCarFolders("library, nope,home,library")
        waitFor { c.settings.current.behavior.carFolders == "library, nope,home,library" }
        assertEquals(listOf(MediaTree.LIBRARY, MediaTree.HOME), tree.children(MediaTree.ROOT).map { it.mediaId })

        // Nothing usable chosen is the usual four, not an empty car.
        c.settings.setCarFolders("nope")
        waitFor { c.settings.current.behavior.carFolders == "nope" }
        assertEquals(usual, tree.children(MediaTree.ROOT).map { it.mediaId })
    }

    /** Makes the container's YouTube answer from [answer] (endpoint, request body text) as 200 JSON. */
    private fun youTubeAnswers(c: com.prism.music.AppContainer, answer: (String, String) -> String) {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            .also { org.robolectric.Shadows.shadowOf(it).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        org.robolectric.Shadows.shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        assertTrue("the test's phone is online", c.network.isOnline())
        val http = okhttp3.OkHttpClient.Builder().addInterceptor(okhttp3.Interceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.encodedPath.substringAfter("/youtubei/v1/", "")
            val text = if (endpoint.isEmpty()) "<html></html>" else answer(endpoint, okio.Buffer().also { req.body?.writeTo(it) }.readUtf8())
            okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("fake")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
        c.innerTube.javaClass.getDeclaredField("http").apply { isAccessible = true }.set(c.innerTube, http)
    }

    private fun songRow(id: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
        "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song $id"}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Band"}]}}}]}}"""

    /** I262 (#791): an artist in the car lists the Songs shelf's whole "See all" list (up to 200), not the page's 15 to 17. */
    @Test fun anArtistInTheCarListsTheWholeSongsList() = runBlocking {
        val c = app.container
        val onPage = (1..15).map { "s$it" }
        val whole = (1..60).map { "s$it" }
        youTubeAnswers(c) { _, body ->
            if ("VLPLtop" in body) {
                """{"contents":{"x":{"musicPlaylistShelfRenderer":{"contents":[${whole.joinToString(",") { songRow(it) }}]}}}}"""
            } else {
                """{"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Band"}]}}},
                  "contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"Songs"}]},
                  "contents":[${onPage.joinToString(",") { songRow(it) }}],
                  "bottomEndpoint":{"browseEndpoint":{"browseId":"VLPLtop"}}}}]}}}"""
            }
        }
        val songs = MediaTree(c).children("ar:UCband").filter { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable != true && !it.mediaId.contains(":") }
        assertEquals(whole, songs.map { it.mediaId })
    }

    /** Without a "See all" the car lists what the page shows, as before. */
    @Test fun anArtistWithoutSeeAllListsThePagesSongs() = runBlocking {
        val c = app.container
        youTubeAnswers(c) { _, _ ->
            """{"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Band"}]}}},
              "contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"Songs"}]},
              "contents":[${(1..15).joinToString(",") { songRow("s$it") }}]}}]}}}"""
        }
        val songs = MediaTree(c).children("ar:UCband").filter { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable != true && !it.mediaId.contains(":") }
        assertEquals(15, songs.size)
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!what()) {
            check(System.currentTimeMillis() < end) { "not told in time" }
            Thread.sleep(20)
        }
    }
}
