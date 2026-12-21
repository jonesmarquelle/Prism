package desktop.test

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import desktop.foryou.YouTubeRadio
import desktop.net.StreamHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category

/** A song's radio from YouTube Music, signed out, the way "Start radio" and the queue's end ask it. */
@Category(LiveNetwork::class)
class RadioLiveTest {
    private val net = StreamHttp()
    private val settings = TestSettings.fresh()
    private val ytm = YouTubeMusic(InnerTube(net.http, { settings.current }))

    @Test
    fun aKnownSongsRadioReturnsSongs() = runBlocking {
        val id = "XXrjqdtHVsI"
        val r = YouTubeRadio(ytm).radio(id, "RDAMVM$id", null, keepFirst = true)
        assertTrue("a radio of several songs: ${r.songs.size}", r.songs.size >= 10)
        assertEquals("the song itself first", id, r.songs.first().id)
        assertTrue("other songs after it", r.songs.drop(1).any { it.id != id })
    }
}
