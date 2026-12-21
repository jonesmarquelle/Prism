package com.prism.music

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GitHub #558 changes how a music video moves on after YouTube refuses its link. Songs must resolve exactly as before:
 * each case here drives one refusal sequence for a song (403s and a 410, each told twice as the stream and the player
 * do; then the last link plays and another song is asked for) and compares every player request and every link with
 * the transcript recorded on main before the change (commit f784b114). Three run the same after a music video's own
 * refusals, so the state they share (the way kept for the network, the IPv4-only step) is checked too. The same id as a
 * music video and as a song: a song taking the lookup made for its music video (recorded on main), and the song after
 * its own music video's refusals (see SAME_ID_*).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongStreamsUnchanged558Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var yt: StreamFakeYouTube? = null

    @After fun close() { yt?.close() }

    private fun fake(account: Boolean, vararg status: Pair<String, String>) =
        StreamFakeYouTube(context, account, status.toMap().toMutableMap()).also { yt = it; it.streams.servedPausesMs = emptyList() }

    /** The answers given before the song's sequence began: its links are numbered from its own first answer. */
    private var base = 0

    private fun linkOf(url: String): String {
        val u = Uri.parse(url)
        val n = u.getQueryParameter("ei")!!.removePrefix("answer").toInt() - base
        return "${u.getQueryParameter("c")}/answer$n${if (u.getQueryParameter("prism_v4") != null) " v4" else ""}"
    }

    /**
     * [id] looked up, its link refused with each of [codes] in turn (told as the stream and as the player tell it). Asked
     * for as [ask] (another id whose picked version [id] is), as the sound beside its music video when [leg].
     */
    private fun songRounds(yt: StreamFakeYouTube, id: String, codes: List<Int>, ask: String = id, leg: Boolean = false): String {
        base = yt.answers()
        val out = mutableListOf<String>()
        var last: String? = null
        for (code in codes) {
            val r = runCatching { yt.streams.resolve(ask, videoLeg = leg) }.getOrElse { out += "fails"; null } ?: continue
            out += linkOf(r.audioUrl)
            last = r.audioUrl
            yt.streams.fetched(r.audioUrl.toHttpUrl(), code, null)
            yt.streams.invalidate(id, refused = code == 403) // ForgetOnForbidden
            yt.streams.invalidate(id, refused = code == 403) // PlaybackService's retry
        }
        runCatching { yt.streams.resolve(ask, videoLeg = leg) }.onSuccess { out += linkOf(it.audioUrl); last = it.audioUrl }.onFailure { out += "fails" }
        // The last link plays: kept for this network when it came after a refusal; the next song shows it.
        last?.let { yt.streams.fetched(it.toHttpUrl(), 200, null) }
        runCatching { yt.streams.resolve("songB") }.onSuccess { out += "songB " + linkOf(it.audioUrl) }.onFailure { out += "songB fails" }
        return out.joinToString(", ") + " | asked: " + yt.asked.joinToString(", ")
    }

    /** A music video refused [rounds] times, both of its links told, as the picture's stream and the player tell it. */
    private fun videoRefused(yt: StreamFakeYouTube, id: String, codes: List<Int>) {
        for (code in codes) {
            val r = runCatching { yt.streams.resolve(id, withVideo = true) }.getOrNull() ?: continue
            r.videoUrl?.let { yt.streams.fetched(it.toHttpUrl(), code, null) }
            yt.streams.fetched(r.audioUrl.toHttpUrl(), code, null)
            yt.streams.invalidate(id, refused = code == 403) // the picture's ForgetOnForbidden
            yt.streams.invalidate(id, refused = code == 403) // the sound's
            yt.streams.invalidate(id, refused = true) // PlaybackService's video retry
        }
        yt.asked.clear()
    }

    private val codes = listOf(403, 403, 410, 403, 403, 403)

    private fun check(case: String, expected: String, actual: String) {
        println("[558 golden] $case: $actual")
        assertEquals(case, expected, actual)
    }

    @Test fun signedIn() = check("signed in", SIGNED_IN, songRounds(fake(true), "songA", codes))

    @Test fun signedOut() = check("signed out", SIGNED_OUT, songRounds(fake(false), "songA", codes))

    @Test fun signedInWhereTheVisionOsAppGetsABotCheck() =
        check("bot check", BOT_CHECK, songRounds(fake(true, "VISIONOS" to StreamFakeYouTube.BOT), "songA", codes))

    @Test fun signedInAfterAMusicVideosRefusals() {
        val yt = fake(true)
        videoRefused(yt, "vidX", listOf(403, 403, 410, 403, 403))
        check("signed in after a video", AFTER_VIDEO_SIGNED_IN, songRounds(yt, "songA", codes))
    }

    @Test fun signedOutAfterAMusicVideosRefusals() {
        val yt = fake(false)
        videoRefused(yt, "vidX", listOf(403, 403, 410, 403, 403))
        check("signed out after a video", AFTER_VIDEO_SIGNED_OUT, songRounds(yt, "songA", codes))
    }

    @Test fun botCheckAfterAMusicVideosRefusals() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        videoRefused(yt, "vidX", listOf(403, 403, 410, 403, 403))
        check("bot check after a video", AFTER_VIDEO_BOT_CHECK, songRounds(yt, "songA", codes))
    }

    // ------------------------------------------------------------------ a version picked for a music video

    /**
     * The listener picked a plain song (songP) as the version of a music video (vidV), then opened vidV as its video: its
     * sound's leg (`prism://audio/vidV?leg=video`) plays songP. That is songP's lookup, a song's, exactly as on main.
     */
    private fun versionRounds(yt: StreamFakeYouTube): String {
        yt.streams.versionOf = { if (it == "vidV") "songP" else null }
        return songRounds(yt, "songP", codes, ask = "vidV", leg = true)
    }

    @Test fun signedInAVersionPickedForAMusicVideoIsLookedUpAsASong() =
        check("signed in, a video's picked version", SIGNED_IN.replace("songA", "songP"), versionRounds(fake(true)))

    @Test fun signedOutAVersionPickedForAMusicVideoIsLookedUpAsASong() =
        check("signed out, a video's picked version", SIGNED_OUT.replace("songA", "songP"), versionRounds(fake(false)))

    @Test fun botCheckAVersionPickedForAMusicVideoIsLookedUpAsASong() =
        check("bot check, a video's picked version", BOT_CHECK.replace("songA", "songP"), versionRounds(fake(true, "VISIONOS" to StreamFakeYouTube.BOT)))

    // ------------------------------------------------------------------ the same id as a music video and as a song

    /** [id] asked for as a music video ahead of time (`prefetchVideo`), nothing refused: the song then takes its lookup. */
    private fun prefetchedAsVideo(yt: StreamFakeYouTube, id: String) {
        yt.streams.resolve(id, withVideo = true)
        yt.asked.clear()
    }

    @Test fun signedInTheSameIdAsAudioOnlyAfterItsVideosRefusals() {
        val yt = fake(true)
        videoRefused(yt, "vidS", listOf(403, 403, 410, 403, 403))
        check("signed in, same id after its video", SAME_ID_SIGNED_IN, songRounds(yt, "vidS", codes))
    }

    @Test fun signedOutTheSameIdAsAudioOnlyAfterItsVideosRefusals() {
        val yt = fake(false)
        videoRefused(yt, "vidS", listOf(403, 403, 410, 403, 403))
        check("signed out, same id after its video", SAME_ID_SIGNED_OUT, songRounds(yt, "vidS", codes))
    }

    @Test fun botCheckTheSameIdAsAudioOnlyAfterItsVideosRefusals() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        videoRefused(yt, "vidS", listOf(403, 403, 410, 403, 403))
        check("bot check, same id after its video", SAME_ID_BOT_CHECK, songRounds(yt, "vidS", codes))
    }

    @Test fun signedInASongOnceLookedUpAsAMusicVideo() {
        val yt = fake(true)
        prefetchedAsVideo(yt, "vidP")
        check("signed in, prefetched as a video", PREFETCHED_SIGNED_IN, songRounds(yt, "vidP", codes))
    }

    @Test fun signedOutASongOnceLookedUpAsAMusicVideo() {
        val yt = fake(false)
        prefetchedAsVideo(yt, "vidP")
        check("signed out, prefetched as a video", PREFETCHED_SIGNED_OUT, songRounds(yt, "vidP", codes))
    }

    @Test fun botCheckASongOnceLookedUpAsAMusicVideo() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        prefetchedAsVideo(yt, "vidP")
        check("bot check, prefetched as a video", PREFETCHED_BOT_CHECK, songRounds(yt, "vidP", codes))
    }

    private companion object {
        // Recorded on main (f784b114), before #558's change; answers numbered from the song's first (the video's own
        // refusals before it are #558's to change, and how many answers they took).
        const val SIGNED_IN =
            "VISIONOS/answer1, VISIONOS/answer2 v4, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, TV_SAMSUNG/answer7, songB TV_SAMSUNG/answer8 | asked: VISIONOS songA, VISIONOS songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songB"
        const val SIGNED_OUT =
            "VISIONOS/answer1, VISIONOS/answer2 v4, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, TV_SAMSUNG/answer7, songB VISIONOS/answer8 | asked: VISIONOS songA, VISIONOS songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, VISIONOS songB"
        const val BOT_CHECK =
            "TV_SAMSUNG/answer1, TV_SAMSUNG/answer2 v4, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, TV_SAMSUNG/answer7, songB TV_SAMSUNG/answer8 | asked: VISIONOS songA, VISIONOS songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songB"
        const val AFTER_VIDEO_SIGNED_IN =
            "VISIONOS/answer1, TV_SAMSUNG/answer2, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, TV_SAMSUNG/answer7, songB TV_SAMSUNG/answer8 | asked: VISIONOS songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songB"
        const val AFTER_VIDEO_SIGNED_OUT =
            "VISIONOS/answer1, TV_SAMSUNG/answer2, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, TV_SAMSUNG/answer7, songB VISIONOS/answer8 | asked: VISIONOS songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, VISIONOS songB"
        const val AFTER_VIDEO_BOT_CHECK =
            "TV_SAMSUNG/answer1, TV_SAMSUNG/answer2, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, TV_SAMSUNG/answer7, songB TV_SAMSUNG/answer8 | asked: TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songA, TV_SAMSUNG songB"
        // A song taking the lookup made for its id as a music video ahead of time (prefetchVideo): recorded on main too.
        const val PREFETCHED_SIGNED_IN =
            "VISIONOS/answer0, VISIONOS/answer1 v4, TV_SAMSUNG/answer2, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, songB TV_SAMSUNG/answer7 | asked: VISIONOS vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG songB"
        const val PREFETCHED_SIGNED_OUT =
            "VISIONOS/answer0, VISIONOS/answer1 v4, TV_SAMSUNG/answer2, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, songB VISIONOS/answer7 | asked: VISIONOS vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, VISIONOS songB"
        const val PREFETCHED_BOT_CHECK =
            "TV_SAMSUNG/answer0, TV_SAMSUNG/answer1 v4, TV_SAMSUNG/answer2, TV_SAMSUNG/answer3, TV_SAMSUNG/answer4, TV_SAMSUNG/answer5, TV_SAMSUNG/answer6, songB TV_SAMSUNG/answer7 | asked: TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG vidP, TV_SAMSUNG songB"

        // The same id as a song after its own music video's refusals. On main (f784b114) the video's refusals went the
        // song's way and left the id's song state behind (refused directly, "only the account plays it"), so its song
        // began at TV_SAMSUNG: "TV_SAMSUNG/answer1, ... TV_SAMSUNG/answer7, songB TV_SAMSUNG/answer8" (signed in and with
        // a bot check), and the same with "songB VISIONOS/answer8" signed out. #558 takes exactly that away: a music
        // video's refusals leave no song state, only what they say of the network (IPv4 doesn't help here). So the song
        // now goes as main's song did after another id's music video was refused (AFTER_VIDEO_*), name for name.
        val SAME_ID_SIGNED_IN = AFTER_VIDEO_SIGNED_IN.replace("songA", "vidS")
        val SAME_ID_SIGNED_OUT = AFTER_VIDEO_SIGNED_OUT.replace("songA", "vidS")
        val SAME_ID_BOT_CHECK = AFTER_VIDEO_BOT_CHECK.replace("songA", "vidS")
    }
}
