package com.prism.music

import android.app.Application
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongEntity
import com.prism.music.data.feed.FeedSongs
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.net.UnknownHostException

/**
 * 1.9.0 swipe feed, found by hand on a signed-out A16 (14 Dec): a listener with plays but no likes opened the feed to
 * "Nothing new to show right now". The feed asks the radios of what they played, tries again with them when a batch gave
 * nothing, falls back to YouTube Music's Home and charts, and writes what failed to the log.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FeedSongsTest {
    private val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** What YouTube's Home and charts (browse) answer; null: the request fails as with no network. */
    private var browseSongs: List<Pair<String, String>>? = null
    private var songsOnSecondPage = false
    private val made = lazy {
        TestHooks.network = Interceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.encodedPath.substringAfterLast('/')
            val buf = okio.Buffer().also { req.body?.writeTo(it) }
            asked += endpoint + " " + buf.readUtf8()
            val rows = browseSongs
            if (endpoint != "browse" || rows == null) throw UnknownHostException("offline (test)")
            // With [songsOnSecondPage], Home's first page has no songs and points on to a page that has them.
            val body = when {
                !songsOnSecondPage -> home(rows)
                "continuation" in (req.url.query ?: "") -> home(rows)
                else -> """{"contents":{"sectionListRenderer":{"contents":[],"continuations":[{"nextContinuationData":{"continuation":"PAGE2"}}]}}}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fake")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
        AppContainer(RuntimeEnvironment.getApplication())
    }
    private val c by made
    @After fun close() { TestHooks.network = null; made.closeAfterTest() }

    /** A Home page with one shelf of song rows ([id] to "title|artist|m:ss"), shaped as YouTube's. */
    private fun home(rows: List<Pair<String, String>>): String {
        fun row(id: String, info: String): String {
            val (title, artist, length) = info.split("|")
            fun col(text: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$text"}]}}}"""
            return """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"flexColumns":[${col(title)},${col(artist)}],
                "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"$length"}]}}}]}}"""
        }
        return """{"contents":{"sectionListRenderer":{"contents":[{"musicCarouselShelfRenderer":{
            "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},
            "contents":[${rows.joinToString(",") { row(it.first, it.second) }}]}}]}}}"""
    }

    private fun song(id: String, artist: String) = SongEntity(id, "Title $id", artist, "UC$id", null, null, 240, null)

    private fun played(vararg ids: Pair<String, String>) = runBlocking {
        ids.forEachIndexed { i, (id, artist) ->
            c.db.songs().upsert(song(id, artist))
            c.db.plays().insert(PlayEventEntity(songId = id, timestamp = 1_000L + i, playedMs = 120_000))
        }
    }

    private fun why() = "asked $asked; log " + ShadowLog.getLogs().filter { it.tag == "PrismFeed" }.map { it.msg }

    private fun radiosAskedFor() = asked.filter { it.startsWith("next") }

    @Test fun aPlayedButNotLikedSongGetsARadioAsked() = runBlocking {
        played("aaaaaaaaaaa" to "Daft Punk", "bbbbbbbbbbb" to "Dua Lipa")
        FeedSongs(c).more(emptySet())
        val next = radiosAskedFor()
        assertTrue("radios asked: $asked", next.any { "aaaaaaaaaaa" in it } && next.any { "bbbbbbbbbbb" in it })
    }

    /** Two plays are two seeds, both used by the first batch: the second try used to have none and asked for nothing. */
    @Test fun aSecondTryAsksTheRadiosOfTheSameFewSongsAgain() = runBlocking {
        played("aaaaaaaaaaa" to "Daft Punk", "bbbbbbbbbbb" to "Dua Lipa")
        val feed = FeedSongs(c)
        feed.more(emptySet())
        assertEquals(2, radiosAskedFor().size)
        feed.more(emptySet())
        assertEquals("the second try asked again: $asked", 4, radiosAskedFor().size)
    }

    @Test fun aNewListenerGetsYouTubeMusicsHomeSongsNotAnEmptyFeed() = runBlocking {
        browseSongs = listOf(
            "hhhhhhhhhh1" to "Home One|Artist A|3:30", "hhhhhhhhhh2" to "Home Two|Artist B|2:50",
            "hhhhhhhhhh3" to "Skit|Artist C|0:25", // under a minute: no card
        )
        val got = FeedSongs(c).more(emptySet()).map { it.id }
        assertEquals(why(), setOf("hhhhhhhhhh1", "hhhhhhhhhh2"), got.toSet())
        assertTrue("no radios without a seed", radiosAskedFor().isEmpty())
    }

    @Test fun whenTheRadiosGiveNothingHomeSongsFillIn() = runBlocking {
        played("aaaaaaaaaaa" to "Daft Punk")
        browseSongs = listOf("hhhhhhhhhh1" to "Home One|Artist A|3:30", "aaaaaaaaaaa" to "Title aaaaaaaaaaa|Daft Punk|4:00")
        val got = FeedSongs(c).more(emptySet()).map { it.id }
        assertEquals("the song they already played isn't new to them: " + why(), listOf("hhhhhhhhhh1"), got)
    }

    @Test fun whatFailsIsWrittenToTheLog() = runBlocking {
        played("aaaaaaaaaaa" to "Daft Punk")
        FeedSongs(c).more(emptySet())
        val warned = ShadowLog.getLogs().filter { it.tag == "PrismFeed" && it.type == android.util.Log.WARN }.map { it.msg }
        assertTrue("logged: $warned", warned.any { "radio of aaaaaaaaaaa failed" in it })
        assertFalse(warned.isEmpty())
    }

    /** Found on the A16 (14 Dec): one liked song that can't have a radio (a file on the phone) kept the plays out as seeds. */
    @Test fun aLikedFileOnThePhoneDoesNotKeepThePlayedSongsOut() = runBlocking {
        c.db.songs().upsert(song("local:1", "Someone").copy(liked = true))
        played("aaaaaaaaaaa" to "Daft Punk")
        FeedSongs(c).more(emptySet())
        assertTrue("the played song's radio was asked: " + why(), radiosAskedFor().any { "aaaaaaaaaaa" in it })
    }

    /** Found on the A16 (14 Dec): signed out, Home's first page gave no songs; the next page has them. */
    @Test fun homeSongsOnItsSecondPageStillFillTheFeed() = runBlocking {
        songsOnSecondPage = true
        browseSongs = listOf("hhhhhhhhhh1" to "Home One|Artist A|3:30")
        val got = FeedSongs(c).more(emptySet()).map { it.id }
        assertEquals(why(), listOf("hhhhhhhhhh1"), got)
    }
}
