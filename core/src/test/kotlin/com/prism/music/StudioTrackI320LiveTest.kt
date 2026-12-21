package com.prism.music

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AccountSettings
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.experimental.categories.Category
import java.util.concurrent.TimeUnit

/**
 * I320 (#588, 1.8.9.6): live check that the music videos reported on issue #588 resolve to their studio tracks.
 */
@Category(LiveNetwork::class)
class StudioTrackI320LiveTest {
    private class SimpleAccount(override var visitorData: String = "") : AccountSettings {
        override val cookie = ""
        override val authUser = 0
        override val dataSyncId = ""
        override val contentCountry = ""
        override val isLoggedIn = false
    }

    private val account = SimpleAccount()
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private val ytm = YouTubeMusic(InnerTube(http, { account }, { account.visitorData = it }))

    @Test fun reportedVideosResolveToStudioTracks() = runBlocking {
        val cases = listOf(
            "1VrWaED18_g" to "Soco",
            "VYOjWnS4cMY" to "This Is America",
            "0c58ppLPJcQ" to "It's All About the Benjamins",
            "8oSEnA2vwn4" to "Dragovic",
            "oiPV4yXgL08" to "Dead Wrong",
            "ttdU19Kwce8" to "Personally",
            "Co2sqJSzbFI" to "Soldier",
            "UCnvggIdBMU" to "Fake Love",
            "NDlP7cwNmr4" to "Temper",
            "bKDdT_nyP54" to "Smack That",
        )
        val missed = mutableListOf<String>()
        for ((vid, prefix) in cases) {
            val video = ytm.next(vid).songs.firstOrNull { it.id == vid }
            val song = video?.let { ytm.songForVideo(it) }
            println("[live] $vid \"${video?.title}\" ${video?.durationSec}s -> ${song?.let { "${it.id} \"${it.title}\" ${it.durationSec}s album=\"${it.album?.title}\"" }}")
            if (song == null || song.isVideo || !song.title.startsWith(prefix, ignoreCase = true)) {
                missed += "$vid -> ${song?.id}:${song?.title}"
            }
            // Soldier specifically must pick the 205s studio track, not the 286s video-audio duplicate.
            if (vid == "Co2sqJSzbFI" && song?.durationSec == 286) {
                missed += "$vid picked 286s video-length track ${song.id}"
            }
        }
        assertEquals(emptyList<String>(), missed)

        // Search top results for Soco and Old Town Road should promote the studio track over the MV card.
        for (q in listOf("soco wizkid", "old town road")) {
            val top = ytm.searchTop(q).top as? SongItem
            println("[live] searchTop(\"$q\") -> ${top?.id} isVideo=${top?.song?.isVideo} \"${top?.title}\"")
            assertFalse("searchTop(\"$q\") returned video ${top?.id}", top?.song?.isVideo == true)
        }
    }
}
