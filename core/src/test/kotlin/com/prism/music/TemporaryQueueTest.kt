package com.prism.music

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.prefs.AccountSettings
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * I326 (Reddit 1yjouuw): Gemini / YouTube Music temporary queues (`TLGG…`) and radio/mix lists (`RDAMPL…`) return an
 * empty `browse` response and must be loaded through `next` (and `watch_videos?video_ids=…` through `music/get_queue`).
 * Fixtures only: no network.
 */
class TemporaryQueueTest {
    private class Account : AccountSettings {
        override val cookie = ""
        override val authUser = 0
        override val visitorData = "v"
        override val dataSyncId = ""
        override val contentCountry = ""
        override val isLoggedIn = false
    }

    private fun panelSong(id: String, title: String, artist: String = "Artist") = """
        {"playlistPanelVideoRenderer":{
            "videoId":"$id",
            "title":{"runs":[{"text":"$title"}]},
            "longBylineText":{"runs":[{"text":"$artist"}]},
            "lengthText":{"runs":[{"text":"3:30"}]},
            "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/$id/hqdefault.jpg","width":480,"height":360}]}
        }}
    """.trimIndent()

    private fun nextPanel(
        ids: List<String>,
        title: String? = "Untitled List",
        isInfinite: Boolean = false,
        continuation: String? = null,
    ): String {
        val header = title?.let {
            """"header":{"musicQueueHeaderRenderer":{"title":{"runs":[{"text":"Playing from"}]},"subtitle":{"runs":[{"text":"$it"}]}}},"""
        }.orEmpty()
        val cont = continuation?.let {
            ""","continuations":[{"nextContinuationData":{"continuation":"$it"}}]"""
        }.orEmpty()
        val contents = ids.joinToString(",") { panelSong(it, "Song $it") }
        return """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[
            {"tabRenderer":{"content":{"musicQueueRenderer":{$header"content":{"playlistPanelRenderer":{
                "isInfinite":$isInfinite,
                "contents":[$contents]$cont
            }}}}}}
        ]}}}}}"""
    }

    private fun nextContinuation(ids: List<String>, continuation: String? = null): String {
        val cont = continuation?.let {
            ""","continuations":[{"nextContinuationData":{"continuation":"$it"}}]"""
        }.orEmpty()
        val contents = ids.joinToString(",") { panelSong(it, "Song $it") }
        return """{"continuationContents":{"playlistPanelContinuation":{"contents":[$contents]$cont}}}"""
    }

    private fun ytm(
        sent: MutableList<Pair<String, String>> = mutableListOf(),
        answer: (endpoint: String, body: String) -> String,
    ): YouTubeMusic {
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.encodedPath.substringAfter("/youtubei/v1/", "")
            val text = if (endpoint.isEmpty()) "<html></html>" else {
                val buf = okio.Buffer().also { req.body?.writeTo(it) }
                val body = buf.readUtf8()
                sent += endpoint to body
                answer(endpoint, body)
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fake")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
        return YouTubeMusic(InnerTube(http, { Account() }))
    }

    @Test fun temporaryQueuePlaylistFallsBackFromEmptyBrowseToNext() = runBlocking {
        val sent = mutableListOf<Pair<String, String>>()
        val yt = ytm(sent) { endpoint, body ->
            when {
                endpoint == "browse" && "\"browseId\":\"VLTLGGtemp123\"" in body ->
                    """{"responseContext":{},"trackingParams":"x"}"""
                endpoint == "next" && "\"playlistId\":\"TLGGtemp123\"" in body ->
                    nextPanel(listOf("v1", "v2", "v3"), title = "Untitled List", isInfinite = false)
                else -> error("unexpected $endpoint: $body")
            }
        }
        val page = yt.playlist("TLGGtemp123")
        assertEquals(listOf("v1", "v2", "v3"), page.songs.map { it.id })
        assertEquals("Untitled List", page.title)
        assertNull(page.continuation)
        assertEquals(listOf("v1", "v2", "v3"), yt.playlistAll("TLGGtemp123").songs.map { it.id })
    }

    @Test fun pagedTemporaryQueueFollowsNextContinuations() = runBlocking {
        val yt = ytm { endpoint, body ->
            when {
                endpoint == "browse" -> """{"responseContext":{}}"""
                endpoint == "next" && "\"continuation\":\"tok2\"" in body ->
                    nextContinuation(listOf("v3", "v4"), continuation = null)
                endpoint == "next" && "\"playlistId\":\"TLGGpaged\"" in body ->
                    nextPanel(listOf("v1", "v2"), title = "Untitled List", isInfinite = false, continuation = "tok2")
                else -> error("unexpected $endpoint: $body")
            }
        }
        val page = yt.playlist("TLGGpaged")
        assertEquals(listOf("v1", "v2", "v3", "v4"), page.songs.map { it.id })
        assertNull(page.continuation)
    }

    @Test fun infiniteRadioMixFallsBackToFirstNextPageWithoutLooping() = runBlocking {
        val sent = mutableListOf<Pair<String, String>>()
        val yt = ytm(sent) { endpoint, body ->
            when {
                endpoint == "browse" -> """{"responseContext":{}}"""
                endpoint == "next" && "\"playlistId\":\"RDAMPLmix1\"" in body ->
                    nextPanel(listOf("m1", "m2", "m3"), title = "Chill Mix", isInfinite = true, continuation = "forever")
                else -> error("unexpected $endpoint: $body")
            }
        }
        val page = yt.playlist("RDAMPLmix1")
        assertEquals(listOf("m1", "m2", "m3"), page.songs.map { it.id })
        assertEquals("Chill Mix", page.title)
        assertNull(page.continuation)
        assertEquals("browse + one next only", 2, sent.size)
    }

    @Test fun nextReadsQueueTitleAndInfiniteFlag() = runBlocking {
        val yt = ytm { endpoint, body ->
            when {
                endpoint == "next" && "\"playlistId\":\"TLGGq\"" in body ->
                    nextPanel(listOf("v1", "v2"), title = "Untitled List", isInfinite = false)
                endpoint == "next" && "\"playlistId\":\"RDAMPLr\"" in body ->
                    nextPanel(listOf("r1", "r2"), title = "Focus Mix", isInfinite = true)
                else -> error("unexpected $endpoint: $body")
            }
        }
        val temp = yt.next("v1", "TLGGq")
        assertEquals("Untitled List", temp.title)
        assertEquals(false, temp.isInfinite)
        assertEquals(listOf("v1", "v2"), temp.songs.map { it.id })

        val radio = yt.next("r1", "RDAMPLr")
        assertEquals("Focus Mix", radio.title)
        assertEquals(true, radio.isInfinite)
    }

    @Test fun queueEndpointLoadsVideoIdsInOrder() = runBlocking {
        val sent = mutableListOf<Pair<String, String>>()
        val yt = ytm(sent) { endpoint, body ->
            assertEquals("music/get_queue", endpoint)
            assertEquals(true, "\"videoIds\":[\"a1\",\"b2\",\"c3\"]" in body)
            """{"queueDatas":[
                {"content":${panelSong("a1", "First")}},
                {"content":${panelSong("b2", "Second")}},
                {"content":${panelSong("c3", "Third")}}
            ]}"""
        }
        val songs = yt.queue(listOf("a1", " b2 ", "a1", "", "c3"))
        assertEquals(listOf("a1", "b2", "c3"), songs.map { it.id })
        assertEquals(listOf("First", "Second", "Third"), songs.map { it.title })
    }
}
