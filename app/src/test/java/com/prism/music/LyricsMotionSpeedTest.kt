package com.prism.music

import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.prefs.LyricsLookPrefs
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.player.lyricsLookOf
import com.prism.music.ui.player.sungChars
import com.prism.music.ui.player.wordProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * L5 (1.8.9.5, I174): lyric animation speed (0.5× to 2×, default 1×).
 * At 2× a word's progress reaches its end in half its time; 1× is unchanged; Look round-trip preserves it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LyricsMotionSpeedTest {
    private val line = LyricLine(
        timeMs = 1_000L,
        text = "Hello world",
        words = listOf(
            LyricWord(1_000L, 2_000L, "Hello "),
            LyricWord(2_000L, 3_000L, "world"),
        ),
        endMs = 3_000L,
    )
    private val offsets = listOf(0 to 6, 6 to 11)

    @Test
    fun wordProgressAt2xReachesEndInHalfItsTime() {
        // Word runs 1000..2000 (duration 1000 ms). Halfway is 1500 ms.
        assertEquals(0f, wordProgress(999L, 1_000L, 2_000L, speed = 2f), 1e-4f)
        assertEquals(0.5f, wordProgress(1_250L, 1_000L, 2_000L, speed = 2f), 1e-4f)
        assertEquals(1f, wordProgress(1_500L, 1_000L, 2_000L, speed = 2f), 1e-4f)
        assertEquals(1f, wordProgress(1_750L, 1_000L, 2_000L, speed = 2f), 1e-4f)

        // sungChars reaches the end of "Hello" (5 non-space chars) at 1500 ms when speed = 2x.
        assertEquals(5f, sungChars(line, offsets, 1_500L, speed = 2f), 1e-4f)
        // And reaches the end of "world" (6 + 5 = 11) at 2500 ms when speed = 2x.
        assertEquals(11f, sungChars(line, offsets, 2_500L, speed = 2f), 1e-4f)
    }

    @Test
    fun wordProgressAt1xIsUnchanged() {
        assertEquals(0f, wordProgress(1_000L, 1_000L, 2_000L, speed = 1f), 1e-4f)
        assertEquals(0.25f, wordProgress(1_250L, 1_000L, 2_000L, speed = 1f), 1e-4f)
        assertEquals(0.5f, wordProgress(1_500L, 1_000L, 2_000L, speed = 1f), 1e-4f)
        assertEquals(1f, wordProgress(2_000L, 1_000L, 2_000L, speed = 1f), 1e-4f)

        assertEquals(2.5f, sungChars(line, offsets, 1_500L, speed = 1f), 1e-4f)
        assertEquals(sungChars(line, offsets, 1_500L), sungChars(line, offsets, 1_500L, speed = 1f), 1e-4f)
    }

    @Test
    fun wordProgressAtHalfSpeedSlowsDownWithoutLaggingNextWord() {
        assertEquals(0.25f, wordProgress(1_500L, 1_000L, 2_000L, speed = 0.5f), 1e-4f)
        // Once the word's slot ends, the next word starts on time.
        assertEquals(1f, wordProgress(2_000L, 1_000L, 2_000L, speed = 0.5f), 1e-4f)
        assertEquals(6f, sungChars(line, offsets, 2_000L, speed = 0.5f), 1e-4f)
    }

    @Test
    fun lyricsLookPropagatesAndClampsMotionSpeed() {
        assertEquals(1f, lyricsLookOf(LyricsLookPrefs(), null, androidx.compose.ui.graphics.Color.White, androidx.compose.ui.graphics.Color.White, null).motionSpeed, 1e-4f)
        assertEquals(1.6f, lyricsLookOf(LyricsLookPrefs(motionSpeed = 1.6f), null, androidx.compose.ui.graphics.Color.White, androidx.compose.ui.graphics.Color.White, null).motionSpeed, 1e-4f)
        assertEquals(0.5f, lyricsLookOf(LyricsLookPrefs(motionSpeed = 0.1f), null, androidx.compose.ui.graphics.Color.White, androidx.compose.ui.graphics.Color.White, null).motionSpeed, 1e-4f)
        assertEquals(2f, lyricsLookOf(LyricsLookPrefs(motionSpeed = 5f), null, androidx.compose.ui.graphics.Color.White, androidx.compose.ui.graphics.Color.White, null).motionSpeed, 1e-4f)
    }

    @Test
    fun lookRoundTripPreservesMotionSpeed(): Unit = runBlocking {
        val repo = SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        repo.editNow { it.clear() }
        repo.setLyricsMotionSpeed(1.5f)
        withTimeout(5_000) { repo.flow.first { it.lyricsLook.motionSpeed == 1.5f } }

        val values = withTimeout(5_000) { repo.lookValues.first { it["lyrics_motion_speed"] == "f:1.5" } }
        val encoded = LookCode.encode(Look(id = "l5", name = "Fast", values = values))
        val decoded = LookCode.decode(encoded, repo.lookKinds)
        assertNotNull(decoded)
        assertEquals("f:1.5", decoded!!.values["lyrics_motion_speed"])

        repo.applyLook(emptyMap())
        withTimeout(5_000) { repo.flow.first { it.lyricsLook.motionSpeed == 1f } }
        repo.applyLook(decoded.values)
        val restored = withTimeout(5_000) { repo.flow.first { it.lyricsLook.motionSpeed == 1.5f } }
        assertEquals(1.5f, restored.lyricsLook.motionSpeed, 1e-4f)
        repo.editNow { it.clear() }
    }
}
