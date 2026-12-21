package com.prism.music.playback

import androidx.media3.exoplayer.DefaultLoadControl

/**
 * How many bytes of loaded audio (or video) each of Prism's players may hold, sized to this phone's heap (I75).
 *
 * The players' loaded media sits in the app's own heap, in 64 KB blocks. The main player loads up to 5 minutes ahead,
 * through the end of the song into the next ones, capped at 32 MB; a skip-blend's second player (the ending song) holds
 * up to Media3's own 13 MB for audio. Together that is 45 MB, and on a phone whose apps get a 48 MB heap (budget phones,
 * #103's Honor X6a; Firebase's Android 10 phone) a queue of big local files (lossless, WAV) filled the heap within
 * seconds of the first blend and Prism ran out of memory. On such a phone the two now hold at most 3/8 of the heap
 * (a quarter for the main player, an eighth for the blend's), which is still minutes of streamed audio. With a heap of
 * 128 MB or more (most phones) nothing changes.
 */
object PlayerBuffers {
    /** The main player's cap on a phone with room (a music video stays a minute or two). */
    const val MAIN_MAX_BYTES = 32 * 1024 * 1024
    /** The blend's player: Media3's own figure for an audio-only player. */
    const val TAIL_MAX_BYTES = DefaultLoadControl.DEFAULT_AUDIO_BUFFER_SIZE

    /** The heap this app may grow to ([Runtime.maxMemory]: the growth limit, as Prism doesn't ask for a large heap). */
    fun heapLimit(): Long = Runtime.getRuntime().maxMemory()

    /** The main player's byte cap with [heapLimit] bytes of heap: a quarter of it, at most [MAIN_MAX_BYTES]. */
    fun mainBytes(heapLimit: Long = heapLimit()): Int = (heapLimit / 4).coerceIn(MIN_BYTES.toLong(), MAIN_MAX_BYTES.toLong()).toInt()

    /** The blend's player's byte cap: an eighth of the heap, at most [TAIL_MAX_BYTES]. */
    fun tailBytes(heapLimit: Long = heapLimit()): Int = (heapLimit / 8).coerceIn(MIN_BYTES.toLong(), TAIL_MAX_BYTES.toLong()).toInt()

    /** The main player's loading: 1 s to start, the whole song ahead ([aheadMs]) within [mainBytes]. */
    fun mainLoadControl(aheadMs: Int, heapLimit: Long = heapLimit()): DefaultLoadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(aheadMs, aheadMs, 1_000, 2_000)
            .setTargetBufferBytes(mainBytes(heapLimit))
            .build()

    /** The blend's player's loading: the whole ending ([aheadMs]) at once, within [tailBytes]. */
    fun tailLoadControl(aheadMs: Int, heapLimit: Long = heapLimit()): DefaultLoadControl =
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(aheadMs, aheadMs, 1_500, 1_500)
            .setTargetBufferBytes(tailBytes(heapLimit))
            .build()

    /** Never less than this (a few seconds of a WAV, minutes of a stream), however small the heap. */
    private const val MIN_BYTES = 2 * 1024 * 1024
}
