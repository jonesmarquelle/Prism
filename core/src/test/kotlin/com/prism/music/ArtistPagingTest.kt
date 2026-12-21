package com.prism.music

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.Parser
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AccountSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I305 (Reddit 1yizcil): an artist's Albums "See all" grid follows its continuations (YouTube sends about 100 at a time).
 * Fixtures only: no network.
 */
class ArtistPagingTest {
    private fun albumCard(id: String) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Album $id"}]},
        "subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"2020"}]},
        "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}}"""

    // ---- I305

    private fun gridPage(ids: List<String>, token: String?, continuationItem: Boolean = false): String {
        val items = ids.joinToString(",") { albumCard(it) } +
            (if (continuationItem && token != null) """,{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$token"}}}}""" else "")
        val conts = if (!continuationItem && token != null) ""","continuations":[{"nextContinuationData":{"continuation":"$token"}}]""" else ""
        return """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
            {"gridRenderer":{"header":{"gridHeaderRenderer":{"title":{"runs":[{"text":"Albums"}]}}},"items":[$items]$conts}}]}}}}]}}}"""
    }

    private fun continuationPage(ids: List<String>, token: String?) = """{"continuationContents":{"gridContinuation":{
        "items":[${ids.joinToString(",") { albumCard(it) }}]
        ${if (token != null) ""","continuations":[{"nextContinuationData":{"continuation":"$token"}}]""" else ""}}}}"""

    private class Account : AccountSettings {
        override val cookie = ""
        override val authUser = 0
        override val visitorData = "v"
        override val dataSyncId = ""
        override val contentCountry = ""
        override val isLoggedIn = false
    }

    private fun ytm(sent: MutableList<String>, answer: (body: String) -> String): YouTubeMusic {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.encodedPath.substringAfter("/youtubei/v1/", "")
            val text = if (endpoint.isEmpty()) "<html></html>" else {
                val buf = okio.Buffer().also { req.body?.writeTo(it) }
                val body = buf.readUtf8()
                sent += body
                answer(body)
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fake")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
        return YouTubeMusic(InnerTube(http, { Account() }))
    }

    @Test fun anArtistsAlbumsGridFollowsItsContinuationToTheEnd() = runBlocking {
        val first = (1..100).map { "MPREb_$it" }
        val second = (101..130).map { "MPREb_$it" }
        val sent = mutableListOf<String>()
        val yt = ytm(sent) { body ->
            when {
                "\"continuation\":\"c2\"" in body -> continuationPage(second, null)
                "\"continuation\"" in body -> error("unexpected $body")
                else -> gridPage(first, "c2")
            }
        }
        val shelves = yt.browseShelves("MPADUC", "albumsParams")
        val albums = shelves.single().items.filterIsInstance<AlbumItem>()
        assertEquals(130, albums.size)
        assertEquals("MPREb_130", albums.last().id)
        assertEquals("two requests: the page and its continuation", 2, sent.size)
    }

    @Test fun theContinuationItemAtTheEndOfTheGridCountsToo() = runBlocking {
        val sent = mutableListOf<String>()
        val yt = ytm(sent) { body ->
            if ("\"continuation\"" in body) continuationPage(listOf("MPREb_x2"), null) else gridPage(listOf("MPREb_x1"), "c9", continuationItem = true)
        }
        assertEquals(listOf("MPREb_x1", "MPREb_x2"), yt.browseShelves("MPADUC", "p").single().items.map { it.id })
    }

    @Test fun aRepeatedTokenOrAPageWithNothingNewStopsIt() = runBlocking {
        val sent = mutableListOf<String>()
        // Every continuation hands back the same page and the same next token.
        val yt = ytm(sent) { body ->
            if ("\"continuation\"" in body) continuationPage(listOf("MPREb_2"), "again") else gridPage(listOf("MPREb_1"), "again")
        }
        assertEquals(listOf("MPREb_1", "MPREb_2"), yt.browseShelves("MPADUC", "p").single().items.map { it.id })
        assertTrue("stopped, not looping: ${sent.size}", sent.size <= 3)
    }

    @Test fun theGridIsCappedAtFiveHundred() = runBlocking {
        var n = 0
        val sent = mutableListOf<String>()
        val yt = ytm(sent) { body ->
            if ("\"continuation\"" in body) continuationPage((1..100).map { "MPREb_${++n}" }, "t$n") else gridPage((1..100).map { "MPREb_${++n}" }, "t$n")
        }
        val got = yt.browseShelves("MPADUC", "p").single().items
        assertEquals(YouTubeMusic.GRID_LIMIT, got.size)
        assertEquals(5, sent.size)
    }

    @Test fun aGridWithNoContinuationIsAsBefore() = runBlocking {
        val sent = mutableListOf<String>()
        val yt = ytm(sent) { gridPage(listOf("MPREb_1", "MPREb_2"), null) }
        val grid = yt.browseShelves("MPADUC", "p").single()
        assertEquals(listOf("MPREb_1", "MPREb_2"), grid.items.map { it.id })
        assertEquals(1, sent.size)
        assertNull(grid.moreBrowseId)
    }
}
