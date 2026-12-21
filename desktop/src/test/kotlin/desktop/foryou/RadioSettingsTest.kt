package desktop.foryou

import android.content.FilePrefsContext
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.LocalRadio
import com.prism.music.data.foryou.RadioSignals
import com.prism.music.data.foryou.RadioTune
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.NextResult
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.AutoplaySource
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.OwnInMix
import com.prism.music.playback.SessionHeard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** The Playback and Recommendations settings Autoplay follows (the phone's maybeAutoplay), on made-up songs. */
class RadioSettingsTest {
    private fun song(id: String, artist: String = "Artist $id", seconds: Int = 200, explicit: Boolean = false) =
        Song(id, "Made-up $id", listOf(ArtistRef(artist, "UC$artist")), durationSec = seconds, explicit = explicit)

    private val queue = (1..3).map { song("q$it", "Band Q") }
    private val ctx = FilePrefsContext(Files.createTempDirectory("radio-settings").toFile())

    private val youtubeAsked = AtomicInteger()
    private val ownAsked = AtomicInteger()
    private var fromYouTube = (1..12).map { song("y$it") }
    private var mine = (1..12).map { LocalRadio.Pick(song("o$it"), 1.0, related = true, fit = LocalRadio.Fit.CLOSE) }

    private val radio = RadioSource { _, _, _, _ -> youtubeAsked.incrementAndGet(); NextResult(fromYouTube, "page-2", null, emptyMap()) }
    private val own = OwnPicks { _, _, _ -> ownAsked.incrementAndGet(); mine }

    private fun feeder(prefs: RadioPrefs, heard: SessionHeard? = null, signals: suspend (List<Song>, RadioTune) -> RadioSignals = { _, _ -> RadioSignals() }) =
        RadioFeeder(radio, own, null, RecFeedback(ctx), Exclusions(ctx), prefs = { prefs }, heard = heard, signals = signals)

    private fun more(f: RadioFeeder, songRadio: Boolean = false) = blocking { f.more(queue, "q3", null, songRadio) }!!.add.map { it.id }

    @Test fun autoplayFromYourMusicYouTubeOrBoth() {
        val both = more(feeder(RadioPrefs(source = AutoplaySource.MIXED)))
        assertTrue("both: $both", both.any { it.startsWith("y") } && both.any { it.startsWith("o") })
        youtubeAsked.set(0); ownAsked.set(0)
        val yt = more(feeder(RadioPrefs(source = AutoplaySource.YOUTUBE)))
        assertTrue("YouTube's only: $yt", yt.isNotEmpty() && yt.all { it.startsWith("y") })
        assertEquals("your music isn't asked", 0, ownAsked.get())
        youtubeAsked.set(0)
        val yours = more(feeder(RadioPrefs(source = AutoplaySource.YOURS)))
        assertTrue("your music only: $yours", yours.isNotEmpty() && yours.all { it.startsWith("o") })
        assertEquals("YouTube isn't asked while your music has enough", 0, youtubeAsked.get())
        // As on the phone, "Your music" never asks YouTube (its maybeAutoplay's useYouTube is false there, so its
        // "fills in when your own music has too little" branch isn't reached): a short batch of your own.
        mine = mine.take(2)
        val little = more(feeder(RadioPrefs(source = AutoplaySource.YOURS)))
        assertEquals(0, youtubeAsked.get())
        assertEquals(listOf("o1", "o2"), little.sorted())
    }

    @Test fun aLittleOfYourMusicIsLessThanSome() {
        // More than a batch (25) of each, so the share shows.
        fromYouTube = (1..40).map { song("y$it") }
        mine = (1..40).map { LocalRadio.Pick(song("o$it"), 1.0, related = true, fit = LocalRadio.Fit.CLOSE) }
        val some = more(feeder(RadioPrefs(ownInMix = OwnInMix.SOME))).count { it.startsWith("o") }
        val little = more(feeder(RadioPrefs(ownInMix = OwnInMix.LITTLE))).count { it.startsWith("o") }
        println("your songs in a batch: some $some, a little $little")
        assertTrue("a little ($little) is fewer than some ($some)", little in 1 until some)
    }

    @Test fun longSongsAreLeftOutOfAutoplayButNotASongsRadio() {
        fromYouTube = listOf(song("long", seconds = 3600)) + (1..8).map { song("y$it") }
        val p = RadioPrefs(source = AutoplaySource.YOUTUBE, maxMinutes = 10)
        assertFalse("an hour-long mix with a ten-minute limit", "long" in more(feeder(p)))
        assertTrue("no limit", "long" in more(feeder(p.copy(maxMinutes = 0))))
        assertTrue("a radio the listener started is left as it is", "long" in more(feeder(p), songRadio = true))
    }

    @Test fun explicitSongsAreLeftOut() {
        fromYouTube = listOf(song("rude", explicit = true)) + (1..8).map { song("y$it") }
        val p = RadioPrefs(source = AutoplaySource.YOUTUBE)
        assertTrue("rude" in more(feeder(p)))
        assertFalse("rude" in more(feeder(p.copy(explicit = ExplicitContent.SKIP))))
        assertFalse("rude" in more(feeder(p.copy(explicit = ExplicitContent.HIDE))))
    }

    @Test fun noRepeatsLeavesOutWhatWasHeardThisSession() {
        val heard = SessionHeard().apply { note(song("y1")); note(song("y2")) }
        val p = RadioPrefs(source = AutoplaySource.YOUTUBE)
        assertTrue("y1" in more(feeder(p, heard)))
        val fresh = more(feeder(p.copy(noRepeats = true), heard))
        assertTrue("heard this session: $fresh", "y1" !in fresh && "y2" !in fresh)
        assertTrue(fresh.isNotEmpty())
    }

    @Test fun aTunedRadioAsksWhatsKnownOfTheSongs() {
        var askedTune: RadioTune? = null
        // Newness all the way up: songs heard before are left out (as long as enough are left).
        val known = setOf("y1", "y2", "y3")
        val signals: suspend (List<Song>, RadioTune) -> RadioSignals = { _, t -> askedTune = t; RadioSignals(heard = { it.id in known }) }
        val p = RadioPrefs(source = AutoplaySource.YOUTUBE)
        assertTrue(more(feeder(p, signals = signals)).any { it in known })
        assertEquals("untuned: nothing asked", null, askedTune)
        val tuned = more(feeder(p.copy(tune = RadioTune(newness = 1f)), signals = signals))
        assertEquals(RadioTune(newness = 1f), askedTune)
        assertTrue("new to you only: $tuned", tuned.none { it in known } && tuned.isNotEmpty())
    }

    @Test fun theSettingsAreRead() {
        val s = AppSettings().let { it.copy(autoplaySource = AutoplaySource.YOURS, behavior = it.behavior.copy(autoplayMaxMinutes = 15, ownInMix = OwnInMix.LITTLE, autoplayNoRepeats = true, radioTune = RadioTune(depth = 0.5f))) }
        val p = RadioPrefs.of(s)
        assertEquals(RadioPrefs(AutoplaySource.YOURS, true, 15, OwnInMix.LITTLE, ExplicitContent.SHOW, RadioTune(depth = 0.5f)), p)
    }
}
