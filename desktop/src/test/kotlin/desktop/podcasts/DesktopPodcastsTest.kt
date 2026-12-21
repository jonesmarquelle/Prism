package desktop.podcasts

import com.prism.music.data.innertube.InnerTubeException
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Episode
import com.prism.music.data.model.PodcastItem
import com.prism.music.data.model.PodcastPage
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.podcast.EpisodeSearch
import com.prism.music.data.podcast.RssException
import com.prism.music.data.podcast.RssProblem
import com.prism.music.data.podcast.song
import desktop.player.Decoder
import desktop.player.PcmChunk
import desktop.player.PlayerState
import desktop.player.TestMedia
import desktop.player.Track
import desktop.player.TrackOpener
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Data-layer tests for Podcasts (B10): RSS feeds, episode progress, speed, opener, and YouTube source. */
class DesktopPodcastsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fakeClient(respond: (String) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain -> respond(chain.request().url.toString()) }
        .build()

    private fun xmlResponse(url: String, xml: String): Response = Response.Builder()
        .request(okhttp3.Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(xml.toResponseBody("application/rss+xml".toMediaType()))
        .build()

    private fun madeUpFeedXml(extraEpisode: Boolean = false): String = buildString {
        append(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
              <channel>
                <title>Made-Up Radio Hour</title>
                <description>Stories about fictional clocks and imaginary trains.</description>
                <itunes:author>Alex Example</itunes:author>
                <itunes:image href="https://example.invalid/cover.jpg" />
                <item>
                  <guid>ep-2</guid>
                  <title>The Brass Compass</title>
                  <description>Tracking a lost compass across a fictional harbor.</description>
                  <enclosure url="https://example.invalid/ep2.mp3" type="audio/mpeg" length="12345" />
                  <itunes:duration>42:10</itunes:duration>
                  <pubDate>Tue, 10 Nov 2026 10:00:00 GMT</pubDate>
                </item>
                <item>
                  <guid>ep-1</guid>
                  <title>Clockwork Dawn</title>
                  <description>How the village chimes were tuned.</description>
                  <enclosure url="https://example.invalid/ep1.mp3" type="audio/mpeg" length="9876" />
                  <itunes:duration>1800</itunes:duration>
                  <pubDate>Tue, 03 Nov 2026 10:00:00 GMT</pubDate>
                </item>
            """.trimIndent(),
        )
        if (extraEpisode) {
            append(
                """
                <item>
                  <guid>ep-3</guid>
                  <title>Signal Tower</title>
                  <description>Notes from the northern line.</description>
                  <enclosure url="https://example.invalid/ep3.mp3" type="audio/mpeg" length="15000" />
                  <itunes:duration>25:00</itunes:duration>
                  <pubDate>Tue, 17 Nov 2026 10:00:00 GMT</pubDate>
                </item>
                """.trimIndent(),
            )
        }
        append("\n  </channel>\n</rss>")
    }

    @Test
    fun rssFeedAddRefreshSearchAndRemovePersist() = runBlocking {
        var extra = false
        val feedClient = fakeClient { url -> xmlResponse(url, madeUpFeedXml(extra)) }
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None, feedClient = feedClient)

        val show = podcasts.rss.add("https://example.invalid/feed.xml")
        assertEquals("Made-Up Radio Hour", show.title)
        assertEquals("Alex Example", show.author)
        assertEquals(2, show.episodes.size)
        assertTrue(File(tmp.root, "library/rss-shows.json").isFile)

        val firstEp = show.episodes.first()
        assertEquals("https://example.invalid/ep2.mp3", podcasts.rss.audioUrl(firstEp.id))

        val episodes = show.episodes.map { Episode(it.song(show), date = null, description = it.description) }
        val found = EpisodeSearch.filter(episodes, "compass")
        assertEquals(listOf("The Brass Compass"), found.map { it.song.title })

        // Refresh picks up the newly published episode.
        extra = true
        val refreshed = podcasts.rss.refresh(show.id)!!
        assertEquals(3, refreshed.episodes.size)

        // Another instance reads the saved file back.
        val reloaded = DesktopPodcasts(tmp.root, PodcastSource.None, feedClient = feedClient)
        assertEquals(1, reloaded.rss.shows.value.size)
        assertEquals("Made-Up Radio Hour", reloaded.rss.show(show.id)?.title)

        // Removing deletes the show and returns its episode ids.
        val removedIds = reloaded.rss.remove(show.id)
        assertEquals(3, removedIds.size)
        assertTrue(reloaded.rss.shows.value.isEmpty())
    }

    @Test
    fun episodeTrackerSavesResumesAndMarksPlayed() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None)
        var clock = 1_000L
        val tracker = EpisodeTracker(podcasts.progress, everyMs = 5_000L, now = { clock })
        val ep = Song(id = "ep-100", title = "Made-up Episode", artists = listOf(ArtistRef("Host")), durationSec = 600, isEpisode = true)

        // Initial buffering at 0 should not overwrite anything.
        tracker.onState(PlayerState(queue = listOf(ep), index = 0, playing = false, buffering = true, positionMs = 0, durationMs = 600_000))
        assertEquals(0L, podcasts.resumeAt(ep))

        // Playing starts, then 6 seconds elapse -> progress is saved.
        tracker.onState(PlayerState(queue = listOf(ep), index = 0, playing = true, buffering = false, positionMs = 90_000, durationMs = 600_000))
        clock += 6_000L
        tracker.onState(PlayerState(queue = listOf(ep), index = 0, playing = true, buffering = false, positionMs = 96_000, durationMs = 600_000))
        assertEquals(96_000L, podcasts.resumeAt(ep))

        // Pausing saves immediately even before everyMs elapses.
        clock += 1_000L
        tracker.onState(PlayerState(queue = listOf(ep), index = 0, playing = false, buffering = false, positionMs = 120_000, durationMs = 600_000))
        assertEquals(120_000L, podcasts.resumeAt(ep))

        // Near the end (within 60s) marks it played and clears resume position.
        clock += 6_000L
        tracker.onState(PlayerState(queue = listOf(ep), index = 0, playing = true, buffering = false, positionMs = 560_000, durationMs = 600_000))
        assertEquals(0L, podcasts.resumeAt(ep))
        assertTrue(ep.id in podcasts.progress.played.value)
    }

    @Test
    fun episodeTrackerFlushSavesOnExitBeforeEveryMs() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None)
        var clock = 1_000L
        val tracker = EpisodeTracker(podcasts.progress, everyMs = 30_000L, now = { clock })
        val ep = Song(id = "ep-flush", title = "Flush Ep", artists = listOf(ArtistRef("Host")), durationSec = 600, isEpisode = true)
        tracker.onState(PlayerState(queue = listOf(ep), index = 0, playing = true, buffering = false, positionMs = 45_000, durationMs = 600_000))
        assertEquals(0L, podcasts.resumeAt(ep))
        tracker.flush()
        assertEquals(45_000L, podcasts.resumeAt(ep))
    }

    @Test
    fun rssGuardRejectsFileSchemeAndLoopbackHosts() = runBlocking {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None)
        for (bad in listOf("file:///C:/Windows/win.ini", "http://127.0.0.1/feed.xml", "https://localhost/feed.xml")) {
            var failed = false
            try { podcasts.rss.add(bad) } catch (_: com.prism.music.data.podcast.RssException) { failed = true }
            assertTrue("expected RssException for $bad", failed)
        }
    }

    @Test
    fun speedCyclesThroughPhoneOrderAndClamps() {
        val podcasts = DesktopPodcasts(tmp.root, PodcastSource.None)
        assertEquals(1f, podcasts.speed.value)
        assertEquals("1×", DesktopPodcasts.speedText(1f))
        assertEquals("1.25×", DesktopPodcasts.speedText(1.25f))

        val seen = mutableListOf<Float>()
        repeat(DesktopPodcasts.SPEEDS.size) {
            podcasts.nextSpeed()
            seen += podcasts.speed.value
        }
        assertEquals(listOf(1.25f, 1.5f, 1.75f, 2f, 0.75f, 1f), seen)

        podcasts.setSpeed(5f)
        assertEquals(2f, podcasts.speed.value)
        podcasts.setSpeed(0.1f)
        assertEquals(0.5f, podcasts.speed.value)
    }

    @Test
    fun homeAndSearchHandleSignedInCountryFallbackAndErrors() = runBlocking {
        val show = PodcastItem("MPSPP1", "Made-Up Show", "Host", null)
        val ep = Song(id = "vid1", title = "Made-Up Ep", artists = listOf(ArtistRef("Host")), durationSec = 300, isEpisode = true)
        val fakeSource = object : PodcastSource {
            var homeError: Throwable? = null
            override suspend fun home(): List<Shelf> {
                homeError?.let { throw it }
                return listOf(Shelf(title = "Popular", items = listOf(show)))
            }
            override suspend fun yourShows() = listOf(show)
            override suspend fun saved() = listOf(ep)
            override suspend fun show(id: String) = PodcastPage(id, show.title, ArtistRef("Host"), null, null, listOf(Episode(ep, null, null)), continuation = null, savedToLibrary = null)
            override suspend fun more(token: String, show: PodcastItem) = emptyList<Episode>() to null
            override suspend fun searchShows(query: String) = listOf(show)
            override suspend fun searchEpisodes(query: String) = listOf(ep)
        }
        val podcasts = DesktopPodcasts(tmp.root, fakeSource)

        val signedIn = podcasts.home(signedIn = true)
        assertEquals(1, signedIn.yourShows.size)
        assertEquals(1, signedIn.saved.size)
        assertEquals(1, signedIn.shelves.size)

        val signedOut = podcasts.home(signedIn = false)
        assertTrue(signedOut.yourShows.isEmpty())
        assertTrue(signedOut.saved.isEmpty())
        assertEquals(1, signedOut.shelves.size)

        // InnerTubeException (region without Podcasts page) does not throw even when signed out.
        fakeSource.homeError = InnerTubeException("not found", 404)
        val noRegion = podcasts.home(signedIn = false)
        assertTrue(noRegion.shelves.isEmpty())

        // Non-InnerTube network failure when nothing else is shown propagates.
        fakeSource.homeError = IOException("offline")
        try {
            podcasts.home(signedIn = false)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("offline", e.message)
        }

        val (foundShows, foundEps) = podcasts.search("made-up")
        assertEquals(listOf(show), foundShows)
        assertEquals(listOf(ep), foundEps)
    }

    @Test
    fun rssTrackOpenerOpensMp3AndDelegatesNormalSongs() {
        val mp3Bytes = TestMedia.chirpMp3().readBytes()
        val audioClient = fakeClient { url ->
            Response.Builder()
                .request(okhttp3.Request.Builder().url(url).build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Length", mp3Bytes.size.toString())
                .header("Accept-Ranges", "bytes")
                .body(mp3Bytes.toResponseBody("audio/mpeg".toMediaType()))
                .build()
        }
        var delegated: String? = null
        val songOpener = object : TrackOpener {
            override fun open(song: Song, startMs: Long, key: Long): Track {
                delegated = song.id
                return Track(key, object : Decoder {
                    override val sampleRate = 48000
                    override val channels = 2
                    override val codec = "opus"
                    override val durationFrames = 0L
                    override fun seek(frame: Long) {}
                    override fun read(): PcmChunk? = null
                    override fun close() {}
                }, "opus")
            }
        }
        val rssId = Song.RSS_PREFIX + "show1:ep1"
        val opener = RssTrackOpener(songOpener, { id -> if (id == rssId) "https://example.invalid/audio.mp3" else null }, audioClient)

        // Normal song delegates to songOpener.
        opener.open(Song(id = "abc123", title = "Song"), 0L, 1L).close()
        assertEquals("abc123", delegated)

        // Missing RSS episode throws EPISODE_GONE.
        try {
            opener.open(Song(id = Song.RSS_PREFIX + "gone:1", title = "Gone", isEpisode = true), 0L, 2L)
            fail("Expected RssException")
        } catch (e: RssException) {
            assertEquals(RssProblem.EPISODE_GONE, e.problem)
        }

        // Valid RSS MP3 opens through Mp3Decoder and decodes audio.
        val track = opener.open(Song(id = rssId, title = "Made-up RSS Ep", isEpisode = true), 1_000L, 3L)
        try {
            assertEquals("mp3", track.decoder.codec)
            assertNotNull(track.decoder.read())
        } finally {
            track.close()
        }
    }
}
