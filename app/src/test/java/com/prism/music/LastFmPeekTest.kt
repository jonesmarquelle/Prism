package com.prism.music

import com.prism.music.data.imports.HistoryImports
import com.prism.music.data.imports.LastFmPeek
import com.prism.music.data.lastfm.LastFm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The look at Last.fm before bringing (1.8.1): "N scrobbles from <date> to <date>" from two small requests, not the
 * whole history; only what's new after an earlier import.
 */
class LastFmPeekTest {
    /** A pretend account: [times] (seconds) newest first, maybe a song playing now. */
    private class Account(val times: List<Long>, val playingNow: Boolean = false) {
        val asked = mutableListOf<Pair<Int, Int>>()

        fun page(page: Int, per: Int, fromSec: Long?): String {
            asked += page to per
            val all = times.filter { fromSec == null || it >= fromSec }
            val pages = maxOf(1, (all.size + per - 1) / per)
            val slice = all.drop((page - 1) * per).take(per)
            val tracks = (if (playingNow && page == 1) listOf("""{"name":"Now","artist":{"#text":"A"},"@attr":{"nowplaying":"true"}}""") else emptyList()) +
                slice.map { t -> """{"name":"Song $t","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"$t"}}""" }
            return """{"recenttracks":{"track":[${tracks.joinToString(",")}],"@attr":{"page":"$page","perPage":"$per","totalPages":"$pages","total":"${all.size}"}}}"""
        }
    }

    private fun peek(a: Account, fromSec: Long? = null) = runBlocking { LastFmPeek.peek({ p, per -> a.page(p, per, fromSec) }, fromSec) }

    @Test fun twoRequestsForTheWholeHistory() {
        val a = Account((1000 downTo 1).map { 1_700_000_000L + it * 3_600 }, playingNow = true)
        val p = peek(a)!!
        assertEquals(1000, p.total)
        assertEquals((1_700_000_000L + 1000 * 3_600) * 1000, p.newestAt)
        assertEquals((1_700_000_000L + 3_600) * 1000, p.oldestAt)
        assertNull("a first import", p.since)
        assertEquals("the first page of two, then the last page of 200", listOf(1 to 2, 5 to 200), a.asked)
    }

    @Test fun onlyWhatsNewAfterAnEarlierImport() {
        val newest = 1_700_000_000L
        val a = Account(listOf(newest + 300, newest + 200, newest + 100, newest, newest - 100))
        // The import starts from the newest one brought before, which Last.fm sends again: it isn't counted.
        val p = peek(a, fromSec = newest)!!
        assertEquals(3, p.total)
        assertEquals((newest + 300) * 1000, p.newestAt)
        assertEquals("the oldest new one, not the one already here", (newest + 100) * 1000, p.oldestAt)
        assertEquals(newest * 1000, p.since)
    }

    @Test fun nothingNewOrNothingAtAll() {
        val newest = 1_700_000_000L
        assertTrue("only the one already here", peek(Account(listOf(newest)), fromSec = newest)!!.isEmpty)
        val none = peek(Account(emptyList(), playingNow = true))!!
        assertTrue(none.isEmpty)
        assertNull(none.newestAt)
        // Two scrobbles: both on the first page, nothing more asked.
        val two = Account(listOf(newest + 10, newest))
        assertEquals(2, peek(two)!!.total)
        assertEquals(listOf(1 to 2), two.asked)
    }

    @Test fun lastFmNotAnswering() {
        assertNull(runBlocking { LastFmPeek.peek({ _, _ -> "<html>Bad gateway</html>" }, null) })
    }

    @Test fun errorJsonForPagePastTheEndStillShowsCount() {
        val newest = 1_700_000_000L
        val asked = mutableListOf<Pair<Int, Int>>()
        val logged = mutableListOf<String>()
        val firstPage = """{"recenttracks":{"track":[
            {"name":"Song 1","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"$newest"}},
            {"name":"Song 2","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"${newest - 60}"}}
        ],"@attr":{"page":"1","perPage":"2","totalPages":"25000","total":"50000"}}}"""
        val errorPage = """{"error":6,"message":"Page out of range"}"""
        val p = runBlocking {
            LastFmPeek.peek(
                fetch = { page, per ->
                    asked += page to per
                    if (page == 1) firstPage else errorPage
                },
                fromSec = null,
                onOldestError = { logged += it },
            )
        }!!
        assertEquals(50_000, p.total)
        assertEquals(newest * 1000, p.newestAt)
        assertNull("oldest date unknown when last page returned an error", p.oldestAt)
        assertEquals(listOf(1 to 2, 250 to 200), asked)
        assertTrue("error logged with code", logged.single().contains("error 6"))
    }

