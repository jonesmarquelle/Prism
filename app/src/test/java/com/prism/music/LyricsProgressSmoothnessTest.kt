package com.prism.music

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.player.rememberLyricClock
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * 1.8.9.6 I334 (Ko-fi): the lyrics screen's progress line follows [rememberLyricClock]. When Media3 reports
 * [Player.getCurrentPosition] in uneven audio-buffer chunks (e.g. every 150-300 ms) instead of CastClock's continuous
 * ticks, the clock must still advance monotonically at steady speed instead of braking, surging, or snapping backward.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsProgressSmoothnessTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After fun close() = made.closeAfterTest()

    private fun attachStubPlayer(positionProvider: () -> Long) {
        val stub = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getCurrentPosition" -> positionProvider()
                "isPlaying" -> true
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getApplicationLooper" -> Looper.getMainLooper()
                "getDuration" -> 180_000L
                "getPlaybackState" -> Player.STATE_READY
                "getPlayWhenReady" -> true
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    else -> null
                }
            }
        } as ExoPlayer
        val field = c.player.javaClass.getDeclaredField("testPlayer").apply { isAccessible = true }
        field.set(c.player, stub)
    }

    @Test fun lyricClockStaysSmoothAcrossChunkedPlayerPositionUpdates() {
        var reportedPos = 1_000L
        attachStubPlayer { reportedPos }

        lateinit var clock: State<Long>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    clock = rememberLyricClock(active = true)
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        // Simulate 40 frames at ~16 ms each (640 ms total), where ExoPlayer updates currentPosition in 160 ms chunks.
        val readings = mutableListOf(clock.value)
        var elapsed = 0L
        repeat(40) {
            elapsed += 16L
            if (elapsed % 160L == 0L) reportedPos = 1_000L + elapsed
            compose.mainClock.advanceTimeBy(16L)
            readings += clock.value
        }

        val steps = readings.zipWithNext { a, b -> b - a }
        val minStep = steps.min()
        val maxStep = steps.max()
        assertTrue("clock must never step backward while playing (steps=$steps)", minStep >= 0L)
        assertTrue(
            "clock speed should stay steady across 160 ms position chunks (min=$minStep, max=$maxStep, steps=$steps)",
            minStep >= 12L && maxStep <= 20L,
        )
    }

    @Test fun smoothLyricClockAbsorbsDriftGentlyAndSnapsOnSeek() {
        val smooth = com.prism.music.ui.player.SmoothLyricClock()
        org.junit.Assert.assertEquals(1_000L, smooth.reset(1_000L))
        // Drift of +30 ms on a fresh update is slewed gently rather than jumped in one frame.
        val afterDrift = smooth.step(actual = 1_046L, dtMs = 16.0, speed = 1f)
        assertTrue("should slew gently, not jump to 1046 (got $afterDrift)", afterDrift in 1_017L..1_020L)
        // A large seek snaps immediately.
        org.junit.Assert.assertEquals(30_000L, smooth.step(actual = 30_000L, dtMs = 16.0, speed = 1f))
    }

    @Test fun performanceModeKeepsCalmTickInterval() {
        org.junit.Assert.assertEquals(0L, com.prism.music.ui.player.lyricsClockIntervalMs(performanceMode = false))
        org.junit.Assert.assertEquals(
            com.prism.music.ui.player.CALM_LYRIC_MS,
            com.prism.music.ui.player.lyricsClockIntervalMs(performanceMode = true),
        )
    }
}
