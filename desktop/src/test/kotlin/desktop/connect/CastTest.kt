package desktop.connect

import com.prism.music.connect.CastNs
import com.prism.music.connect.DesktopBind
import com.prism.music.connect.GoogleCastDevices
import com.prism.music.connect.MediaServer
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.ui.debug.FakePlayer
import com.prism.music.R
import com.prism.music.tr
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * B39 and B40: casting to a fake UPnP speaker and a fake Google Cast device, both on 127.0.0.1 (nothing on the real
 * network is looked for or sent to). The player is the fake one (no sound) with its volume at 0; what's sent is silence.
 */
class CastTest {
    private val songs = listOf(
        Song("aaaaaaaaaaa", "First made-up song", listOf(ArtistRef("Test Artist")), durationSec = 30),
        Song("bbbbbbbbbbb", "Second made-up song", listOf(ArtistRef("Test Artist")), durationSec = 30),
    )
    private val player = FakePlayer(PlayerState(queue = songs, index = 0, playing = true, durationMs = 30_000, volume = 0f))
    private val audio = SilentAudio()
    private val loopback = InetAddress.getLoopbackAddress()
    private val closeables = ArrayList<AutoCloseable>()

    private fun cast(server: MediaServer = MediaServer(0), foreignAfterMs: Long = 8_000) = DesktopCast(
        player, audio, OkHttpClient(), home = { loopback }, server = server, pollMs = 50, searchEveryMs = 200, foreignAfterMs = foreignAfterMs,
    ).also { c -> closeables += AutoCloseable { c.close() } }

    @After fun tearDown() { closeables.reversed().forEach { runCatching { it.close() } } }

