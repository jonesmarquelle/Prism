package desktop.player

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.AudioQuality
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.data.prefs.TapSong
import com.prism.music.data.stream.StreamResolver
import desktop.test.TestSettings
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

/** The settings pages' values reach the player as they are, and the stream's quality follows its setting. */
class PlayerPrefsTest {
    @Test fun everySettingIsRead() {
        val d = AppSettings()
        val s = d.copy(
            skipSilence = true, normalize = false,
            sound = d.sound.copy(musicSpeed = 1.25f, musicPitch = -2, skipSilenceEpisodes = true, normalizeTarget = -11, normalizeAlbums = true, pauseFade = true, sleepFadeSeconds = 20),
            behavior = d.behavior.copy(
                pauseOnMute = true, addToQueue = AddToQueue.NEXT_IN_ORDER, tapSong = TapSong.KEEPS_THE_QUEUE, playedTap = PlayedTap.KEEP_ORDER,
                queueTapSkips = true, keepShuffle = true, explicitContent = ExplicitContent.HIDE, autoplayNoRepeats = true,
            ),
            eq = com.prism.music.data.prefs.EqSettings(enabled = true, preset = "Pop", bands = List(10) { it * 0.5f }, preampDb = -2f),
            spatial = true, spatialAmount = 0.3f,
        )
        assertEquals(
            PlayerPrefs(1.25f, -2, true, true, false, -11, true, true, 20, true, AddToQueue.NEXT_IN_ORDER, TapSong.KEEPS_THE_QUEUE,
                PlayedTap.KEEP_ORDER, true, true, ExplicitContent.HIDE, true,
                eq = s.eq, spatial = true, spatialAmount = 0.3f),
            PlayerPrefs.of(s),
        )
        // Prism's defaults: leveling on at -14 LUFS (as on the phone), everything else as before.
        val p = PlayerPrefs.of(d)
        assertEquals(true, p.normalize)
        assertEquals(-14, p.normalizeTarget)
        // The equalizer comes off, with the phone's own stored tone under it (bass 32, loudness 39 mB: used once it's on).
        assertEquals(PlayerPrefs(normalize = true, eq = d.eq), p)
        assertEquals(false, p.eq.enabled)
        assertEquals(false, p.spatial)
        assertEquals(SilenceTrim.Kind.NONE, p.silenceOf(Song("a", "A")))
    }

    /**
     * Streaming quality ("audio_quality"): the shared StreamResolver picks by it, once Lossless (on by default, always the
     * best) is off, as on the phone, where the quality row shows only then. The desktop is never on metered data.
     */
    @Test fun theStreamsQualityFollowsItsSetting() {
        val settings = TestSettings.fresh()
        val http = OkHttpClient()
        val resolver = StreamResolver(android.content.Context(), http, settings, InnerTube(http, { settings.current }))
        assertEquals(AudioQuality.HIGH, resolver.currentQuality())
        settings.setAudioQuality(AudioQuality.LOW)
        Thread.sleep(300)
        assertEquals("Lossless on: the best whatever the quality", AudioQuality.HIGH, resolver.currentQuality())
        settings.setLossless(false)
        val off = System.currentTimeMillis() + 5_000
        while (settings.current.lossless && System.currentTimeMillis() < off) Thread.sleep(10)
        for (q in listOf(AudioQuality.LOW, AudioQuality.NORMAL, AudioQuality.HIGH)) {
            settings.setAudioQuality(q)
            val until = System.currentTimeMillis() + 5_000
            while (settings.current.audioQuality != q && System.currentTimeMillis() < until) Thread.sleep(10)
            assertEquals(q, resolver.currentQuality())
        }
    }
}
