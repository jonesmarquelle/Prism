package com.prism.music

import com.prism.music.data.imports.LibraryJob
import com.prism.music.data.imports.ParsedLibrary
import com.prism.music.data.imports.SpotifyLink
import com.prism.music.data.spotify.SpotifyTrack
import com.prism.music.data.spotify.SpotifyWeb
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Importing a public Spotify playlist by link ([SpotifyLink]): URL/URI parsing, the embed page's first 100 songs, a
 * longer playlist marked as cut (or read in full with the listener's own session), the embed's anonymous token never
 * read or used, private/empty error handling, links shared or opened in Prism (#800), and idempotent LibraryJob merge.
 * All offline: fake HTTP clients, no network.
 */
class SpotifyLinkTest {

    private fun fakeClient(handler: (Request, String?) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }
                handler(req, body)
            })
            .build()

    private fun response(req: Request, code: Int, body: String, mediaType: String = "application/json", finalUrl: String? = null): Response {
        val effectiveReq = if (finalUrl != null) req.newBuilder().url(finalUrl).build() else req
        return Response.Builder()
            .request(effectiveReq)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .body(body.toResponseBody(mediaType.toMediaType()))
            .build()
    }

    private fun embedHtml(
        id: String,
        name: String,
        tracks: List<Triple<String, String, String>>,
        token: String? = "anon-token-1",
        cover: String? = "https://mosaic.scdn.co/300/$id",
    ): String {
        val listJson = tracks.joinToString(",") { (tid, title, subtitle) ->
            """{"uri":"spotify:track:$tid","title":"$title","subtitle":"$subtitle","duration":210000,"entityType":"track"}"""
        }
        val coverJson = if (cover != null) """"coverArt":{"sources":[{"url":"$cover","width":300,"height":300}]},""" else ""
        val sessJson = if (token != null) """"session":{"accessToken":"$token","isAnonymous":true}""" else ""
        return """
            <html><head></head><body>
            <script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"state":{
              "data":{"entity":{"type":"playlist","id":"$id","name":"$name",$coverJson"trackList":[$listJson]}},
              "settings":{$sessJson}
            }}}}
            </script></body></html>
        """.trimIndent()
    }

    // ---- Parsing & Share-sheet extraction

    @Test fun parsesAllPublicSpotifyPlaylistUrlAndUriVariants() {
        val id = "6WGDupG57XBcAsCSxYEOfT"
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("https://open.spotify.com/playlist/$id?si=6d5f1929"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("https://open.spotify.com/intl-it/playlist/$id"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("https://open.spotify.com/embed/playlist/$id"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("https://open.spotify.com/user/someone/playlist/$id?si=abc"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("https://play.spotify.com/playlist/$id"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("open.spotify.com/playlist/$id"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("spotify:playlist:$id"))
        assertEquals(SpotifyLink.Ref(id, false), SpotifyLink.parse("spotify:user:alice:playlist:$id"))
        assertEquals(SpotifyLink.Ref(id, true), SpotifyLink.parse("https://open.spotify.com/playlist/$id?si=abc&pt=secret123"))
    }

    @Test fun rejectsNonPlaylistUrlsAndFindsLinksInsideSharedMessages() {
        assertNull(SpotifyLink.parse("https://open.spotify.com/track/3sK8wGT43QFpWrvNQsrQya"))
        assertNull(SpotifyLink.parse("https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"))
        assertNull(SpotifyLink.parse("https://evil.example/playlist/6WGDupG57XBcAsCSxYEOfT"))
        assertNull(SpotifyLink.parse("https://music.youtube.com/playlist?list=PL123"))
        assertNull(SpotifyLink.parse("not a link at all"))

        assertTrue(SpotifyLink.isShortLink("https://spotify.link/abc123XYZ"))
        assertTrue(SpotifyLink.isShortLink("https://spoti.fi/3AbCdEf"))
        assertFalse(SpotifyLink.isShortLink("https://spotify.link/"))
        assertFalse(SpotifyLink.isShortLink("https://evil.spotify.link/abc"))

        assertEquals(
            "https://open.spotify.com/playlist/5siKKcOnuhWQdX4RHe3Zbb?si=22b",
            SpotifyLink.findIn("Check out this playlist: https://open.spotify.com/playlist/5siKKcOnuhWQdX4RHe3Zbb?si=22b."),
        )
        assertEquals(
            "https://spotify.link/xyz987",
            SpotifyLink.findIn("Listen here https://spotify.link/xyz987"),
        )
        assertNull(SpotifyLink.findIn("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    // ---- Fetching: the embed's songs only, the token never taken

    private fun hugeEmbed(id: String, n: Int) = (1..n).map { i ->
        if (i == 1) Triple("t1", "EARFQUAKE", "Tyler, The Creator,\u00a0Playboi Carti") else Triple("t$i", "Track $i", "Artist $i")
    }.let { embedHtml(id, "Huge List", it) }

    /** A client that fails the test on anything but the embed page, and on any request carrying a token. */
    private fun embedOnlyClient(id: String, html: String, seen: MutableList<Request> = mutableListOf()) = fakeClient { req, _ ->
        seen += req
        assertEquals("only the embed page is asked for", "https://open.spotify.com/embed/playlist/$id", req.url.toString())
        assertNull("no token is sent", req.header("Authorization"))
        response(req, 200, html, "text/html")
    }

    @Test fun aLongPlaylistReadsTheEmbedsFirst100SongsAndIsMarkedAsCutWithoutUsingTheToken() = runBlocking {
        val id = "5siKKcOnuhWQdX4RHe3Zbb"
        val seen = mutableListOf<Request>()
        val outcome = SpotifyLink.fetch("https://open.spotify.com/playlist/$id", embedOnlyClient(id, hugeEmbed(id, 100), seen))

        val loaded = outcome as SpotifyLink.Outcome.Loaded
        assertTrue("100 songs from the embed signal a cut", loaded.truncated)
        assertEquals(100, loaded.tracks.size)
        assertEquals(SpotifyLink.EMBED_CAP, loaded.tracks.size)
        assertEquals(listOf("Tyler, The Creator", "Playboi Carti"), loaded.tracks.first().artists)
        assertEquals("Tyler, The Creator", loaded.playlist.tracks.first().artist)
        assertEquals(1, seen.size)
    }

    @Test fun theEmbedsAnonymousTokenIsNeverReadOrSent() {
        val id = "6WGDupG57XBcAsCSxYEOfT"
        // The page offers a token (embedHtml's default); the parse result has nowhere to keep it.
        val embed = SpotifyLink.parseEmbed(embedHtml(id, "P", listOf(Triple("t1", "Song", "Artist")), token = "anon-token-1"), id)!!
        assertEquals(listOf("Song"), embed.tracks.map { it.title })
        assertFalse(embed.toString().contains("anon-token-1"))
    }

    @Test fun aShortPlaylistIsNotCutAndTheFullReadIsNotAsked() = runBlocking {
        val id = "6WGDupG57XBcAsCSxYEOfT"
        var asked = false
        val outcome = SpotifyLink.fetch(
            "https://open.spotify.com/playlist/$id",
            embedOnlyClient(id, embedHtml(id, "Small", listOf(Triple("t1", "Africa", "TOTO")))),
            fullRead = { asked = true; null },
        ) as SpotifyLink.Outcome.Loaded
        assertFalse(outcome.truncated)
        assertFalse(asked)
    }

    @Test fun signedInTheListenersOwnSessionReadsTheWholePlaylist() = runBlocking {
        val id = "5siKKcOnuhWQdX4RHe3Zbb"
        val whole = (1..250).map { SpotifyTrack("spotify:track:w$it", "Song $it", listOf("Artist $it"), "Album $it", 1_000L) }
        var askedId: String? = null
        val outcome = SpotifyLink.fetch(
            "https://open.spotify.com/playlist/$id",
            embedOnlyClient(id, hugeEmbed(id, 100)),
            fullRead = { askedId = it; whole },
        ) as SpotifyLink.Outcome.Loaded
        assertEquals(id, askedId)
        assertEquals(250, outcome.tracks.size)
        assertEquals("Album 250", outcome.playlist.tracks.last().album)
        assertFalse(outcome.truncated)
    }

    @Test fun whenTheOwnSessionReadFailsTheEmbedsSongsStayAndAreMarkedCut() = runBlocking {
        val id = "5siKKcOnuhWQdX4RHe3Zbb"
        for (read in listOf<suspend (String) -> List<SpotifyTrack>?>({ null }, { throw IllegalStateException("revoked") }, { emptyList() })) {
            val outcome = SpotifyLink.fetch("https://open.spotify.com/playlist/$id", embedOnlyClient(id, hugeEmbed(id, 100)), fullRead = read)
                as SpotifyLink.Outcome.Loaded
            assertEquals(100, outcome.tracks.size)
            assertTrue(outcome.truncated)
        }
    }

    @Test fun theRequestSendsTheBrowserAgentPrismAlreadyUsesNothingCustom() = runBlocking {
        val id = "6WGDupG57XBcAsCSxYEOfT"
        val seen = mutableListOf<Request>()
        SpotifyLink.fetch("https://open.spotify.com/playlist/$id", embedOnlyClient(id, embedHtml(id, "P", listOf(Triple("t1", "S", "A"))), seen))
        val ua = seen.single().header("User-Agent").orEmpty()
        assertTrue(ua.startsWith("Mozilla/5.0"))
        assertFalse(ua.contains("prism", ignoreCase = true))
    }

    // ---- Shared or opened in Prism (#800)

    @Test fun playlistLinksSharedOrOpenedGoToImportAndTrackAndAlbumLinksDoNot() {
        val id = "5siKKcOnuhWQdX4RHe3Zbb"
        val view = "android.intent.action.VIEW"
        val send = "android.intent.action.SEND"
        // Opened with Prism.
        assertEquals("https://open.spotify.com/playlist/$id?si=1", SpotifyLink.inIntent(view, null, "https://open.spotify.com/playlist/$id?si=1"))
        assertEquals("https://open.spotify.com/intl-de/playlist/$id", SpotifyLink.inIntent(view, null, "https://open.spotify.com/intl-de/playlist/$id"))
        assertNull(SpotifyLink.inIntent(view, null, "https://open.spotify.com/track/3sK8wGT43QFpWrvNQsrQya"))
        assertNull(SpotifyLink.inIntent(view, null, "https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"))
        assertNull(SpotifyLink.inIntent(view, null, null))
        // Shared to Prism, alone or inside a message; a short link too.
        assertEquals("https://open.spotify.com/playlist/$id", SpotifyLink.inIntent(send, "Listen: https://open.spotify.com/playlist/$id", null))
        assertEquals("https://spotify.link/xyz987", SpotifyLink.inIntent(send, "https://spotify.link/xyz987", null))
        assertNull(SpotifyLink.inIntent(send, "https://open.spotify.com/track/3sK8wGT43QFpWrvNQsrQya", null))
        assertNull(SpotifyLink.inIntent(send, "https://music.youtube.com/watch?v=dQw4w9WgXcQ", null))
        assertNull(SpotifyLink.inIntent("android.intent.action.MAIN", "https://open.spotify.com/playlist/$id", "https://open.spotify.com/playlist/$id"))
    }

    @Test fun privateOrMissingPlaylistReturnsNotFoundOrPrivate() = runBlocking {
        val id = "4TvpjP8Y04QyIUIl9go6Ux"
        val errorPage = """<html><body><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"status":404}}}</script></body></html>"""
        val client = fakeClient { req, _ -> response(req, 200, errorPage, "text/html") }

        val outcome = SpotifyLink.fetch(
            rawInput = "https://open.spotify.com/playlist/$id?si=abc&pt=secretToken",
            http = client,
        )

        assertEquals(SpotifyLink.Outcome.Error.NotFoundOrPrivate(hadPrivateToken = true), outcome)
    }

    @Test fun resolvesSpotifyShortLinkToPlaylistAndRejectsNonSpotifyRedirect() = runBlocking {
        val id = "5siKKcOnuhWQdX4RHe3Zbb"
        val okClient = fakeClient { req, _ ->
            when (req.url.toString()) {
                "https://spotify.link/abc123" ->
                    response(req, 200, "", "text/html", finalUrl = "https://open.spotify.com/playlist/$id?si=xyz")
                "https://open.spotify.com/embed/playlist/$id" ->
                    response(req, 200, embedHtml(id, "Short Linked", listOf(Triple("t1", "Creep", "Radiohead"))), "text/html")
                else -> response(req, 404, "")
            }
        }
        val ok = SpotifyLink.fetch("https://spotify.link/abc123", okClient)
        assertTrue(ok is SpotifyLink.Outcome.Loaded)
        assertEquals("Short Linked", (ok as SpotifyLink.Outcome.Loaded).playlist.name)

        val badClient = fakeClient { req, _ ->
            response(req, 200, "", "text/html", finalUrl = "https://example.com/playlist/$id")
        }
        val bad = SpotifyLink.fetch("https://spotify.link/evil", badClient)
        assertEquals(SpotifyLink.Outcome.Error.BadLink, bad)
    }

    @Test fun importingTheSamePlaylistLinkTwiceAddsOnlyNewSongsInLibraryJob() = runBlocking {
        val id = "5siKKcOnuhWQdX4RHe3Zbb"
        val client1 = fakeClient { req, _ ->
            response(req, 200, embedHtml(id, "Mountain", listOf(Triple("t1", "Africa", "TOTO"))), "text/html")
        }
        val first = SpotifyLink.fetch("https://open.spotify.com/playlist/$id", client1) as SpotifyLink.Outcome.Loaded

        val choice = LibraryJob.LibraryChoice(liked = false, playlists = true, albums = false, artists = false)
        val job1 = LibraryJob().plus(ParsedLibrary(playlists = listOf(first.playlist)), choice)
        assertEquals(1, job1.playlists.size)
        assertEquals("spotify:playlist:$id", job1.playlists.single().uri)

        // Same link again, unchanged -> nothing new.
        val sameNews = job1.news(ParsedLibrary(playlists = listOf(first.playlist)))
        assertEquals(0, sameNews.playlists)
        assertEquals(0, sameNews.playlistSongs)

        // Same link later, renamed and with one new track -> tops up the same playlist by URI.
        val client2 = fakeClient { req, _ ->
            response(
                req, 200,
                embedHtml(id, "Mountain (Renamed)", listOf(Triple("t1", "Africa", "TOTO"), Triple("t2", "Creep", "Radiohead"))),
                "text/html",
            )
        }
        val second = SpotifyLink.fetch("https://open.spotify.com/playlist/$id", client2) as SpotifyLink.Outcome.Loaded
        val grownNews = job1.news(ParsedLibrary(playlists = listOf(second.playlist)))
        assertEquals(0, grownNews.playlists)
        assertEquals(1, grownNews.playlistSongs)

        val job2 = job1.plus(ParsedLibrary(playlists = listOf(second.playlist)), choice)
        assertEquals(1, job2.playlists.size)
        assertEquals("Mountain (Renamed)", job2.playlists.single().name)
        assertEquals(2, job2.playlists.single().keys.size)
    }
}
