package desktop.player

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.Song
import com.prism.music.playback.MixEngine
import com.prism.music.playback.Tempo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which songs blend and how (milestone 5, B18): the phone's mayBlend, album rule and makePlan, as the desktop has them. */
class MixRulesTest {
    private fun song(id: String, album: String? = null, live: Boolean = false, episode: Boolean = false) =
        Song(id, "Made-up $id", durationSec = 200, album = album?.let { AlbumRef("Album $it", it) }, isLive = live, isEpisode = episode)

    @Test fun theAlbumRule() {
        val a = song("a", "x"); val b = song("b", "x"); val c = song("c", "y")
        assertFalse("an album played through is gapless", MixRules.mayBlend(a, b, albumPlaying = true, keepAlbums = false))
        assertTrue("two of its songs met elsewhere blend", MixRules.mayBlend(a, b, albumPlaying = false, keepAlbums = false))
        assertFalse("unless its songs are kept whole", MixRules.mayBlend(a, b, albumPlaying = false, keepAlbums = true))
        assertTrue("other albums blend", MixRules.mayBlend(a, c, albumPlaying = true, keepAlbums = true))
        assertTrue("a DJ set blends anyway", MixRules.mayBlend(a, b, albumPlaying = true, keepAlbums = true, dj = true))
        assertTrue("no album known: they blend", MixRules.mayBlend(song("d"), song("e"), albumPlaying = true, keepAlbums = true))
        assertEquals(MixWhy.ALBUM, MixRules.whyNot(a, b))
    }

    @Test fun liveAndTalkNeverBlend() {
        val a = song("a")
        assertFalse(MixRules.mayBlend(a, song("l", live = true), false, false))
        assertFalse(MixRules.maySkipBlend(song("p", episode = true), a))
        assertEquals(MixWhy.LIVE, MixRules.whyNot(a, song("l", live = true)))
        assertEquals(MixWhy.PODCAST, MixRules.whyNot(a, song("p", episode = true)))
        assertTrue("a skip inside an album blends", MixRules.maySkipBlend(song("a", "x"), song("b", "x")))
    }

    private val fixed6 = MixSettings(on = true, seconds = 6, auto = false)

    @Test fun aPlainBlendEndsAtTheSongsEnd() {
        val r = MixPlanner.plan(200_000, 180_000, null, null, fixed6) as MixPlanner.Blend
        assertEquals(EndPlan(194_000, 0, 6_000), r.plan)
    }

    @Test fun aScanMovesItToTheMusic() {
        // The music ends 2 s before the file does, and the next song's starts 1.5 s in: the blend goes by the music.
        val a = Tempo(120.0, 1.0, 0, 198_000, 0, 0)
        val b = Tempo(120.0, 1.0, 1_500, 170_000, 1_600, 0)
        val r = MixPlanner.plan(200_000, 180_000, a, b, fixed6) as MixPlanner.Blend
        assertEquals(EndPlan(192_000, 1_500, 6_000), r.plan)
    }

    @Test fun shortSongsDontBlend() {
        assertEquals(MixPlanner.No(MixWhy.SHORT), MixPlanner.plan(29_000, 200_000, null, null, fixed6))
        // The next song caps the length at a third of it: 2.4 s.
        assertEquals(2_400L, (MixPlanner.plan(200_000, 7_200, null, null, fixed6) as MixPlanner.Blend).plan.lengthMs)
        assertEquals(MixPlanner.No(MixWhy.NEXT_SHORT), MixPlanner.plan(200_000, 2_900, null, null, fixed6))
    }

    @Test fun theAutomaticLength() {
        val auto = MixSettings(on = true, auto = true)
        // Not scanned: 6 s. A 9 s fade-out: the length of the fade (up to 12 s).
        assertEquals(MixEngine.AUTO_UNKNOWN_MS, (MixPlanner.plan(200_000, 200_000, null, null, auto) as MixPlanner.Blend).plan.lengthMs)
        val fading = Tempo(120.0, 1.0, 0, 200_000, 0, 0, fadeOutMs = 9_000, quietIntroMs = 0)
        assertEquals(9_000L, (MixPlanner.plan(200_000, 200_000, fading, null, auto) as MixPlanner.Blend).plan.lengthMs)
        val long = fading.copy(fadeOutMs = 20_000)
        assertEquals(MixEngine.AUTO_MAX_MS, (MixPlanner.plan(200_000, 200_000, long, null, auto) as MixPlanner.Blend).plan.lengthMs)
    }

    @Test fun beatMatchingLinesUpTheBeats() {
        val beats = fixed6.copy(beatMatch = true)
        // 120 BPM out (a beat every 500 ms from 250 ms), 123 BPM in, its first beat at 800 ms.
        val a = Tempo(120.0, 5.0, 0, 200_000, 250, 250)
        val b = Tempo(123.0, 5.0, 0, 200_000, 800, 0)
        val plan = (MixPlanner.plan(200_000, 200_000, a, b, beats) as MixPlanner.Blend).plan
        assertTrue(plan.beats)
        assertEquals("on one of the ending song's beats", 0L, (plan.startMs - 250) % 500)
        assertEquals(800L, plan.inMs)
        assertEquals(120.0 / 123.0, plan.ratio.toDouble(), 1e-6)
        // Too far apart (over 6 %): a plain blend.
        val far = (MixPlanner.plan(200_000, 200_000, a, b.copy(bpm = 135.0), beats) as MixPlanner.Blend).plan
        assertFalse(far.beats)
        assertEquals(1f, far.ratio)
        // Half time counts: 61 BPM is 122.
        assertTrue((MixPlanner.plan(200_000, 200_000, a, b.copy(bpm = 61.0), beats) as MixPlanner.Blend).plan.beats)
    }

    @Test fun preparedEarlyEnoughForTheLongest() {
        assertEquals(0L, MixPlanner.prepareAheadMs(MixSettings()))
        assertEquals(6_000 + MixPlanner.PREPARE_MS, MixPlanner.prepareAheadMs(fixed6))
        assertEquals(MixEngine.AUTO_MAX_MS + MixPlanner.PREPARE_MS, MixPlanner.prepareAheadMs(MixSettings(on = true)))
    }

    @Test fun settingsComeFromThePhonesKeys() {
        val s = com.prism.music.data.prefs.AppSettings()
        val m = MixSettings.of(s)
        assertEquals("all off by default, as on the phone", MixSettings(curve = s.sound.crossfadeCurve), m)
        assertFalse(m.on); assertFalse(m.skipBlend); assertFalse(m.automixOn)
    }
}
