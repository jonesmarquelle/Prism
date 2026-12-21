package com.prism.music.playback

/**
 * I320 (#588): when a music video that is already the current item may still give way to its studio song
 * ([PlaybackService.swapCurrentFor]). Pure, so each rule has its test.
 */
internal object CurrentSwap {
    /** How far into a newly entered music video it is still swapped in place for its song. */
    const val MAX_POS_MS = 5_000L

    fun allowed(
        /** "Songs, not videos" applies to this item (the same rule as for the next one). */
        applies: Boolean,
        /** Listen Together, or a TV following a phone: the host decides what plays, a swap would fork the queue. */
        together: Boolean,
        /** A Mix blend or skip-blend owns the player: swapping drops it to a hard cut. */
        mixing: Boolean,
        positionMs: Long,
        online: Boolean,
        /** The video plays from its file on the phone (a download or a whole cache). */
        videoOffline: Boolean,
        songOffline: Boolean,
    ): Boolean {
        if (!applies || together || mixing) return false
        if (positionMs >= MAX_POS_MS) return false
        if (!online && !songOffline) return false
        // A video playing from its file stays (I238); its pairing is kept for the next time.
        if (videoOffline && !songOffline) return false
        return true
    }
}
