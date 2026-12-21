package desktop.test

import com.prism.music.data.db.MemoryLyricsDao
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.SongItem
import desktop.net.StreamHttp
import desktop.ui.lyrics.RepositoryLyricsLoader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category

/**
 * Live network check for the desktop lyrics loader against real lyric sources.
 * Asserts only that lines came back and are timed; never logs or writes lyric text.
 */
@Category(LiveNetwork::class)
class LyricsLiveTest {
    @Test
    fun fetchesTimedLyricsForWellKnownSong() = runBlocking {
        val net = StreamHttp()
        val settings = TestSettings.fresh()
        val inner = InnerTube(net.http, { settings.current })
        val ytm = YouTubeMusic(inner)
        val song = ytm.search("Dua Lipa Levitating", SearchFilter.SONGS)
            .items
            .filterIsInstance<SongItem>()
            .first()
            .song

        val repo = LyricsRepository(net.http, MemoryLyricsDao(), ytm, { settings.current })
        val loader = RepositoryLyricsLoader(repo)
        val lyrics = loader.load(song)

        assertNotNull("Expected lyrics to be returned", lyrics)
        val timedLines = lyrics!!.lines.filter { !it.isGap && it.timeMs >= 0L }
        assertTrue("Expected timed lyrics", lyrics.synced)
        assertTrue("Expected non-empty timed lines", timedLines.isNotEmpty())
    }
}
