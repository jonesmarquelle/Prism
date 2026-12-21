package com.prism.music

import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * I219 (#588, 1.8.9.5): "Choosin' Texas" (Ella Langley) kept its music video's sound: the artist's own video runs 422 s
 * for the 232 s song (190 s over, the own-channel limit was 180 s). Fixed inputs from YouTube Music, signed out, 2026-12-06.
 */
class StudioTrackI219Test {
    private fun v(id: String, title: String, sec: Int, vararg artists: String) =
        Song(id, title, artists.map { ArtistRef(it) }, durationSec = sec, isVideo = true)
    private fun s(id: String, title: String, sec: Int, album: String, vararg artists: String) =
        Song(id, title, artists.map { ArtistRef(it) }, AlbumRef(album), durationSec = sec)

    private val choosin = listOf(
        s("xukbqwRuN5w", "Choosin' Texas", 232, "Dandelion", "Ella Langley"),
        s("3sjdFsjyjiE", "Choosin' Texas", 167, "Choosin' Texas", "Deerock"),
        s("KOGU-MD_mzo", "Choosin' Texas (Acoustic Version)", 237, "Choosin' Texas (Acoustic Version)", "Franklyn Jay"),
    )

    @Test fun ownChannelVideo190SecondsLongerFindsItsSong() {
        assertEquals("xukbqwRuN5w", YouTubeMusic.pickSongForVideo(v("nUsrYVxrDwI", "Choosin' Texas", 422, "Ella Langley"), choosin)?.id)
    }

    @Test fun anotherChannelOrAnotherArtistStillRefused() {
        assertNull(YouTubeMusic.pickSongForVideo(v("x", "Choosin' Texas", 422, "Some Fan Channel"), choosin))
        // Over the own-channel limit.
        assertNull(YouTubeMusic.pickSongForVideo(v("x", "Choosin' Texas", 475, "Ella Langley"), choosin))
        // The other artist's song of the same name isn't taken for Ella's video.
        assertNull(YouTubeMusic.pickSongForVideo(v("x", "Choosin' Texas", 170, "Ella Langley"), choosin.drop(1).take(1)))
    }

    @Test fun editionTagInBracketsIsNotAnotherRecording() {
        val gin = listOf(s("1TqQvCdGSPk", "Gin and Juice", 212, "Doggystyle", "Snoop Dogg"))
        for (tag in listOf("(Explicit)", "[Explicit]", "(Clean)", "(Uncensored)", "(Explicit Version)".replace(" Version", ""))) {
            assertEquals(tag, "1TqQvCdGSPk", YouTubeMusic.pickSongForVideo(v("x", "Gin And Juice $tag", 265, "Snoop Dogg"), gin)?.id)
        }
        // And the song's own tag.
        val tagged = listOf(s("a", "Gin and Juice (Explicit)", 212, "Doggystyle", "Snoop Dogg"))
        assertEquals("a", YouTubeMusic.pickSongForVideo(v("x", "Gin And Juice", 265, "Snoop Dogg"), tagged)?.id)
    }

    @Test fun otherBracketsStillTellRecordingsApart() {
        val gin = listOf(s("1TqQvCdGSPk", "Gin and Juice", 212, "Doggystyle", "Snoop Dogg"))
        assertNull(YouTubeMusic.pickSongForVideo(v("x", "Gin And Juice (Remix)", 212, "Snoop Dogg"), gin))
        assertNull(YouTubeMusic.pickSongForVideo(v("x", "Gin And Juice (Acoustic)", 212, "Snoop Dogg"), gin))
        // A song named "Clean" keeps its name.
        assertEquals("c", YouTubeMusic.pickSongForVideo(v("x", "Clean", 200, "Taylor Swift"), listOf(s("c", "Clean", 200, "1989", "Taylor Swift")))?.id)
    }

    // The later list (nine songs): rows recorded from YouTube Music, signed out, 2026-12-06.

    private fun pick(video: Song, vararg songs: Song) = YouTubeMusic.pickSongForVideo(video, songs.toList())?.id

    @Test fun aVideosOwnCutAndEditionBracketsAreNotAnotherRecording() {
        val men = s("rpr_AnXCWus", "Many Men (Wish Death)", 257, "Get Rich Or Die Tryin'", "50 Cent")
        assertEquals(men.id, pick(v("5D3crqpClPY", "Many Men (Wish Death) (Dirty Version)", 298, "50 Cent"), men))
        val cream = s("QWfHUU4tz5c", "C.R.E.A.M. (feat. Method Man, Raekwon, Inspectah Deck & Buddha Monk)", 247, "Enter the Wu-Tang (36 Chambers)", "Wu-Tang Clan")
        assertEquals(cream.id, pick(v("PBwAxmrE194", "C.R.E.A.M. (Official HD Video - Edited)", 243, "Wu-Tang Clan"), cream))
        val worst = s("Yo4ByxwXJps", "WORST DAY", 188, "I NEVER LIKED YOU", "Future")
        assertEquals(worst.id, pick(v("o8Y9GMhIZLQ", "Worst Day (Official Music Video – Extended Version)", 261, "Future"), worst))
        val tuff = s("mEEWebgoDUg", "Nkemakonam", 240, "Nkemakonam", "TUFF KING")
        assertEquals(tuff.id, pick(v("vEJAYvYnGDw", "TUFF KING - NKEMAKONAM (THE MOVIE) OFFICIAL VIDEO", 258, "TUFF KING"), tuff))
        // Without "video" in the bracket an extended or remixed take stays its own.
        assertNull(pick(v("x", "Worst Day (Extended Version)", 261, "Future"), worst))
        assertNull(pick(v("x", "Worst Day (Version)", 190, "Future"), worst))
        assertNull(pick(v("x", "Worst Day (Remix Video)", 190, "Future"), worst))
    }

    @Test fun aSongSoldOnlyAsItsRadioEditIsTheSong() {
        val edit = s("SXoQHp2cQQc", "Alors on danse (Radio Edit)", 208, "Alors On Danse", "Stromae")
        val sped = s("sSJOmdIXbnU", "Alors on danse (Sped Up)", 191, "Alors on danse (Versions)", "easethepain")
        assertEquals(edit.id, pick(v("VHoT4N43jK8", "Alors on danse", 235, "Stromae"), sped, edit))
        // The plain title wins where there is one; another artist's radio edit or a remix never counts.
        val plain = s("p", "Alors on danse", 207, "Cheese", "Stromae")
        assertEquals("p", pick(v("VHoT4N43jK8", "Alors on danse", 208, "Stromae"), edit, plain))
        assertNull(pick(v("x", "Alors on danse", 235, "Someone Else"), edit))
        assertNull(pick(v("x", "Alors on danse", 235, "Stromae"), sped.copy(artists = edit.artists)))
    }

    @Test fun aSungHookAndAnOpenFeaturingAreNotPartOfTheName() {
        val original = s("tQ2l9zKInDY", "love nwantiti (ah ah ah)", 146, "CKay The First", "CKay")
        val remix = s("g1uXkazyKOs", "love nwantiti (ah ah ah) [Remix] (feat. Kuami Eugene & Joeboy)", 189, "love nwantiti (ah ah ah) [Remix]", "CKay")
        assertEquals(remix.id, pick(v("wYUFksYkgos", "CKay - Love Nwantiti Remix ft. Joeboy & Kuami Eugene (Lyric Video)", 189, "CKay"), original, remix))
        assertEquals(original.id, pick(v("x", "CKay - Love Nwantiti (Official Video)", 150, "CKay"), original, remix))
        // A remix this isn't: its own name stays.
        assertNull(pick(v("MxjrsDV8Aeo", "love nwantiti [German Remix] (feat. ElGrandeToto)", 171, "CKay"), original, remix))
    }

    /** Second read (Neon): an open "ft. …" that runs into a take word, and other takes' brackets, stay another recording. */
    @Test fun anOpenFeaturingNeverSwallowsATakeAndOtherTakesStayApart() {
        val water = s("w", "Water", 200, "Water", "Tyla")
        assertEquals("w", pick(v("x", "Water ft. Travis Scott", 201, "Tyla"), water))
        for (title in listOf(
            "Water ft. Travis Scott Remix", "Water featuring Travis Scott Acoustic", "Water feat. Travis Scott Live",
            "Water ft. Travis Scott Sped Up", "Water (Official Video) (Live at Wembley)", "Water (Original Mix)",
            "Water (Full Version)", "Water (The Movie Version)", "Water (Extended Mix)",
        )) assertNull(title, pick(v("x", title, 201, "Tyla"), water))
        // A cut-down official video of a live take isn't the studio song.
        val beautiful = s("F4yb0CBd4I4", "Beautiful", 393, "Relapse (Deluxe)", "Eminem")
        assertNull(pick(v("x", "Beautiful (Official Music Video) (Live)", 255, "Eminem"), beautiful))
    }

    @Test fun aMatchOnTheFirstSearchAsksNoSecond() = kotlinx.coroutines.runBlocking {
        val yt = FakeYouTube(signedIn = false) { _, _ -> 200 to "{}" }
        yt.ytm.songForVideo(v("x", "Water", 201, "Tyla"))
        // No bracket that names a take: never a second search.
        assertEquals(listOf("Water Tyla"), yt.sentTo("search").map { it["query"].toString().trim('"') })
    }

    @Test fun anOfficialVideoMayBeACutDownEditOfALongSong() {
        val beautiful = s("F4yb0CBd4I4", "Beautiful", 393, "Relapse (Deluxe)", "Eminem")
        assertEquals(beautiful.id, pick(v("lgT1AidzRWM", "Beautiful (Official Music Video)", 255, "Eminem"), beautiful))
        // Not called the official video, not the artist's channel, or under three fifths of the song: refused.
        assertNull(pick(v("x", "Beautiful", 255, "Eminem"), beautiful))
        assertNull(pick(v("x", "Eminem - Beautiful (Official Music Video)", 255, "Eminem Fans"), beautiful))
        assertNull(pick(v("x", "Beautiful (Official Music Video)", 230, "Eminem"), beautiful))
    }

    @Test fun nothingFoundAsksOnceMoreWithTheRemixsName() = kotlinx.coroutines.runBlocking {
        val yt = FakeYouTube(signedIn = false) { _, _ -> 200 to "{}" }
        assertNull(yt.ytm.songForVideo(v("eUDHpxSr8o4", "Water (Remix)", 201, "Tyla", "Travis Scott")))
        assertEquals(listOf("Water Tyla", "Water (Remix) Tyla"), yt.sentTo("search").map { it["query"].toString().trim('"') })
    }

    @Test fun aRemixIsAskedForByItsName() {
        val video = v("eUDHpxSr8o4", "Water (Remix)", 201, "Tyla", "Travis Scott")
        assertEquals("Water Tyla", YouTubeMusic.songForVideoQuery(video))
        assertEquals("Water (Remix) Tyla", YouTubeMusic.songForVideoTakeQuery(video))
        // Nothing to add for a video's own words.
        assertNull(YouTubeMusic.songForVideoTakeQuery(v("x", "Worst Day (Official Music Video) (feat. A)", 200, "Future")))
        assertNull(YouTubeMusic.songForVideoTakeQuery(v("x", "Water", 200, "Tyla")))
    }
}
