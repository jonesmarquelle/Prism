package com.prism.music

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prism.music.data.model.Song
import com.prism.music.data.podcast.RssException
import com.prism.music.data.podcast.RssFeed
import com.prism.music.data.podcast.RssGuard
import com.prism.music.data.podcast.RssOrSongSource
import com.prism.music.data.podcast.RssPodcasts
import com.prism.music.data.podcast.RssProblem
import com.prism.music.data.podcast.rssVideoDataSourceFactory
import com.prism.music.data.podcast.song
import com.prism.music.playback.PrismMediaSourceFactory
import com.prism.music.playback.toMediaItem
import com.prism.music.playback.videoModeId
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/** I307b (1.8.9.6): feeds that publish video. Their episodes are kept, play their sound first, and show the picture on request. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class RssVideoTest {
    private val base = "https://pod.example.com/feed.xml".toHttpUrl()
    private fun parse(xml: String) = RssFeed.parse(ByteArrayInputStream(xml.toByteArray()), base)

    private val videoFeed = """<rss><channel><title>Vlog</title>
        <item><title>Typed video</title><guid>a</guid><enclosure url="https://cdn.example.com/a.mp4" type="video/mp4"/></item>
        <item><title>Named video</title><guid>b</guid><enclosure url="https://cdn.example.com/b.m4v"/></item>
        <item><title>A mov</title><guid>c</guid><enclosure url="https://cdn.example.com/c.mov" type="application/octet-stream"/></item>
        <item><title>Both</title><guid>d</guid>
          <enclosure url="https://cdn.example.com/d.mp4" type="video/mp4"/>
          <enclosure url="https://cdn.example.com/d.mp3" type="audio/mpeg"/></item>
        <item><title>Sound only</title><guid>e</guid><enclosure url="https://cdn.example.com/e.mp3" type="audio/mpeg"/></item>
        </channel></rss>"""

    @Test fun aVideoFeedKeepsItsEpisodesMarkedWithVideo() {
        val items = parse(videoFeed).items
        assertEquals(5, items.size)
        assertEquals("https://cdn.example.com/a.mp4", items[0].videoUrl)
        assertEquals("https://cdn.example.com/b.m4v", items[1].videoUrl)
        assertEquals("https://cdn.example.com/c.mov", items[2].videoUrl)
        // Only a video file: its sound is what plays by default.
        assertEquals("https://cdn.example.com/a.mp4", items[0].audioUrl)
        assertNull(items[4].videoUrl)
    }

    @Test fun anItemWithBothKeepsTheAudioAsItsSoundAndTheVideoAsItsPicture() {
        val both = parse(videoFeed).items[3]
        assertEquals("https://cdn.example.com/d.mp3", both.audioUrl)
        assertEquals("https://cdn.example.com/d.mp4", both.videoUrl)
        // The order the feed lists them in doesn't change that.
        val flipped = parse(
            videoFeed.replace("""<enclosure url="https://cdn.example.com/d.mp4" type="video/mp4"/>""", "").replace(
                """<enclosure url="https://cdn.example.com/d.mp3" type="audio/mpeg"/>""",
                """<enclosure url="https://cdn.example.com/d.mp3" type="audio/mpeg"/><enclosure url="https://cdn.example.com/d.mp4" type="video/mp4"/>""",
            ),
        ).items[3]
        assertEquals("https://cdn.example.com/d.mp3", flipped.audioUrl)
        assertEquals("https://cdn.example.com/d.mp4", flipped.videoUrl)
    }

    @Test fun streamingPlaylistsAndOtherFilesAreStillNotVideos() {
        assertFalse(RssFeed.isVideo("video/mp4", "https://x/y.m3u8"))
        assertFalse(RssFeed.isVideo("application/vnd.apple.mpegurl", "https://x/y"))
        assertFalse(RssFeed.isVideo(null, "https://x/y.pdf"))
        assertTrue(RssFeed.isVideo(null, "https://x/y.MP4?token=1"))
    }

    // ----------------------------------------------------------------- Kept episodes and their songs

    private val folder = TemporaryFolder().apply { create() }
    private val network = Interceptor { chain ->
        val r: Request = chain.request()
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("Test").body(videoFeed.toResponseBody(null)).build()
    }

    @Test fun anEpisodeWithVideoIsASongWithVideoAndItsLinkIsKnown() = runBlocking {
        val store = RssPodcasts(File(folder.root, "library"), RssGuard.feedClient(network))
        val show = store.add("https://pod.example.com/feed.xml")
        fun episode(title: String) = show.episodes.first { it.title == title }
        val typed = episode("Typed video")
        assertTrue(typed.song(show).hasVideo)
        assertEquals("https://cdn.example.com/a.mp4", store.videoUrl(typed.id))
        assertEquals("https://cdn.example.com/a.mp4", store.audioUrl(typed.id))
        val both = episode("Both")
        assertEquals("https://cdn.example.com/d.mp3", store.audioUrl(both.id))
        assertEquals("https://cdn.example.com/d.mp4", store.videoUrl(both.id))
        val sound = episode("Sound only")
        assertFalse(sound.song(show).hasVideo)
        assertNull(store.videoUrl(sound.id))
        assertNull(store.videoUrl("dQw4w9WgXcQ"))
        // Kept on the phone with the show.
        assertEquals(show, RssPodcasts(File(folder.root, "library"), RssGuard.feedClient(network)).shows.value.single())
    }

    // ----------------------------------------------------------------- Video mode plays the video file

    private class Recorder : DataSource {
        val opened = ArrayList<Uri>()
        private var uri: Uri? = null
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long { uri = dataSpec.uri; opened += dataSpec.uri; return C.LENGTH_UNSET.toLong() }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = uri
        override fun close() { uri = null }
    }

    @Test fun theEpisodesVideoModePlaysItsVideoFile() = runBlocking {
        val store = RssPodcasts(File(folder.root, "library"), RssGuard.feedClient(network))
        val show = store.add("https://pod.example.com/feed.xml")
        val both = show.episodes.first { it.title == "Both" }.song(show)

        // The item: sound by default, the picture when its video mode is on.
        assertNull(both.toMediaItem().videoModeId)
        val item = both.toMediaItem(both.id)
        assertEquals(both.id, item.videoModeId)

        val songs = Recorder()
        val pictures = Recorder()
        val feedAudio = Recorder()
        val factory = PrismMediaSourceFactory(
            audioDsf = { RssOrSongSource(feedAudio, songs) },
            videoDsf = { RssOrSongSource(rssVideoDataSourceFactory(store) { pictures }.createDataSource(), songs) },
        )
        // Sound mode: the audio address. Video mode: one source from the picture's address, not a merge of two.
        val soundSource = factory.createMediaSource(both.toMediaItem())
        val soundUri = soundSource.mediaItem.localConfiguration!!.uri
        assertEquals("audio", soundUri.authority)
        assertEquals(both.id, soundUri.lastPathSegment)
        val videoSource = factory.createMediaSource(item)
        assertFalse(videoSource is MergingMediaSource)
        val videoUri = videoSource.mediaItem.localConfiguration!!.uri
        assertEquals("video", videoUri.authority)
        assertEquals(both.id, videoUri.lastPathSegment)

        // And that address opens the feed's video file, over the feed's client, never YouTube's.
        val source = RssOrSongSource(rssVideoDataSourceFactory(store) { pictures }.createDataSource(), songs)
        source.open(DataSpec(videoUri))
        assertEquals(listOf(Uri.parse("https://cdn.example.com/d.mp4")), pictures.opened)
        assertTrue(songs.opened.isEmpty())
        source.close()

        // An episode that left its feed has no file to open.
        try {
            RssOrSongSource(rssVideoDataSourceFactory(store) { pictures }.createDataSource(), songs)
                .open(DataSpec(Uri.parse("prism://video/rss:nothing:nothing")))
            fail()
        } catch (e: RssException) {
            assertEquals(RssProblem.EPISODE_GONE, e.problem)
        }
    }

    @Test fun aSongWithoutVideoModeIsUnchanged() {
        val song = Song("dQw4w9WgXcQ", "x")
        assertFalse(song.hasVideo)
        assertNull(song.toMediaItem().videoModeId)
    }

    /** Neon read of I307b: the feed as it stands decides, not a queued song's old mark; a feed's file gets no stream retry. */
    @Test fun aSongMarkedWithVideoWhoseFeedNoLongerHasOneOffersNoVideo() {
        val marked = com.prism.music.data.model.Song("${com.prism.music.data.model.Song.RSS_PREFIX}show:ep1", "Episode", emptyList(), isEpisode = true, hasVideo = true)
        org.junit.Assert.assertFalse(com.prism.music.data.podcast.rssHasVideo(marked) { null })
        org.junit.Assert.assertTrue(com.prism.music.data.podcast.rssHasVideo(marked) { "https://example.org/ep1.mp4" })
        org.junit.Assert.assertFalse(com.prism.music.data.podcast.videoRetries(marked.id))
        org.junit.Assert.assertTrue(com.prism.music.data.podcast.videoRetries("dQw4w9WgXcQ"))
    }
}
