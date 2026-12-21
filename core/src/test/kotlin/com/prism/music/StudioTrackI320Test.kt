package com.prism.music

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.SearchRank
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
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
 * I320 (#588, 1.8.9.6): more songs still played the music video's sound.
 * Fixed rows and search results from YouTube Music, signed out, 2026-12-13.
 */
class StudioTrackI320Test {
    private fun v(id: String, title: String, sec: Int, vararg artists: ArtistRef) =
        Song(id, title, artists.toList(), durationSec = sec, isVideo = true)

    private fun v(id: String, title: String, sec: Int, vararg artists: String) =
        Song(id, title, artists.map { ArtistRef(it) }, durationSec = sec, isVideo = true)

    private fun s(id: String, title: String, sec: Int, album: String, vararg artists: ArtistRef) =
        Song(id, title, artists.toList(), AlbumRef(album), durationSec = sec)

    private fun s(id: String, title: String, sec: Int, album: String, vararg artists: String) =
        Song(id, title, artists.map { ArtistRef(it) }, AlbumRef(album), durationSec = sec)

    private fun pick(video: Song, vararg songs: Song) = YouTubeMusic.pickSongForVideo(video, songs.toList())?.id

    // 1. Collective/label releases credit the singers only in "(feat. ...)" in the song title:
    //    Wizkid "Soco" (1VrWaED18_g) and "Fake Love" (UCnvggIdBMU).
    @Test fun featuredArtistsInTheSongTitleMatchTheVideosArtists() {
        val socoVideo = v("1VrWaED18_g", "Soco (feat. Wizkid, Ceeza Milli & Terri)", 263, "Wizkid", "Ceeza Milli", "Terri")
        val socoSong = s("eLMYEX__7xU", "Soco (feat. Wizkid, Ceeza Milli, Spotless & Terri)", 256, "Soco (feat. Wizkid, Ceeza Milli, Spotless & Terri)", "Starboy")
        val socoFreestyle = s("g6-XjIrVwr4", "Soco (Freestyle)", 203, "Soco (Freestyle)", "Young Paris")
        val socoOther = s("SVtR1eOxNGg", "Soco (feat. Mista Dynamic & Stace)", 151, "The XPERIMENT", "Boogey", "Danny Vibes", "TDB")
        assertEquals("eLMYEX__7xU", pick(socoVideo, socoSong, socoFreestyle, socoOther))

        val fakeLoveVideo = v("UCnvggIdBMU", "Fake Love", 257, "Wizkid", "Duncan Mighty")
        val fakeLoveSong = s("Znu_IfaomMY", "Fake Love (feat. Duncan Mighty & WizKid)", 247, "Fake Love (feat. Duncan Mighty & WizKid)", "StarBoy")
        val fakeLoveOther = s("lhLOmM40CgE", "Fake Love", 202, "Fake Love", "ColdBoyz")
        assertEquals("Znu_IfaomMY", pick(fakeLoveVideo, fakeLoveSong, fakeLoveOther))

        // Another artist's remix/freestyle still doesn't match even if it names the artist.
        assertNull(pick(socoVideo, s("x", "Soco (Remix) (feat. Wizkid)", 256, "a", "Starboy")))
        // Someone else's song with no shared artist stays unmatched.
        assertNull(pick(socoVideo, socoOther))
    }

    // 2. Stage-name changes share the same YouTube artist channel ID:
    //    Diddy / Puff Daddy "It's All About the Benjamins" (0c58ppLPJcQ).
    @Test fun sameArtistChannelIdMatchesAcrossStageNameChanges() {
        val diddyId = "UCa7UEhon5aHfncjkOWgwRDA"
        val benjVideo = v(
            "0c58ppLPJcQ",
            "It's All About the Benjamins (feat. The Notorious B.I.G., Lil' Kim & The Lox) [Remix]",
            270,
            ArtistRef("Diddy", diddyId),
        )
        val benjSong1 = s(
            "lHok7RqmDvI",
            "It's All About the Benjamins [Remix] (feat. Notorious B.I.G., Lil' Kim & The Lox)",
            279,
            "No Way Out",
            ArtistRef("Puff Daddy & The Family", diddyId),
        )
        val benjSong2 = s(
            "Qfum1JdJwfg",
            "It's All About the Benjamins [Remix] (feat. The Lox, Lil' Kim & The Notorious B.I.G.)",
            279,
            "No Way Out",
            ArtistRef("Puff Daddy", diddyId),
        )
        assertEquals("lHok7RqmDvI", pick(benjVideo, benjSong1, benjSong2))

        // Own-channel length allowance also follows the shared artist channel ID.
        val longBenj = benjVideo.copy(durationSec = 440) // 161 s longer, within 240 s own-channel allowance
        assertEquals("lHok7RqmDvI", pick(longBenj, benjSong1))

        // A different channel ID with a different name is still refused.
        val impostor = benjSong1.copy(artists = listOf(ArtistRef("Puff Daddy Tribute", "UCother")))
        assertNull(pick(benjVideo, impostor))
    }

    // 3. Non-English official clip words in VIDEO_WORDS:
    //    Maes "Dragovic (Clip Officiel)" (8oSEnA2vwn4).
    @Test fun nonEnglishOfficialClipWordsAreIgnored() {
        val dragovicSong = s("PrqTg3KPTLo", "Dragovic", 171, "Les derniers salopards", "Maes")
        assertEquals("PrqTg3KPTLo", pick(v("8oSEnA2vwn4", "Dragovic (Clip Officiel)", 173, "Maes"), dragovicSong))
        assertEquals("PrqTg3KPTLo", pick(v("x", "Dragovic (Offizielles Musikvideo)", 173, "Maes"), dragovicSong))
        assertEquals("PrqTg3KPTLo", pick(v("x", "Dragovic (Video Ufficiale)", 173, "Maes"), dragovicSong))
        assertEquals("PrqTg3KPTLo", pick(v("x", "Dragovic (Vidéo Officielle)", 173, "Maes"), dragovicSong))
        // No bogus second take search for "(Clip Officiel)".
        assertNull(YouTubeMusic.songForVideoTakeQuery(v("8oSEnA2vwn4", "Dragovic (Clip Officiel)", 173, "Maes")))
        // A remix tagged "(Remix Officiel)" still stays a remix.
        assertNull(pick(v("x", "Dragovic (Remix Officiel)", 173, "Maes"), dragovicSong))
    }

    // 4. "(Bonus)" / "(Bonus Track)" release tags when no plain title exists:
    //    P-Square "Personally" (ttdU19Kwce8).
    @Test fun bonusTrackReleaseTagMatchesWhenNoPlainTitleExists() {
        val bonus = s("I4gJzVJoyFE", "Personally (Bonus)", 193, "Double Trouble", "P-Square")
        val remix = s("v3n605gJvG0", "Personally (Remix)", 183, "Personally (Remix)", "Ecool", "KiDi")
        assertEquals("I4gJzVJoyFE", pick(v("ttdU19Kwce8", "Personally (Official Video)", 197, "P-Square"), bonus, remix))
        val bonusTrack = s("b2", "Personally (Bonus Track)", 193, "Double Trouble", "P-Square")
        assertEquals("b2", pick(v("ttdU19Kwce8", "Personally (Official Video)", 197, "P-Square"), bonusTrack))
        // Plain title still wins if one exists.
        val plain = s("p1", "Personally", 195, "Double Trouble", "P-Square")
        assertEquals("p1", pick(v("ttdU19Kwce8", "Personally (Official Video)", 197, "P-Square"), bonus, plain))
    }

    // 5. Unbracketed "ft" / "feat" without a period:
    //    Skales "Temper (Remix) ft Burna Boy" (NDlP7cwNmr4).
    @Test fun openFeaturingWithoutDotIsStripped() {
        val temperVideo = v("NDlP7cwNmr4", "Temper (Remix) ft Burna Boy (feat. Burna Boy)", 229, "Skales")
        val temperRemix = s("n1sDQlMQS1k", "Temper (Remix) (feat. Burna Boy)", 233, "The Never Say Never Guy", "Skales")
        val temperPlain = s("NTGnRL_wzbk", "Temper", 237, "Temper", "Skales")
        assertEquals("n1sDQlMQS1k", pick(temperVideo, temperRemix, temperPlain))
        // Still never swallows a take word after "ft " or touches words like "Feature".
        assertNull(pick(v("x", "Temper ft Burna Boy Live", 233, "Skales"), temperPlain))
        assertNull(pick(v("x", "Double Feature", 200, "Artist"), s("y", "Double", 200, "Album", "Artist")))
    }

    // 6. Remaster edition brackets ("[2007 Remaster]", "(Remastered)"):
    //    The Notorious B.I.G. "Dead Wrong" (oiPV4yXgL08).
    @Test fun remasterBracketsAreNotAnotherRecording() {
        val remaster = s("Z380jNJbFO8", "Dead Wrong [2007 Remaster] (feat. Eminem)", 298, "Greatest Hits", "The Notorious B.I.G.")
        assertEquals("Z380jNJbFO8", pick(v("oiPV4yXgL08", "Dead Wrong (Official Music Video) (feat. Eminem)", 244, "The Notorious B.I.G."), remaster))
        assertEquals("Z380jNJbFO8", pick(v("x", "Dead Wrong", 295, "The Notorious B.I.G."), remaster))
        // Without "Official Video" in the row title, pickSongForVideo waits on watch-page confirmation.
        val rowVideo = v("oiPV4yXgL08", "Dead Wrong (feat. Eminem)", 244, "The Notorious B.I.G.")
        assertNull(pick(rowVideo, remaster))
        assertEquals(true, YouTubeMusic.waitsOnOfficialVideo(rowVideo, listOf(remaster)))
        assertEquals("Z380jNJbFO8", YouTubeMusic.pickSongForVideo(rowVideo, listOf(remaster), officialVideo = true)?.id)
        // Live remasters or remixes stay separate recordings.
        assertNull(pick(v("x", "Dead Wrong", 295, "The Notorious B.I.G."), s("l", "Dead Wrong (Live 2007 Remaster)", 295, "Live", "The Notorious B.I.G.")))
        assertNull(pick(v("x", "Dead Wrong", 295, "The Notorious B.I.G."), s("r", "Dead Wrong (2007 Remix)", 295, "Remixes", "The Notorious B.I.G.")))
    }

    // 7. Tie-breaking by featured artists named in the video title:
    //    Falz & Simi "Soldier" (Co2sqJSzbFI) picks studio album track 1dR2UOXSsH0 (205s, Falz & Simi)
    //    over the 286s video-audio upload Tyqdz98HIik (286s, Falz only).
    @Test fun candidateCreditingFeaturedArtistDirectlyBeatsVideoLengthDuplicate() {
        val video = v("Co2sqJSzbFI", "Soldier (Official Music Video) (feat. SIMI)", 286, "Falz")
        val albumTrack = s("1dR2UOXSsH0", "Soldier", 205, "Stories That Touch", "Falz", "Simi")
        val videoRip = s("Tyqdz98HIik", "Soldier (feat. Simi)", 286, "Falz", "Falz")
        assertEquals("1dR2UOXSsH0", pick(video, albumTrack, videoRip))
    }

    // 8. SearchRank video-card swap to studio song for Soco (featured artist in song title)
    //    and Old Town Road (unbracketed "ft." on video card).
    @Test fun searchTopReplacesVideoCardWhenArtistIsFeaturedOrOpenFeat() {
        val socoVideo = SongItem(v("1VrWaED18_g", "Soco (feat. Wizkid, Ceeza Milli & Terri)", 263, "Wizkid", "Ceeza Milli", "Terri"), plays = 169_000_000)
        val socoSong = SongItem(s("eLMYEX__7xU", "Soco (feat. Wizkid, Ceeza Milli, Spotless & Terri)", 256, "Soco", "Starboy"), plays = 286_000_000)
        val r1 = SearchRank.rank(
            "soco wizkid",
            listOf(SearchFilter.SONGS to listOf(socoSong), SearchFilter.VIDEOS to listOf(socoVideo)),
            card = socoVideo,
        )
        assertEquals("eLMYEX__7xU", r1.top?.id)

        val otrVideo = SongItem(v("w2Ov5jzm3j8", "Old Town Road (Official Movie) ft. Billy Ray Cyrus", 309, "Lil Nas X"), plays = 740_000_000)
        val otrSong = SongItem(s("TxcmdhjmnEE", "Old Town Road (Remix) (feat. Billy Ray Cyrus)", 158, "7", "Lil Nas X"), plays = 4_100_000_000)
        val r2 = SearchRank.rank(
            "old town road",
            listOf(SearchFilter.SONGS to listOf(otrSong), SearchFilter.VIDEOS to listOf(otrVideo)),
            card = otrVideo,
        )
        assertEquals("TxcmdhjmnEE", r2.top?.id)

        // An unrelated artist's song of the same title never replaces the video card.
        val otherSong = SongItem(s("other", "Soco (feat. Someone Else)", 200, "Other", "Other Artist"), plays = 500_000)
        val r3 = SearchRank.rank(
            "soco wizkid",
            listOf(SearchFilter.SONGS to listOf(otherSong), SearchFilter.VIDEOS to listOf(socoVideo)),
            card = socoVideo,
        )
        assertEquals("1VrWaED18_g", r3.top?.id)
    }

    // 9. When signed in and pairPlaylist already checked YouTube's pairing, songForVideo(usePairing = false)
    //    goes straight to search without burning extra "next" requests.
    @Test fun songForVideoCanSkipRedundantNextPairing() = runBlocking {
        val endpoints = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val ep = chain.request().url.encodedPath.substringAfter("/youtubei/v1/", "")
            if (ep.isNotEmpty()) endpoints += ep
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }).build()
        val signedInAccount = object : AccountSettings {
            override val cookie = "SAPISID=abc"
            override val authUser = 0
            override val visitorData = "v"
            override val dataSyncId = ""
            override val contentCountry = ""
            override val isLoggedIn = true
        }
        val ytm = YouTubeMusic(InnerTube(http, { signedInAccount }, {}))
        val video = v("VYOjWnS4cMY", "This Is America (Official Video)", 245, "Childish Gambino")
        ytm.songForVideo(video, usePairing = false)
        assertEquals(emptyList<String>(), endpoints.filter { it == "next" })
        assertEquals(true, endpoints.contains("search"))
    }
}
