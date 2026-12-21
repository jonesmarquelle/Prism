package com.prism.music.data.imports

import com.prism.music.data.lastfm.LastFm

/**
 * A look at Last.fm before bringing anything (1.8.1): how many scrobbles there are and from when to when, in two small
 * requests (the newest scrobble with Last.fm's own count, then the last page of [LastFmHistory.PER_PAGE]), not the
 * whole history.
 */
object LastFmPeek {
    /**
     * [total] scrobbles to bring, [newestAt]..[oldestAt] (ms; null when there are none, or [oldestAt] null if Last.fm
     * refused the last page). [since]: a repeat import's starting point (the newest scrobble already here, ms), null
     * for the first.
     */
    data class Peek(val total: Int, val newestAt: Long?, val oldestAt: Long?, val since: Long?) {
        val isEmpty: Boolean get() = total <= 0
    }

    /**
     * Asks [fetch] (page, per page; Last.fm's JSON) for the first page of two and then the oldest scrobble. [fromSec]:
     * `user.getRecentTracks`' `from` for a repeat import ([LastFmHistory.fromSeconds]); the scrobble at exactly that
     * second is already here, and isn't counted.
     */
    suspend fun peek(
        fetch: suspend (Int, Int) -> String,
        fromSec: Long?,
        onOldestError: (String) -> Unit = {},
    ): Peek? {
        // Two a page: a song playing now comes first, undated, and isn't a scrobble.
        val firstBody = fetch(1, 2)
        LastFmHistory.errorOf(firstBody)?.let { (code, msg) -> throw LastFm.LastFmError(code, msg) }
        val first = LastFmHistory.page(firstBody) ?: return null
        val since = fromSec?.times(1000)
        if (first.total <= 0 || first.plays.isEmpty()) return Peek(0, null, null, since)
        // The [n]th scrobble from the newest (1-based). Use PER_PAGE (200) rather than 1 per page so a long history
        // doesn't ask Last.fm for page 50,000, and cache the fetched page in case [since] steps back by one.
        var cachedPageNum = -1
        var cachedPage: LastFmHistory.Page? = null
        suspend fun nth(n: Int): Long? {
            if (n <= 0) return null
            first.plays.getOrNull(n - 1)?.let { return it.timestamp }
            val pageNum = (n - 1) / LastFmHistory.PER_PAGE + 1
            val offset = (n - 1) % LastFmHistory.PER_PAGE
            val page = if (pageNum == cachedPageNum) {
                cachedPage
            } else {
                val body = try {
                    fetch(pageNum, LastFmHistory.PER_PAGE)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Cancelled (the sheet closed): not a failed page, so no half answer.
                    throw e
                } catch (e: LastFm.LastFmError) {
                    if (e.code == LastFm.ERROR_PRO_REQUIRED) throw e
                    onOldestError("page $pageNum failed: $e")
                    return null
                } catch (e: Exception) {
                    onOldestError("page $pageNum failed: $e")
                    return null
                }
                LastFmHistory.errorOf(body)?.let { (code, msg) ->
                    if (code == LastFm.ERROR_PRO_REQUIRED) throw LastFm.LastFmError(code, msg)
                    onOldestError("page $pageNum error $code: $msg")
                    return null
                }
                LastFmHistory.page(body).also {
                    if (it == null) onOldestError("page $pageNum unreadable")
                    cachedPageNum = pageNum
                    cachedPage = it
                }
            }
            return page?.plays?.getOrNull(offset)?.timestamp ?: page?.plays?.lastOrNull()?.timestamp
        }
        var total = first.total
        var oldest = nth(total)
        // The one brought last time comes again (Last.fm's `from` includes it): the one before it is the oldest new one.
        if (since != null && oldest != null && oldest <= since) {
            total--
            if (total <= 0) return Peek(0, null, null, since)
            oldest = nth(total)
        } else if (since != null && oldest == null) {
            // The last page couldn't be read: the one brought last time is still in the count (Last.fm's `from` includes it).
            total--
            if (total <= 0) return Peek(0, null, null, since)
        }
        return Peek(total, first.plays.first().timestamp, oldest, since)
    }
}
