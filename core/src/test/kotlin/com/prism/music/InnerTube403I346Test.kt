package com.prism.music

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.InnerTubeException
import com.prism.music.data.prefs.AccountSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * I346 (Reddit 1ykkq72): after a while search showed "YouTube Music returned HTTP 403" until Prism was restarted. The client
 * version and visitor id read at start-up had gone stale. A 403 now reads them again and sends the request once more.
 * A fake HTTP layer: no network.
 */
class InnerTube403I346Test {
    private class Account : AccountSettings {
        override val cookie = ""
        override val authUser = 0
        override val visitorData = "SAVED_VISITOR"
        override val dataSyncId = ""
        override val contentCountry = ""
        override val isLoggedIn = false
    }

    private class Fake(val postAnswers: ArrayDeque<Int>) {
        val pages = ArrayDeque(listOf(page("1.1", "OLD_VISITOR"), page("2.2", "NEW_VISITOR")))
        val posts = mutableListOf<Triple<Int, String, String>>() // code, visitor header, body
        var gets = 0
        private fun page(version: String, visitor: String) = """{"INNERTUBE_CLIENT_VERSION":"$version","VISITOR_DATA":"$visitor"}"""
        val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val isApi = req.url.encodedPath.contains("/youtubei/v1/")
            val code: Int
            val text: String
            if (!isApi) { gets++; code = 200; text = pages.removeFirstOrNull() ?: pages.lastOrNull() ?: "" }
            else {
                val body = okio.Buffer().also { req.body?.writeTo(it) }.readUtf8()
                code = postAnswers.removeFirstOrNull() ?: 200
                posts += Triple(code, req.header("X-Goog-Visitor-Id").orEmpty(), body)
                text = if (code == 200) """{"contents":{}}""" else """{"error":{"message":"forbidden"}}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
    }

    @Test fun a403ReadsTheVersionAndVisitorAgainAndSendsOnceMore() = runBlocking {
        val fake = Fake(ArrayDeque(listOf(403, 200)))
        val saved = mutableListOf<String>()
        val api = InnerTube(fake.http, { Account() }, { saved += it })
        val answer = api.postAnonymous("search", JsonObject(emptyMap()))
        assertEquals(JsonObject::class, answer::class)
        assertEquals("a refused request is sent once more", listOf(403, 200), fake.posts.map { it.first })
        assertEquals("start-up reading, then the one after the refusal", 2, fake.gets)
        assertEquals("SAVED_VISITOR", fake.posts[0].second)
        assertEquals("the second send carries the new visitor id", "NEW_VISITOR", fake.posts[1].second)
        assertTrue(fake.posts[1].third.contains("\"clientVersion\":\"2.2\""))
        assertEquals("the new visitor id is kept", "NEW_VISITOR", saved.last())
        assertEquals("2.2", api.clientVersion)
    }

    @Test fun postAlsoRetriesOn403() = runBlocking {
        val fake = Fake(ArrayDeque(listOf(403, 200)))
        InnerTube(fake.http, { Account() }).post("browse", JsonObject(emptyMap()))
        assertEquals(listOf(403, 200), fake.posts.map { it.first })
    }

    @Test fun neverMoreThanOneRetry() = runBlocking {
        val fake = Fake(ArrayDeque(listOf(403, 403, 403, 403)))
        val api = InnerTube(fake.http, { Account() })
        try {
            api.postAnonymous("search", JsonObject(emptyMap()))
            fail("the second 403 stands")
        } catch (e: InnerTubeException) {
            assertEquals(403, e.code)
        }
        assertEquals(2, fake.posts.size)
    }

    @Test fun otherRefusalsAreNotRetried() = runBlocking {
        val fake = Fake(ArrayDeque(listOf(500, 200)))
        try {
            InnerTube(fake.http, { Account() }).postAnonymous("search", JsonObject(emptyMap()))
            fail("a 500 isn't retried")
        } catch (e: InnerTubeException) {
            assertEquals(500, e.code)
        }
        assertEquals(1, fake.posts.size)
    }

    /** 1.9.0 check D1: an account that can sign in, switch and sign out while the app runs. */
    private class ChangingAccount(
        override var cookie: String = "",
        override var visitorData: String = "",
        override var dataSyncId: String = "",
        override var authUser: Int = 0,
    ) : AccountSettings {
        override val contentCountry = ""
        override val isLoggedIn get() = cookie.isNotBlank()
    }

    /** YouTube's page names the visitor of whoever asks: "anonymous", or "of <cookie>". The first API call answers 403. */
    private class PageByCookie(private val whilePageLoads: () -> Unit = {}) {
        val pageCookies = mutableListOf<String?>()
        val visitors = mutableListOf<String>()
        var refuse = 1
        val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            var code = 200
            val text = if (!req.url.encodedPath.contains("/youtubei/v1/")) {
                val cookie = req.header("Cookie")
                pageCookies += cookie
                if (pageCookies.size > 1) whilePageLoads()
                """{"INNERTUBE_CLIENT_VERSION":"2.2","VISITOR_DATA":"${if (cookie == null) "anonymous" else "of $cookie"}"}"""
            } else {
                visitors += req.header("X-Goog-Visitor-Id").orEmpty()
                if (refuse-- > 0) { code = 403; """{"error":{"message":"forbidden"}}""" } else """{"contents":{}}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build()
    }

