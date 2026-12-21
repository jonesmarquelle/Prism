package com.prism.music.playback

import android.content.Context
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.ExoPlayer

/**
 * 1.8.8.1 (#610, measured sound checks): the hook for debug builds' output recorder, which writes what each player hands
 * its audio track to WAV files on one shared clock, so a blend can be rebuilt and measured on the PC (clipping, a repeated
 * or missing stretch, loudness across the hand-over). The recorder itself lives in `src/debug` only: a release build has
 * no such class, [installIfDebug] does nothing there, and [recorder] stays null, so no player gets a piece of it.
 */
object OutputTap {
    interface Recorder {
        /** A pass-through processor, last in a player's chain; [shiftMs]: song time moved or left out before it. */
        fun processor(label: String, shiftMs: () -> Long): AudioProcessor

        /** Follows [player]'s place and volume for [processor]'s file (main thread); [shiftMs]: as the player's position lags the song. */
        fun watch(processor: AudioProcessor, player: ExoPlayer, shiftMs: () -> Long)
    }

    /** Null unless a debug build put its recorder in. */
    @Volatile var recorder: Recorder? = null

    /** Debug builds only: puts the recorder in, by name (release builds don't contain it). */
    fun installIfDebug(context: Context) {
        if (!com.prism.music.BuildConfig.DEBUG || recorder != null) return
        runCatching {
            Class.forName("com.prism.music.debug.OutputRecorder").getMethod("install", Context::class.java).invoke(null, context)
        }
    }
}