    private fun waitFor(what: String, ms: Long = 8_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!ok()) {
            check(System.currentTimeMillis() < until) { "timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    @Test
    fun speakersAreFoundBySsdpOnTheCardAndOnlyWhereTheyAnswerFrom() {
        val speaker = FakeRenderer().also { closeables += it }
        // It also answers for an address that isn't its own: never looked at (nothing is sent to that address).
        val ssdp = speaker.ssdp(listOf(speaker.location, "http://10.9.8.7:${speaker.port}/desc.xml")).also { closeables += it }
        val c = cast(ssdpToFor(speaker))
        val look = c.look()
        waitFor("the speaker") { c.renderers.value.isNotEmpty() }
        val r = c.renderers.value.single()
        assertEquals("Fake Speaker", r.name)
        assertEquals("uuid:fake-speaker", r.id)
        assertTrue(r.avTransport!!.controlUrl.endsWith("/av"))
        Thread.sleep(500)
        assertEquals(1, c.renderers.value.size)
        look.close()
        waitFor("the list emptied") { c.renderers.value.isEmpty() }
        ssdp.close()
    }

    /** A DesktopCast whose searches go to [speaker]'s SSDP port. */
    private fun cast(to: java.net.InetSocketAddress) = DesktopCast(
        player, audio, OkHttpClient(), home = { loopback }, server = MediaServer(0), ssdpTo = to, pollMs = 50, searchEveryMs = 200,
    ).also { c -> closeables += AutoCloseable { c.close() } }

    private fun ssdpToFor(speaker: FakeRenderer) = speaker.ssdpAddress!!

    private fun describedSpeaker(speaker: FakeRenderer) =
        com.prism.music.connect.Describe.fetch(OkHttpClient(), speaker.location)!!

    @Test
    fun castingSendsTheSongAsPcmAndFollowsThePlayer() {
        val speaker = FakeRenderer().also { closeables += it }
        val server = MediaServer(0)
        val c = cast(server)
        c.connect(describedSpeaker(speaker))
        waitFor("casting") { c.state.value is CastState.Casting }
        waitFor("the song sent and playing") { speaker.uri != null && speaker.state == "PLAYING" }
        assertTrue(DesktopBind.lastBound!!.isLoopbackAddress)
        val uri = speaker.uri!!
        assertTrue(uri, uri.startsWith("http://127.0.0.1:${server.port}/cast/") && uri.endsWith("/aaaaaaaaaaa.wav"))
        // What it fetched is WAV, decoded here.
        assertEquals("RIFF", speaker.fetchedHead!!.copyOfRange(0, 4).decodeToString())
        assertTrue(audio.opened.any { it.first == "aaaaaaaaaaa" })
        // Review #6: the player is silenced for casting, its volume left alone (no "Volume at zero pauses"); the slider
        // starts at the speaker's own volume.
        assertTrue("the player is silenced", player.castSilent)
        assertEquals(0.4f, player.state.value.volume, 0.001f)

        player.pause()
        waitFor("paused there") { speaker.state == "PAUSED_PLAYBACK" }
        player.play()
        waitFor("playing there") { speaker.state == "PLAYING" }
        player.next()
        waitFor("the next song sent") { speaker.uri?.endsWith("/bbbbbbbbbbb.wav") == true }

        // The volume slider (or the web remote) while casting is the speaker's, and stays where it was put.
        player.setVolume(0.3f)
        waitFor("the speaker's volume") { speaker.volume == 30 }
        Thread.sleep(300)
        assertEquals(0.3f, player.state.value.volume, 0.001f)
        assertEquals(30, (c.state.value as CastState.Casting).volume)
        // Muting the speaker works too.
        c.setVolume(0)
        waitFor("the speaker muted") { speaker.volume == 0 }
        assertEquals(0f, player.state.value.volume, 0.001f)

        val sent = speaker.uri!!
        c.disconnect()
        waitFor("stopped") { c.state.value == CastState.Idle && speaker.actions.last() == "Stop" }
        assertFalse(player.state.value.playing)
        assertFalse("the player's sound is back", player.castSilent)
        assertEquals("the player's own volume is back", 0f, player.state.value.volume, 0.001f)
        // The session's links stop working at once.
        val code = runCatching { (URL(sent).openConnection() as HttpURLConnection).run { responseCode.also { disconnect() } } }.getOrNull()
        assertTrue("not served any more: $code", code == null || code == 404)
    }

    /**
     * A pause while the first Play is still on its way (the speaker has it, Prism hasn't heard back) reaches the
     * speaker once the Play comes back. (Seen once in a full run as "timed out waiting for paused there".)
     */
    @Test
    fun aPauseWhileTheFirstPlayIsOnItsWayStillPausesTheSpeaker() {
        val speaker = FakeRenderer().also { closeables += it }
        speaker.onPlay = { player.pause(); Thread.sleep(300) }
        val c = cast()
        c.connect(describedSpeaker(speaker))
        waitFor("the song sent") { speaker.actions.contains("Play") }
        waitFor("paused there") { speaker.state == "PAUSED_PLAYBACK" }
        Thread.sleep(500)
        assertEquals("PAUSED_PLAYBACK", speaker.state)
        assertFalse(player.state.value.playing)
    }

    /**
     * W7: the network went just as the song was being sent, so the speaker never got it. The player waits for the network
     * and plays on (the same listen): the song is sent then, once. Without this the speaker stayed silent for all of it.
     */
    @Test
    fun aSongThatCouldNotBeSentOfflineIsSentOnceThePlayerPlaysOn() {
        val speaker = FakeRenderer().also { closeables += it }
        val tries = java.util.concurrent.atomic.AtomicInteger()
        val offline = java.util.concurrent.atomic.AtomicBoolean(true)
        val flaky = object : CastAudio by audio {
            override fun probe(song: Song): CastAudio.Probe {
                tries.incrementAndGet()
                if (offline.get()) throw java.net.UnknownHostException("www.youtube.com")
                return audio.probe(song)
            }
        }
        val state = kotlinx.coroutines.flow.MutableStateFlow(player.state.value.copy(buffering = true))
        val waiting = object : desktop.player.PlayerController by player {
            override val state get() = state
        }
        val c = DesktopCast(waiting, flaky, OkHttpClient(), home = { loopback }, server = MediaServer(0), pollMs = 50, searchEveryMs = 200, foreignAfterMs = 8_000)
            .also { c -> closeables += AutoCloseable { c.close() } }
        c.connect(describedSpeaker(speaker))
        waitFor("a try to send it") { tries.get() == 1 }
        Thread.sleep(400)
        assertEquals("not tried over and over", 1, tries.get())
        offline.set(false)
        state.value = state.value.copy(buffering = false, positionMs = 1_000)
        waitFor("sent and playing") { speaker.uri?.endsWith("/aaaaaaaaaaa.wav") == true && speaker.state == "PLAYING" }
        assertEquals(2, tries.get())
    }

    /** Review #3: closing (the app quitting) stops the searches and cuts off a song a speaker is still fetching. */
    @Test
    fun closingStopsSearchingAndCutsOffWhatsBeingFetched() {
        val speaker = FakeRenderer().also { closeables += it }
        speaker.ssdp().also { closeables += it }
        val longAudio = SilentAudio(rate = 44_100, seconds = 60)
        val c = DesktopCast(player, longAudio, OkHttpClient(), home = { loopback }, server = MediaServer(0), ssdpTo = ssdpToFor(speaker), pollMs = 50, searchEveryMs = 100)
        c.look()
        waitFor("a search") { speaker.searches.get() > 0 }
        c.connect(describedSpeaker(speaker))
        waitFor("the song sent") { speaker.uri != null }
        // A long fetch, as a speaker reads a song: open, a little read, then left open.
        val conn = URL(speaker.uri).openConnection() as HttpURLConnection
        conn.readTimeout = 5_000
        val input = conn.inputStream
        input.read(ByteArray(1024))
        c.close()
        val searched = speaker.searches.get()
        Thread.sleep(600)
        assertTrue("no searches after closing", speaker.searches.get() <= searched + 1)
        // A 10 MB song: once closed, no more than what was already on its way arrives.
        var read = 0L
        runCatching { val buf = ByteArray(65_536); while (true) { val n = input.read(buf); if (n < 0) break; read += n; if (read > 4_000_000) break } }
        assertTrue("cut off after $read bytes", read < 4_000_000)
        conn.disconnect()
    }

    /** Review #6: a speaker that takes its time to load a song sent mid-song doesn't drag the player back to the start. */
    @Test
    fun aSlowSpeakerStartedMidSongDoesNotPullThePlayerBack() {
        val speaker = FakeRenderer().also { closeables += it }
        speaker.loadDelayMs = 4_500
        speaker.ignoreSeek = true
        player.seekTo(20_000)
        val c = cast()
        c.connect(describedSpeaker(speaker))
        waitFor("playing there", ms = 12_000) { speaker.state == "PLAYING" }
        Thread.sleep(1_500)
        assertTrue("the player stays where it was: ${player.state.value.positionMs}", player.state.value.positionMs >= 20_000)
    }

    /** Review #7: a device whose address isn't on the local network is never contacted. */
    @Test
    fun aDeviceOffTheLocalNetworkIsNeverContacted() = runBlocking {
        val speaker = FakeRenderer().also { closeables += it }
        val far = describedSpeaker(speaker).copy(location = "http://203.0.113.5:${speaker.port}/desc.xml")
        val c = cast()
        val said = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.events.first() }
        c.connect(far)
        assertEquals(tr(R.string.couldn_t_reach_make_sure_it, far.name), withTimeout(2_000) { said.await() })
        assertEquals(CastState.Idle, c.state.value)
        val cast = GoogleCastDevices.renderer("Far-Cast", "203.0.113.6", 8009, mapOf("fn" to "Far Cast"))!!
        val said2 = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { c.events.first() }
        c.connect(cast)
        assertEquals(tr(R.string.couldn_t_reach_make_sure_it, "Far Cast"), withTimeout(2_000) { said2.await() })
        assertTrue(speaker.actions.isEmpty())
    }

    @Test
    fun aSpeakerThatRefusesWavGetsL16() {
        val speaker = FakeRenderer(refuse = setOf(".wav")).also { closeables += it }
        val c = cast()
        c.connect(describedSpeaker(speaker))
        waitFor("sent as L16") { speaker.uri?.endsWith("/aaaaaaaaaaa.pcm") == true }
        assertEquals(2, speaker.actions.count { it == "SetAVTransportURI" })
    }

    @Test
    fun aSpeakerThatStopsAnsweringEndsCasting() = runBlocking {
        val speaker = FakeRenderer().also { closeables += it }
        val c = cast()
        c.connect(describedSpeaker(speaker))
        waitFor("playing there") { c.state.value is CastState.Casting && speaker.state == "PLAYING" }
        val said = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { c.events.first { it.startsWith("Lost") } } }
        speaker.answering = false
        waitFor("given up") { c.state.value == CastState.Idle }
        assertEquals("Lost the connection to Fake Speaker", said.await())
        assertFalse(player.state.value.playing)
    }