    @Test fun signedInA403KeepsTheAccountsOwnVisitor() = runBlocking {
        val account = ChangingAccount(cookie = "SAPISID=a", visitorData = "saved a", dataSyncId = "a")
        val fake = PageByCookie()
        val saved = mutableListOf<String>()
        InnerTube(fake.http, { account }, { saved += it }).post("browse", JsonObject(emptyMap()))
        assertEquals("the page is read as the account", "SAPISID=a", fake.pageCookies.last())
        assertEquals(listOf("saved a", "of SAPISID=a"), fake.visitors)
        assertEquals("never an anonymous visitor over the account's", listOf("of SAPISID=a"), saved)
    }

    @Test fun signedOutThePageIsStillReadWithoutACookie() = runBlocking {
        val account = ChangingAccount(visitorData = "saved")
        val fake = PageByCookie()
        val api = InnerTube(fake.http, { account })
        api.post("browse", JsonObject(emptyMap()))
        api.post("browse", JsonObject(emptyMap()))
        assertEquals(listOf<String?>(null, null), fake.pageCookies)
        assertEquals("the visitor read again is used from then on", listOf("saved", "anonymous", "anonymous"), fake.visitors)
    }

    @Test fun aVisitorReadAgainGoesWithItsAccount() = runBlocking {
        val changes = listOf<Pair<String, (ChangingAccount) -> Unit>>(
            "another sign-in" to { it.cookie = "SAPISID=b"; it.dataSyncId = "b" },
            "another Google account" to { it.authUser = 1 },
            "another channel" to { it.dataSyncId = "brand||a" },
            "signed out" to { it.cookie = ""; it.dataSyncId = "" },
        )
        for ((what, change) in changes) {
            val account = ChangingAccount(cookie = "SAPISID=a", visitorData = "saved a", dataSyncId = "a")
            val fake = PageByCookie()
            val api = InnerTube(fake.http, { account })
            api.post("browse", JsonObject(emptyMap()))
            change(account)
            account.visitorData = "saved now"
            api.post("browse", JsonObject(emptyMap()))
            assertEquals(what, "saved now", fake.visitors.last())
        }
        // Signing in after a 403 while signed out.
        val account = ChangingAccount(visitorData = "saved")
        val fake = PageByCookie()
        val api = InnerTube(fake.http, { account })
        api.post("browse", JsonObject(emptyMap()))
        account.cookie = "SAPISID=a"; account.visitorData = "saved a"
        api.post("browse", JsonObject(emptyMap()))
        assertEquals("signed in", "saved a", fake.visitors.last())
    }

    @Test fun aVisitorReadWhileTheAccountChangedIsNotSavedOverTheNewOnes() = runBlocking {
        val account = ChangingAccount(cookie = "SAPISID=a", visitorData = "saved a", dataSyncId = "a")
        val fake = PageByCookie { account.cookie = "SAPISID=b"; account.visitorData = "saved b"; account.dataSyncId = "b" }
        val saved = mutableListOf<String>()
        InnerTube(fake.http, { account }, { saved += it }).post("browse", JsonObject(emptyMap()))
        assertEquals("saved b", fake.visitors.last())
        assertEquals(emptyList<String>(), saved)
    }
}
