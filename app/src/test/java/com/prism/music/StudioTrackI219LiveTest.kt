package com.prism.music

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.experimental.categories.Category
import java.util.concurrent.TimeUnit

@Category(LiveNetwork::class)
class StudioTrackI219LiveTest {
    private var settings = AppSettings()
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private val ytm = YouTubeMusic(InnerTube(http, { settings }, { settings = settings.copy(visitorData = it) }))
    private fun log(msg: String) = println("[live] $msg")

    /** The official music videos YouTube gives for the two songs the reporter named: each finds its studio track. */
    @Test fun theTwoNamedSongsFindTheirStudioTrack() = runBlocking {
        val want = mapOf("Gin And Juice Snoop Dogg" to "Gin and Juice", "Choosin' Texas Ella Langley" to "Choosin' Texas")
        val artists = mapOf("Gin And Juice Snoop Dogg" to "Snoop Dogg", "Choosin' Texas Ella Langley" to "Ella Langley")
        for ((q, title) in want) {
            val videos = ytm.search(q, SearchFilter.VIDEOS).items.filterIsInstance<SongItem>().map { it.song }
                .filter { v -> v.title.equals(title, true) && v.artists.any { it.name == artists[q] } }
            org.junit.Assert.assertTrue("no official video found for $q", videos.isNotEmpty())
            for (v in videos) {
                val s = ytm.songForVideo(v)
                log("${v.id} \"${v.title}\" ${v.durationSec}s -> ${s?.let { "${it.id} ${it.album?.title} ${it.durationSec}s" }}")
                org.junit.Assert.assertTrue("${v.id} (${v.durationSec}s) found no studio track", s != null && !s.isVideo && s.title.equals(title, true))
            }
        }
    }

    /**
     * The nine songs named later, and Gin and Juice: each video as a playlist row holds it (id, title, credited channel,
     * length, as YouTube Music's video search gave them on 2026-12-06), and a pattern its studio track's title matches.
     */
    @Test fun theReportersPlaylistVideosFindTheirStudioTrack() = runBlocking {
        fun v(id: String, title: String, sec: Int, vararg artists: String) =
            Song(id, title, artists.map { ArtistRef(it) }, durationSec = sec, isVideo = true)
        val rows = listOf(
            v("VHoT4N43jK8", "Alors on danse", 235, "Stromae") to "Alors on danse (Radio Edit)",
            v("bmTUZdVxs94", "JERIQ - APOLOGY (Official Video)", 197, "Jeriq", "Dremo") to "Apology",
            v("XoiOOiuH8iI", "Water", 220, "Tyla") to "Water",
            v("eUDHpxSr8o4", "Water (Remix)", 201, "Tyla", "Travis Scott") to "Water (Remix)",
            v("PBwAxmrE194", "C.R.E.A.M. (Official HD Video - Edited)", 243, "Wu-Tang Clan") to "C.R.E.A.M.",
            v("QmmLwWq3oy4", "Worst Day (Official Music Video)", 203, "Future") to "WORST DAY",
            v("o8Y9GMhIZLQ", "Worst Day (Official Music Video – Extended Version)", 261, "Future") to "WORST DAY",
            v("5D3crqpClPY", "Many Men (Wish Death) (Dirty Version)", 298, "50 Cent") to "Many Men (Wish Death)",
            v("rnGZFzTAuAM", "Many Men (Wish Death)", 287, "50 Cent") to "Many Men (Wish Death)",
            v("lgT1AidzRWM", "Beautiful (Official Music Video)", 255, "Eminem") to "Beautiful",
            v("vEJAYvYnGDw", "TUFF KING - NKEMAKONAM (THE MOVIE) OFFICIAL VIDEO", 258, "TUFF KING") to "Nkemakonam",
            v("wYUFksYkgos", "CKay - Love Nwantiti Remix ft. Joeboy & Kuami Eugene (Lyric Video)", 189, "CKay") to "love nwantiti (ah ah ah) [Remix]",
            v("fWCZse1iwE0", "Gin And Juice", 265, "Snoop Dogg") to "Gin and Juice",
        )
        val missed = mutableListOf<String>()
        for ((video, title) in rows) {
            val s = ytm.songForVideo(video)
            log("${video.id} \"${video.title}\" ${video.durationSec}s -> ${s?.let { "${it.id} \"${it.title}\" ${it.album?.title} ${it.durationSec}s" }}")
            if (s == null || s.isVideo || !s.title.startsWith(title, true)) missed += "${video.id} ${video.title} -> ${s?.title}"
        }
        org.junit.Assert.assertEquals(emptyList<String>(), missed)
    }
}
