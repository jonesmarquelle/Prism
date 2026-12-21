package com.prism.music

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.stream.StreamResolver
import com.prism.music.data.stream.WayMemory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * GitHub #558, live against YouTube, signed out (the PC has no account): a music video's links are refused as the app
 * would be told (the stream's watcher, then each leg and the player); after its IPv4-only step is refused too, the next
 * lookup comes from another way than the first, never the refused one again.
 */
@Category(LiveNetwork::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MusicVideoRefusal558LiveTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

    /** Rick Astley, "Never Gonna Give You Up" (Official Music Video): public for years. */
    private val video = "dQw4w9WgXcQ"

    @Test fun aRefusedMusicVideoComesFromAnotherWayNext() {
        val repo = SettingsRepository(context, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        context.getSharedPreferences(WayMemory.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val tube = InnerTube(http, { repo.current }, repo::setVisitorData)
        runBlocking { tube.post("browse", buildJsonObject { put("browseId", "FEmusic_home") }) }
        val streams = StreamResolver(context, http, repo, tube)
        streams.networkNow = { "live-net" }
        assertTrue("signed out", !repo.current.isLoggedIn)

        fun refuse(r: com.prism.music.data.stream.ResolvedStream) {
            r.videoUrl?.let { streams.fetched(it.toHttpUrl(), 403, null) }
            streams.fetched(r.audioUrl.toHttpUrl(), 403, null)
            streams.invalidate(video, refused = true)
            streams.invalidate(video, refused = true)
            streams.invalidate(video, refused = true)
        }
        fun client(r: com.prism.music.data.stream.ResolvedStream) = Uri.parse(r.videoUrl!!).getQueryParameter("c")

        val first = streams.resolve(video, withVideo = true)
        assertNotNull("a picture", first.videoUrl)
        val firstWay = streams.pictureOf(video)!!.substringAfter(" via ")
        println("[558 live] first: client ${client(first)}, via $firstWay")
        refuse(first)
        val step = streams.resolve(video, withVideo = true)
        println("[558 live] after the refusal: client ${client(step)}, via ${streams.pictureOf(video)!!.substringAfter(" via ")}, IPv4 only: ${"prism_v4" in step.videoUrl!!}")
        refuse(step)
        val next = streams.resolve(video, withVideo = true)
        val nextWay = streams.pictureOf(video)!!.substringAfter(" via ")
        println("[558 live] next: client ${client(next)}, via $nextWay")
        assertNotEquals("the fallback comes another way than the refused first one", firstWay, nextWay)
        assertNotEquals("a fresh link", first.videoUrl, next.videoUrl)
    }
}
