package com.prism.music

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.stream.ResolvedStream
import com.prism.music.data.stream.SongStreamException
import com.prism.music.data.stream.VideoNoWayLeftException
import com.prism.music.data.stream.VideoRefusals
import com.prism.music.playback.NoteVideoLegFailures
import com.prism.music.playback.videoRetry
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GitHub #558: signed in, on a network where the visionOS app got "confirm you're not a bot", every music video came
 * from the account's first client (the older TV app as a Samsung TV), whose links YouTube refused for music videos (it
 * took them for songs). Each lookup after a refusal asked that client again, so every video failed and went back to its
 * song. Now a music video's refused way isn't asked again for it: the next lookup asks the ways it hasn't refused, and
 * when none is left the video ends at once and its song plays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicVideoRefusal558Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var yt: StreamFakeYouTube? = null

    @After fun close() { yt?.close() }

    private fun fake(account: Boolean, vararg status: Pair<String, String>) =
        StreamFakeYouTube(context, account, status.toMap().toMutableMap()).also { yt = it; it.streams.servedPausesMs = emptyList() }

    private fun client(r: ResolvedStream) = Uri.parse(r.videoUrl!!).getQueryParameter("c")
    private fun ipv4(r: ResolvedStream) = Uri.parse(r.videoUrl!!).getQueryParameter("prism_v4") != null

    /**
     * [r]'s links refused with [code], told as the app tells it: the stream's watcher ([fetched]) for each of the picture
     * and the sound, each leg's [ForgetOnForbidden] (403 counted as refused, a 410 not), then the player's video retry.
     */
    private fun refuse(yt: StreamFakeYouTube, id: String, r: ResolvedStream, code: Int) {
        yt.streams.fetched(r.videoUrl!!.toHttpUrl(), code, null)
        yt.streams.fetched(r.audioUrl.toHttpUrl(), code, null)
        yt.streams.invalidate(id, refused = code == 403)
        yt.streams.invalidate(id, refused = code == 403)
        yt.streams.invalidate(id, refused = true)
    }

    private fun video(yt: StreamFakeYouTube, id: String) = yt.streams.resolve(id, withVideo = true)

    private fun noWayLeft(yt: StreamFakeYouTube, id: String) {
        try {
            video(yt, id)
            fail("no way was left: ${yt.asked}")
        } catch (e: Exception) {
            assertTrue("ends with no way left: $e", generateSequence(e as Throwable) { it.cause }.any { it is VideoNoWayLeftException })
        }
    }

    private fun count(yt: StreamFakeYouTube, client: String) = yt.asked.count { it.startsWith("$client ") }

    @Test fun signedInTheRefusedClientIsLeftAndTheNextOneAsked() {
        // #558's network: the visionOS app gets a bot check; the account's clients answer.
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val first = video(yt, "vid558")
        assertEquals("TV_SAMSUNG", client(first))
        assertEquals("the account's first client: ${yt.asked}", 1, count(yt, "TV_SAMSUNG"))
        refuse(yt, "vid558", first, 403)
        // A refusal's IPv4-only step, as before: that client once more, over IPv4 only.
        val step = video(yt, "vid558")
        assertTrue("the IPv4-only step", ipv4(step))
        assertEquals(2, count(yt, "TV_SAMSUNG"))
        refuse(yt, "vid558", step, 403)
        val next = video(yt, "vid558")
        assertNotEquals("another client than the refused one: ${yt.asked}", "TV_SAMSUNG", client(next))
        assertEquals("WEB_EMBEDDED", client(next))
        assertEquals("the refused client isn't asked again: ${yt.asked}", 2, count(yt, "TV_SAMSUNG"))
        refuse(yt, "vid558", next, 403)
        val third = video(yt, "vid558")
        assertEquals("then the next one", "TV_OLD", client(third))
        assertEquals(1, count(yt, "TV_OLD"))
        assertEquals("each refused way asked once (TV_SAMSUNG twice: its IPv4 step): ${yt.asked}", 1, count(yt, "WEB_EMBEDDED"))
    }

    @Test fun a410CountsAsARefusalAndTakesNoIpv4Step() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val first = video(yt, "vid410")
        refuse(yt, "vid410", first, 410)
        val next = video(yt, "vid410")
        assertFalse("no IPv4-only step for a 410, as for a song", ipv4(next))
        assertEquals("the next client at once: ${yt.asked}", "WEB_EMBEDDED", client(next))
        assertEquals(1, count(yt, "TV_SAMSUNG"))
    }

    @Test fun theDoubleReportIsOneRefusalAndNeverMakesItAccountOnly() {
        // Signed in, the visionOS app answers: the video comes that way first.
        val yt = fake(true)
        val first = video(yt, "vidTwice")
        assertEquals("VISIONOS", client(first))
        refuse(yt, "vidTwice", first, 403)
        // The second and third reports of the same refusal changed nothing: one IPv4-only step, nothing more.
        val step = video(yt, "vidTwice")
        assertTrue(ipv4(step))
        assertEquals("VISIONOS", client(step))
        refuse(yt, "vidTwice", step, 403)
        // Not "only the account plays it" (on main, the second report put it there): NewPipe (nothing here), then the
        // account's first client, never the visionOS app again.
        val next = video(yt, "vidTwice")
        assertEquals("the account: ${yt.asked}", "TV_SAMSUNG", client(next))
        assertEquals("the visionOS app asked twice in all (its IPv4 step): ${yt.asked}", 2, count(yt, "VISIONOS"))
        refuse(yt, "vidTwice", next, 403)
        // The network said IPv4 doesn't help: no more IPv4-only steps; the next client at once.
        val after = video(yt, "vidTwice")
        assertFalse(ipv4(after))
        assertEquals("WEB_EMBEDDED", client(after))
        assertEquals(1, count(yt, "TV_SAMSUNG"))
        assertEquals(2, count(yt, "VISIONOS"))
    }

    @Test fun signedOutEachWayOnceThenAnEndNeverAnIpv4Loop() {
        // Signed out: the visionOS app, its IPv4-only step, NewPipe (nothing here), #531's TV app signed out, then the end.
        val yt = fake(false)
        val first = video(yt, "vidOut")
        assertEquals("VISIONOS", client(first))
        refuse(yt, "vidOut", first, 403)
        val step = video(yt, "vidOut")
        assertTrue(ipv4(step))
        refuse(yt, "vidOut", step, 403)
        val tv = video(yt, "vidOut")
        assertEquals("#531's TV app, signed out: ${yt.asked}", "TV_SAMSUNG", client(tv))
        val started = System.nanoTime()
        refuse(yt, "vidOut", tv, 403)
        // Its 403 used to start the IPv4-only step over and over (that step can't ask the TV app signed out).
        noWayLeft(yt, "vidOut")
        assertEquals("the TV app asked once: ${yt.asked}", 1, count(yt, "TV_SAMSUNG"))
        assertEquals("no other signed-out client: ${yt.asked}", 0, count(yt, "WEB_EMBEDDED"))
        assertEquals(2, count(yt, "VISIONOS"))
        assertTrue("at once", (System.nanoTime() - started) / 1_000_000 < 5_000)
        // And once more: still the end, with nothing asked again.
        val before = yt.asked.size
        noWayLeft(yt, "vidOut")
        assertEquals(before, yt.asked.size)
    }

    @Test fun signedInEveryWayRefusedEndsAtOnceAndSongsPlayOn() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val seen = mutableListOf<String?>()
        var r: ResolvedStream? = video(yt, "vidAll")
        var rounds = 0
        while (r != null && rounds++ < 20) {
            seen += client(r) + if (ipv4(r)) " v4" else ""
            refuse(yt, "vidAll", r, 403)
            r = try { video(yt, "vidAll") } catch (e: Exception) {
                assertTrue("ends with no way left: $e", generateSequence(e as Throwable) { it.cause }.any { it is VideoNoWayLeftException })
                null
            }
        }
        // TV_SAMSUNG, its IPv4 step, then each other client once; TV (SABR-only in life) and WEB_REMIX answer here too.
        assertEquals("each way once, then the end: $seen ${yt.asked}", 6, seen.size)
        for (c in listOf("WEB_EMBEDDED", "TV_OLD", "TV", "WEB_REMIX")) assertEquals("$c: ${yt.asked}", 1, count(yt, c))
        val before = yt.asked.size
        noWayLeft(yt, "vidAll")
        // The account's clients that weren't refused (here none) would be asked again; none of the refused ones is.
        assertEquals("nothing refused is asked again: ${yt.asked}", before, yt.asked.size)
        // A song plays as ever: the account's first client.
        assertEquals("TV_SAMSUNG", Uri.parse(yt.streams.resolve("songA").audioUrl).getQueryParameter("c"))
    }

    @Test fun clientsThatHaveNothingArePassedAndTheEndComesWhenNoneHas() {
        // The account's other clients have nothing for this video (as in #558's log for songs): after TV_SAMSUNG's
        // refusal there's no link anywhere, so the video ends at once rather than looping on TV_SAMSUNG.
        val yt = fake(
            true, "VISIONOS" to StreamFakeYouTube.BOT, "WEB_EMBEDDED" to StreamFakeYouTube.UNAVAILABLE,
            "TV_OLD" to StreamFakeYouTube.UNPLAYABLE, "TV" to StreamFakeYouTube.UNPLAYABLE, "WEB_REMIX" to StreamFakeYouTube.UNPLAYABLE,
        )
        val first = video(yt, "vidNone")
        refuse(yt, "vidNone", first, 403)
        val step = video(yt, "vidNone")
        refuse(yt, "vidNone", step, 403)
        noWayLeft(yt, "vidNone")
        assertEquals("TV_SAMSUNG once and its IPv4 step: ${yt.asked}", 2, count(yt, "TV_SAMSUNG"))
    }

    @Test fun refusalsAreForgottenOnAnotherNetwork() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val first = video(yt, "vidNet")
        refuse(yt, "vidNet", first, 410)
        assertEquals("WEB_EMBEDDED", client(video(yt, "vidNet")))
        yt.streams.invalidate("vidNet")
        yt.streams.anotherNetwork()
        assertEquals("asked afresh: the usual first client", "TV_SAMSUNG", client(video(yt, "vidNet")))
    }

    @Test fun aSongsRefusalIsNotAMusicVideos() {
        // A song's id never asked for as a music video: its refusal goes the song's way (main's), not the video's.
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val r = yt.streams.resolve("songOnly")
        yt.streams.fetched(r.audioUrl.toHttpUrl(), 410, null)
        yt.streams.invalidate("songOnly", refused = false)
        yt.streams.invalidate("songOnly", refused = false)
        assertEquals("a song asks its usual way again", "TV_SAMSUNG", Uri.parse(yt.streams.resolve("songOnly").audioUrl).getQueryParameter("c"))
        assertEquals(2, count(yt, "TV_SAMSUNG"))
    }

    // ------------------------------------------------------------------ the refusals' memory

    @Test fun theMemoryKeepsEachAccountsWaysAndEveryRefusedLookup() {
        val v = VideoRefusals { 1_000L }
        assertTrue("nothing noted", v.ways("vid", "acc").isEmpty())
        val first = Any()
        v.note("vid", "account:TV_SAMSUNG", "acc", first)
        v.note("vid", "visionOS", "acc", first)
        assertEquals(setOf("account:TV_SAMSUNG", "visionOS"), v.ways("vid", "acc"))
        assertTrue("another sign-in asks afresh", v.ways("vid", "other").isEmpty())
        assertEquals("and asking for it forgets nothing of this one's", setOf("account:TV_SAMSUNG", "visionOS"), v.ways("vid", "acc"))
        // Two lookups' refusals told one after the other (the late one last): both are known as refused (item 5).
        val second = Any()
        v.note("vid", "NewPipe", "acc", second)
        v.note("vid", "visionOS", "acc", first)
        assertTrue(v.refusedFrom("vid", first))
        assertTrue("the earlier lookup isn't hidden by the later report", v.refusedFrom("vid", second))
        assertFalse(v.refusedFrom("vid", Any()))
        repeat(VideoRefusals.LOOKUPS) { v.note("vid", "NewPipe", "acc", Any()) }
        assertFalse("only the last ${VideoRefusals.LOOKUPS} lookups are kept", v.refusedFrom("vid", first))
        v.clear()
        assertTrue(v.ways("vid", "acc").isEmpty())
    }

    @Test fun theMemoryForgetsAfterItsTime() {
        var now = 1_000L
        val v = VideoRefusals { now }
        v.note("vid", "account:TV_SAMSUNG", "acc", Any())
        now += VideoRefusals.FOR_MS - 1
        assertEquals("kept until its time is up", setOf("account:TV_SAMSUNG"), v.ways("vid", "acc"))
        now += 1
        assertTrue("forgotten when it is", v.ways("vid", "acc").isEmpty())
        v.note("vid", "NewPipe", "acc", Any())
        assertEquals("a new refusal starts afresh", setOf("NewPipe"), v.ways("vid", "acc"))
        now += VideoRefusals.FOR_MS / 2
        v.note("vid", "visionOS", "acc", Any())
        now += VideoRefusals.FOR_MS / 2 + 1
        assertEquals("kept for its time after the last one", setOf("NewPipe", "visionOS"), v.ways("vid", "acc"))
    }

    // ------------------------------------------------------------------ the same id as a music video and as a song (item 1)

    @Test fun theSameIdAsAudioOnlyAfterItsVideoEndedPlaysTheSongsWay() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        var r: ResolvedStream? = video(yt, "vidSame")
        while (r != null) {
            refuse(yt, "vidSame", r, 403)
            r = runCatching { video(yt, "vidSame") }.getOrNull()
        }
        noWayLeft(yt, "vidSame")
        // The player goes back to the song: the same id, audio only. It's looked up the song's way (main's), not the video's.
        val song = yt.streams.resolve("vidSame")
        assertEquals("the song's usual way: ${yt.asked}", "TV_SAMSUNG", Uri.parse(song.audioUrl).getQueryParameter("c"))
        // And its own 410 goes the song's way: asked the same way again.
        yt.streams.fetched(song.audioUrl.toHttpUrl(), 410, null)
        yt.streams.invalidate("vidSame", refused = false)
        yt.streams.invalidate("vidSame", refused = false)
        assertEquals("TV_SAMSUNG", Uri.parse(yt.streams.resolve("vidSame").audioUrl).getQueryParameter("c"))
    }

    @Test fun aSongTakingAMusicVideosLookupKeepsItsRefusalsASongs() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        // Looked up ahead as a music video, then played as a song (audio only): the song takes that lookup.
        video(yt, "vidPre")
        val song = yt.streams.resolve("vidPre")
        yt.streams.fetched(song.audioUrl.toHttpUrl(), 410, null)
        yt.streams.invalidate("vidPre", refused = false)
        yt.streams.invalidate("vidPre", refused = false)
        // Not noted as the music video's: its next lookup asks the usual first client again.
        assertEquals("TV_SAMSUNG", client(video(yt, "vidPre")))
    }

    @Test fun theSoundBesideTheVideoIsTheVideosLookup() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        refuse(yt, "vidLeg", video(yt, "vidLeg"), 410)
        // After a refusal the sound's leg may ask first: it goes the video's ways too, and the picture shares its lookup.
        val sound = yt.streams.resolve("vidLeg", videoLeg = true)
        assertEquals("WEB_EMBEDDED", Uri.parse(sound.audioUrl).getQueryParameter("c"))
        assertEquals("WEB_EMBEDDED", client(video(yt, "vidLeg")))
        assertEquals("the refused client isn't asked again: ${yt.asked}", 1, count(yt, "TV_SAMSUNG"))
    }

    @Test fun aSongJoiningAMusicVideosLookupThatFoundNoWayLeftIsLookedUpAfresh() {
        val yt = fake(false)
        refuse(yt, "vidJ", video(yt, "vidJ"), 410)
        yt.asked.clear()
        // The music video's next lookup is held at its first request, and every way has nothing for it, so it ends with
        // no way left; the song (audio only, the same id) asks meanwhile and joins it.
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val songAsked = java.util.Collections.synchronizedList(mutableListOf<String>())
        yt.answerAs = { _, _ -> if (Thread.currentThread().name == "video558") StreamFakeYouTube.UNPLAYABLE else null }
        yt.onAsk = { client, id ->
            when (Thread.currentThread().name) {
                "video558" -> if (entered.count > 0) { entered.countDown(); release.await(10, java.util.concurrent.TimeUnit.SECONDS) }
                "song558" -> songAsked += "$client $id"
            }
        }
        var videoEnd: Throwable? = null
        var song: Result<ResolvedStream>? = null
        val v = Thread({ videoEnd = runCatching { video(yt, "vidJ") }.exceptionOrNull() }, "video558").apply { start() }
        assertTrue("the video's lookup started", entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val s = Thread({ song = runCatching { yt.streams.resolve("vidJ") } }, "song558").apply { start() }
        val until = System.currentTimeMillis() + 10_000
        while (s.state != Thread.State.WAITING && s.isAlive && System.currentTimeMillis() < until) Thread.sleep(5)
        assertEquals("the song joined the video's lookup", Thread.State.WAITING, s.state)
        release.countDown()
        v.join(10_000)
        s.join(10_000)
        assertTrue("the video ends with no way left: $videoEnd", generateSequence(videoEnd) { it.cause }.any { it is VideoNoWayLeftException })
        // The song isn't skipped: it's looked up afresh, once, the way main looks up a song (the visionOS app first).
        val r = song!!.getOrElse { throw AssertionError("the song failed: ${yt.asked}", it) }
        assertEquals("VISIONOS", Uri.parse(r.audioUrl).getQueryParameter("c"))
        assertEquals("one request of its own: ${yt.asked}", listOf("VISIONOS vidJ"), songAsked.toList())
    }

    // ------------------------------------------------------------------ the video's ways write no song state (item 2)

    @Test fun theIpv4StepAsksTheRefusedWayAloneNeverARefusedOne() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        refuse(yt, "vidStep", video(yt, "vidStep"), 410)
        val web = video(yt, "vidStep")
        assertEquals("WEB_EMBEDDED", client(web))
        // WEB_EMBEDDED's 403 starts its IPv4-only step, which finds nothing; the other unrefused clients have nothing.
        for (c in listOf("WEB_EMBEDDED", "TV_OLD", "TV", "WEB_REMIX")) yt.status[c] = StreamFakeYouTube.UNPLAYABLE
        refuse(yt, "vidStep", web, 403)
        noWayLeft(yt, "vidStep")
        assertEquals("the refused TV_SAMSUNG is never asked again (the step fell back to it): ${yt.asked}", 1, count(yt, "TV_SAMSUNG"))
    }

    @Test fun everyClientRefusingTheVideosStepDoesNotShutOutItsSong() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        var r = video(yt, "vidShut")
        // Every client refused by a 410 but the last, whose 403 starts an IPv4-only step that every client says no to.
        while (client(r) != "WEB_REMIX") { refuse(yt, "vidShut", r, 410); r = video(yt, "vidShut") }
        for (c in listOf("TV_SAMSUNG", "WEB_EMBEDDED", "TV_OLD", "TV", "WEB_REMIX")) yt.status[c] = StreamFakeYouTube.UNPLAYABLE
        refuse(yt, "vidShut", r, 403)
        noWayLeft(yt, "vidShut")
        // That isn't "a song every account client refused" ([RefusedSongs]): the song of the same id is asked, and plays.
        yt.status.clear()
        yt.status["VISIONOS"] = StreamFakeYouTube.BOT
        assertEquals("TV_SAMSUNG", Uri.parse(yt.streams.resolve("vidShut").audioUrl).getQueryParameter("c"))
    }

    @Test fun aSignInAnswerOnTheVideosWaysDoesNotMakeItsSongAccountOnly() {
        // The visionOS app has nothing (no bot check, so it's still asked), and the account's first client answers.
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.UNAVAILABLE)
        val first = video(yt, "vidAge")
        assertEquals("TV_SAMSUNG", client(first))
        refuse(yt, "vidAge", first, 410)
        // The visionOS app now says "sign in": the video's ways go on to the clients it hasn't refused.
        yt.status["VISIONOS"] = StreamFakeYouTube.SIGN_IN
        assertEquals("WEB_EMBEDDED", client(video(yt, "vidAge")))
        yt.streams.invalidate("vidAge")
        // Not noted as needing the account: the song of the same id asks the visionOS app first, as ever.
        yt.status.remove("VISIONOS")
        assertEquals("VISIONOS", Uri.parse(yt.streams.resolve("vidAge").audioUrl).getQueryParameter("c"))
    }

    @Test fun theVideosWaysAreNeverKeptAsTheNetworksWay() {
        val yt = fake(true)
        refuse(yt, "vidMem", video(yt, "vidMem"), 403)
        val step = video(yt, "vidMem")
        assertTrue("its IPv4-only step", ipv4(step))
        // It plays: a song's link from that step would be kept as this network's way (songs then asked over IPv4 only
        // first); a music video's isn't.
        yt.streams.fetched(step.videoUrl!!.toHttpUrl(), 200, null)
        yt.streams.fetched(step.audioUrl.toHttpUrl(), 200, null)
        val song = Uri.parse(yt.streams.resolve("songAfter").audioUrl)
        assertEquals("VISIONOS", song.getQueryParameter("c"))
        assertNull("not over IPv4 only", song.getQueryParameter("prism_v4"))
    }

    // ------------------------------------------------------------------ the lookup's own account and network (item 3)

    @Test fun aRefusalIsHeldAgainstTheAccountTheLinkWasLookedUpAs() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val r = video(yt, "vidAcc")
        assertEquals("TV_SAMSUNG", client(r))
        // Signed out before the refusal came: it's the account's TV_SAMSUNG that was refused, not the signed-out one.
        yt.close()
        refuse(yt, "vidAcc", r, 410)
        assertEquals("signed out, #531's TV app is asked: ${yt.asked}", "TV_SAMSUNG", client(video(yt, "vidAcc")))
    }

    @Test fun aLinkLookedUpOnTheLastNetworkIsNotHeldAgainstThisOne() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        val r = video(yt, "vidMove")
        yt.streams.networkNow = { "net-2" }
        yt.streams.anotherNetwork()
        refuse(yt, "vidMove", r, 410)
        assertEquals("the usual first client on the new network: ${yt.asked}", "TV_SAMSUNG", client(video(yt, "vidMove")))
    }

    // ------------------------------------------------------------------ an expired link (item 4)

    @Test fun anExpiredLinksRefusalIsNotARefusalOfItsWay() {
        val yt = fake(true, "VISIONOS" to StreamFakeYouTube.BOT)
        yt.streams.servedPausesMs = emptyList()
        // Its links run out at once (a video paused for hours): their 410 says nothing of the way.
        yt.expiresIn = 600
        refuse(yt, "vidOld", video(yt, "vidOld"), 410)
        assertEquals("asked the same way afresh: ${yt.asked}", "TV_SAMSUNG", client(video(yt, "vidOld")))
        // The same with links that hadn't run out: the next client.
        yt.expiresIn = 21600
        refuse(yt, "vidNew", video(yt, "vidNew"), 410)
        assertEquals("WEB_EMBEDDED", client(video(yt, "vidNew")))
    }

    // ------------------------------------------------------------------ the player: the end is at once

    @Test fun thePlayerGoesBackToTheSongAtOnceWhenNoWayIsLeft() {
        assertNull("no way left: back to the song, no retry", videoRetry(null, false, network = true, lastRetryAt = null, now = 0, noWayLeft = true))
        assertNotNull("a refusal still gets its retry", videoRetry(403, false, false, null, 0))
        assertNotNull("as does a network failure", videoRetry(null, false, network = true, lastRetryAt = null, now = 0))
        val ended = SongStreamException("vid", "Couldn't load this track", VideoNoWayLeftException("vid", "Couldn't load this track"))
        fun info(asked: String, e: java.io.IOException) = LoadErrorHandlingPolicy.LoadErrorInfo(
            LoadEventInfo(1, DataSpec(Uri.parse(asked)), Uri.parse(asked), emptyMap(), 0, 0, 0), MediaLoadData(C.DATA_TYPE_MEDIA), e, 1,
        )
        val picture = NoteVideoLegFailures(picture = true, DefaultLoadErrorHandlingPolicy()) { 5_000 }
        assertEquals("the picture's loader doesn't retry it", C.TIME_UNSET, picture.getRetryDelayMsFor(info("prism://video/vid", ended)))
        val sound = NoteVideoLegFailures(picture = false, DefaultLoadErrorHandlingPolicy()) { 5_000 }
        assertEquals("nor the sound's", C.TIME_UNSET, sound.getRetryDelayMsFor(info("prism://audio/vid?leg=video", ended)))
        val other = SongStreamException("song", "Couldn't load this track")
        assertNotEquals("any other failure is retried as before", C.TIME_UNSET, sound.getRetryDelayMsFor(info("prism://audio/vid?leg=video", other)))
        assertNotEquals("a song alone, as before", C.TIME_UNSET, sound.getRetryDelayMsFor(info("prism://audio/song", other)))
    }
}
