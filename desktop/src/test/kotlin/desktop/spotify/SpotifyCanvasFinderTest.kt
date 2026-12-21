package desktop.spotify

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.spotify.SpotifyError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Spotify's canvas finder (B31) against made-up search and canvas answers: invented songs and addresses only. */
class SpotifyCanvasFinderTest {
    private var now = 1_800_000_000_000L
    private var on = true
    private val asked = CopyOnWriteArrayList<String>()
    private var canvasUrl: String? = "https://canvaz.scdn.co/upload/artist/madeup/video/loop.cnvs.mp4"
    private var failWith: Exception? = null
    private var quiet = 0L

    private val song = Song("ytPaperLanterns", "Paper Lanterns", listOf(ArtistRef("The Velvet Orchard")), durationSec = 200)

    private fun answer(op: String): JsonObject = Json.parseToJsonElement(
        when (op) {
            "searchDesktop" -> """{"searchV2":{"tracksV2":{"items":[
                {"item":{"data":{"uri":"spotify:track:other","name":"Something Else","artists":{"items":[{"profile":{"name":"Nobody"}}]},"duration":{"totalMilliseconds":90000}}}},
                {"item":{"data":{"uri":"spotify:track:paper","name":"Paper Lanterns","artists":{"items":[{"profile":{"name":"The Velvet Orchard"}}]},"duration":{"totalMilliseconds":200000}}}}]}}}"""
            "canvas" -> canvasUrl?.let { """{"trackUnion":{"canvas":{"type":"VIDEO_LOOPING","url":"$it"}}}""" } ?: """{"trackUnion":{"canvas":null}}"""
            else -> error(op)
        },
    ) as JsonObject

    private var revoked = 0
    private val finder = SpotifyCanvasFinder(
        enabled = { on },
        read = { op, _ -> asked += op; failWith?.let { throw it }; answer(op) },
        quietUntil = { quiet },
        now = { now },
        onRevoked = { revoked++ },
    )

    @Test fun aSessionSpotifyEndedIsToldToTheConnection() = runBlocking<Unit> {
        failWith = SpotifyError.Revoked("signed out of Spotify")
        assertNull(finder.find(song))
        assertEquals(1, revoked)
    }

    @Test fun aSureMatchsLoopIsFoundAndRemembered() = runBlocking<Unit> {
        assertEquals(canvasUrl, finder.find(song))
        assertEquals(listOf("searchDesktop", "canvas"), asked.toList())
        assertEquals(canvasUrl, finder.find(song))
        assertEquals(2, asked.size, "asked once a day")
        now += SpotifyCanvasFinder.LOOP_MS
        finder.find(song)
        assertEquals(4, asked.size, "its link is asked for again after a day")
    }

    @Test fun offAsksNothing() = runBlocking<Unit> {
        on = false
        assertNull(finder.find(song))
        assertEquals(emptyList(), asked.toList())
    }

    @Test fun noCanvasIsRememberedForAWeek() = runBlocking<Unit> {
        canvasUrl = null
        assertNull(finder.find(song))
        now += SpotifyCanvasFinder.NONE_MS - 1
        assertNull(finder.find(song))
        assertEquals(2, asked.size)
    }

    @Test fun anAddressOffSpotifysFileHostIsNone() = runBlocking<Unit> {
        canvasUrl = "https://example.invalid/loop.mp4"
        assertNull(finder.find(song))
    }

    @Test fun noSureMatchAsksForNoCanvas() = runBlocking<Unit> {
        assertNull(finder.find(Song("ytX", "A Song Nobody Has", listOf(ArtistRef("Made-up Band")), durationSec = 100)))
        assertEquals(listOf("searchDesktop"), asked.toList())
    }

    @Test fun aFailurePausesTheAsksAndA429KeepsQuiet() = runBlocking<Unit> {
        failWith = SpotifyError.Unavailable(500, "made-up")
        assertNull(finder.find(song))
        failWith = null
        assertNull(finder.find(song))
        assertEquals(1, asked.size, "paused after a failure")
        now += SpotifyCanvasFinder.ERROR_PAUSE_MS
        quiet = now + 60_000
        assertNull(finder.find(song))
        assertEquals(1, asked.size, "quiet while Spotify asked for it")
        quiet = 0
        assertEquals(canvasUrl, finder.find(song))
    }

    @Test fun forgettingDropsWhatWasFound() = runBlocking<Unit> {
        finder.find(song)
        finder.forget()
        finder.find(song)
        assertEquals(4, asked.size)
    }

    @Test fun localFilesAndEpisodesAreNeverAsked() = runBlocking<Unit> {
        assertNull(finder.find(song.copy(id = Song.LOCAL_PREFIX + "x")))
        assertEquals(emptyList(), asked.toList())
    }
}
