package com.prism.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import com.prism.music.data.model.Song

/**
 * I299 (#817): a podcast host that serves a slightly different file for the same link each time (dynamic ad insertion)
 * leaves the song cache holding spans of an older file. Reading on from a position past the cached copy's length fails
 * with "position out of range" (or the server answers the Range request with 416), at the start of an episode played
 * again or when seeking, and every later play read the same stale spans: only clearing the cache fixed it.
 *
 * The episode's cached spans go ([onError] always evicts) and it plays on from where it stopped, once; a second failure
 * in a row (the retries are cleared at each song change) is the normal error.
 */
internal object RssCacheRecovery {
    /** The retries-map key; cleared with the others at a song change ([RetryKeys]). */
    fun key(id: String) = "rsscache:$id"

    @OptIn(UnstableApi::class)
    fun isStale(error: Throwable, errorCode: Int): Boolean {
        if (errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) return true
        if (generateSequence(error) { it.cause }.any { it is DataSourceException && it.reason == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE }) return true
        return generateSequence(error) { it.cause }.any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode == 416 }
    }

    /**
     * [id] failed with [error]. When it's a feed episode and a stale cached copy is why, its cached spans go ([evict]) and
     * true comes back for the first time per song: play it on from where it stopped. False: not this kind of failure, or
     * the retry is used up (the spans are gone for the next play anyway).
     */
    fun onError(id: String, error: Throwable, errorCode: Int, retries: MutableMap<String, Int>, evict: (String) -> Unit): Boolean {
        if (!id.startsWith(Song.RSS_PREFIX) || !isStale(error, errorCode)) return false
        evict(id)
        if (retries[key(id)] != null) return false
        retries[key(id)] = 1
        return true
    }
}
