package desktop.player

import java.io.IOException

/**
 * Bounds every decoder checks a file's numbers against (desktop/offline review, finding 4): a damaged or hostile file
 * ends in an IOException, never in a hang, a huge allocation or an index past an array's end.
 */
internal object DecoderLimits {
    /** The highest sample rate taken: FLAC's own top (20 bits), far above any real song (768 kHz). */
    const val MAX_RATE = 1_048_575

    /** The largest single compressed frame or packet read in one piece (an MP4 sample, an Ogg packet). */
    const val MAX_PACKET = 16 shl 20

    /** The most samples an MP4 track's tables may list (4 million: over a day of AAC). */
    const val MAX_SAMPLES = 4_000_000

    fun rate(rate: Int, what: String): Int {
        if (rate !in 1..MAX_RATE) throw IOException("$what at $rate Hz")
        return rate
    }

    /** Frames of a chunk of [n] starting at [start] that come before [dropUntil] (a seek's target): 0..[n]. */
    fun dropped(dropUntil: Long, start: Long, n: Int): Int {
        if (start >= dropUntil) return 0
        val d = dropUntil - start // past Long's top (a damaged start far below): all of it
        return if (d < 0 || d >= n) n else d.toInt()
    }
}