    @Test
    fun anUnreachableSpeakerIsSaidAndNothingChanges() = runBlocking {
        val speaker = FakeRenderer().also { closeables += it }
        val r = describedSpeaker(speaker)
        speaker.close()
        val c = cast()
        val said = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(15_000) { c.events.first() } }
        c.connect(r)
        assertTrue(said.await().startsWith("Couldn't reach Fake Speaker"))
        assertEquals(CastState.Idle, c.state.value)
        assertTrue(player.state.value.playing)
    }

    @Test
    fun googleCastPlaysTheSongInTheDefaultMediaReceiverOverTls() {
        val tv = FakeCastReceiver().also { closeables += it }
        val r = GoogleCastDevices.renderer("Fake-Cast-1", "127.0.0.1", tv.port, mapOf("fn" to "Fake Cast", "id" to "fake1"))!!
        val c = cast()
        c.connect(r)
        waitFor("casting", 15_000) { c.state.value is CastState.Casting }
        waitFor("loaded and playing", 15_000) { tv.contentId != null && tv.playerState == "PLAYING" }
        assertEquals(CastNs.DEFAULT_RECEIVER, tv.app)
        assertEquals("audio/wav", tv.contentType)
        assertTrue(tv.contentId!!.endsWith("/aaaaaaaaaaa.wav"))
        player.pause()
        waitFor("paused there") { tv.playerState == "PAUSED" }
        c.setVolume(20)
        waitFor("its volume") { tv.volume == 0.2 }
        c.disconnect()
        waitFor("the receiver closed") { tv.app == null && c.state.value == CastState.Idle }
        assertTrue(tv.received.any { (ns, o) -> ns == CastNs.RECEIVER && o["type"]?.jsonPrimitive?.content == "STOP" })
    }

    @Test
    fun aCastDeviceTakenOverByAnotherAppEndsCasting() {
        val tv = FakeCastReceiver().also { closeables += it }
        val r = GoogleCastDevices.renderer("Fake-Cast-2", "127.0.0.1", tv.port, mapOf("fn" to "Fake Cast"))!!
        val c = cast(foreignAfterMs = 0)
        c.connect(r)
        waitFor("playing", 15_000) { tv.playerState == "PLAYING" }
        val launches = tv.received.count { it.second["type"]?.jsonPrimitive?.content == "LAUNCH" }
        tv.takeOver()
        waitFor("given up", 15_000) { c.state.value == CastState.Idle }
        // Never takes the TV back from the other app.
        assertEquals(launches, tv.received.count { it.second["type"]?.jsonPrimitive?.content == "LAUNCH" })
    }
}