    @Test fun repeatImportWithAnUnreadableLastPageLeavesOutTheOneBroughtBefore() {
        val newest = 1_700_000_000L
        val firstPage = """{"recenttracks":{"track":[
            {"name":"Song 1","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"$newest"}},
            {"name":"Song 2","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"${newest - 60}"}}
        ],"@attr":{"page":"1","perPage":"2","totalPages":"300","total":"600"}}}"""
        val errorPage = """{"error":6,"message":"Page out of range"}"""
        val p = runBlocking { LastFmPeek.peek({ page, _ -> if (page == 1) firstPage else errorPage }, newest - 86_400) }!!
        assertEquals("the scrobble brought last time isn't counted again", 599, p.total)
    }

    /** Release check D2: a peek cancelled while the last page is out ends cancelled, not with a half answer (`oldest = null`). */
    @Test fun cancelledWhileTheLastPageIsOutEndsCancelled() {
        val newest = 1_700_000_000L
        val firstPage = """{"recenttracks":{"track":[
            {"name":"Song 1","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"$newest"}},
            {"name":"Song 2","artist":{"#text":"Artist"},"album":{"#text":"Album"},"date":{"uts":"${newest - 60}"}}
        ],"@attr":{"page":"1","perPage":"2","totalPages":"300","total":"600"}}}"""
        val errors = mutableListOf<String>()
        try {
            runBlocking {
                LastFmPeek.peek({ page, _ -> if (page == 1) firstPage else throw kotlinx.coroutines.CancellationException("closed") }, null) { errors += it }
            }
            fail("expected the cancellation to come through")
        } catch (e: kotlinx.coroutines.CancellationException) {
            assertTrue("a cancel isn't reported as a failed page: $errors", errors.isEmpty())
        }
    }

    @Test fun firstPageErrorJsonReportsPlainWords() {
        val privateError = """{"error":17,"message":"Login: User required to be logged in"}"""
        try {
            runBlocking { LastFmPeek.peek({ _, _ -> privateError }, null) }
            fail("expected LastFmError")
        } catch (e: LastFm.LastFmError) {
            assertEquals(17, e.code)
            assertEquals(tr(R.string.imp_lastfm_err_private), HistoryImports.lastFmPreviewError(e))
        }
    }

    @Test fun parseFailureShowsPlainUnreadableReasonNotCantRead() {
        val parseErr = kotlinx.serialization.SerializationException("Unexpected JSON token")
        assertEquals(tr(R.string.imp_lastfm_err_unreadable), HistoryImports.lastFmPreviewError(parseErr))
        val unexpected = IllegalStateException("bad payload")
        assertEquals(tr(R.string.imp_lastfm_err_unreadable), HistoryImports.lastFmPreviewError(unexpected))
    }

    @Test fun error33ShowsPlainProMessageAndDoesNotRetry() {
        val proJson = """{"error":33,"message":"Pro Required - The owner of this API key must have an active Pro subscription to call this method"}"""
        var peekCalls = 0
        try {
            runBlocking { LastFmPeek.peek({ _, _ -> peekCalls++; proJson }, null) }
            fail("expected LastFmError(33)")
        } catch (e: LastFm.LastFmError) {
            assertEquals(LastFm.ERROR_PRO_REQUIRED, e.code)
            assertEquals(1, peekCalls)
            val shown = HistoryImports.lastFmPreviewError(e)
            assertEquals(tr(R.string.imp_lastfm_err_pro), shown)
            assertTrue("mentions Last.fm Pro: $shown", "Last.fm Pro" in shown)
            assertTrue("suggests another way to import: $shown", "Spotify" in shown || "Takeout" in shown)
        }

        // readAll stops immediately on HTTP-200 error-33 JSON without retrying 3 times.
        var readJsonCalls = 0
        try {
            runBlocking { com.prism.music.data.imports.LastFmHistory.readAll({ readJsonCalls++; proJson }, {}, pause = 0) }
            fail("expected LastFmError(33) from readAll on JSON error body")
        } catch (e: LastFm.LastFmError) {
            assertEquals(LastFm.ERROR_PRO_REQUIRED, e.code)
            assertEquals("no retry loop on HTTP 200 error 33", 1, readJsonCalls)
        }

        // readAll also stops immediately when fetch throws LastFmError(33) (e.g. HTTP 403).
        var readThrowCalls = 0
        try {
            runBlocking {
                com.prism.music.data.imports.LastFmHistory.readAll({
                    readThrowCalls++
                    throw LastFm.LastFmError(LastFm.ERROR_PRO_REQUIRED, "Pro Required")
                }, {}, pause = 0)
            }
            fail("expected LastFmError(33) from readAll on thrown error")
        } catch (e: LastFm.LastFmError) {
            assertEquals(LastFm.ERROR_PRO_REQUIRED, e.code)
            assertEquals("no retry loop on HTTP 403 error 33", 1, readThrowCalls)
        }
    }
}
