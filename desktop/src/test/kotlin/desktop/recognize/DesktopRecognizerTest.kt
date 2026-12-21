package desktop.recognize

import com.prism.music.R
import com.prism.music.data.db.RecognitionDao
import com.prism.music.data.db.RecognitionEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.recognize.Shazam
import com.prism.music.data.recognize.ShazamResult
import com.prism.music.data.recognize.ShazamSignature
import com.prism.music.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import kotlin.math.PI
import kotlin.math.sin

/**
 * Song recognition on the desktop with made-up sound (tones and noise through the same microphone door) and a stand-in
 * for Shazam: the microphone is never opened here.
 */
class DesktopRecognizerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun cleanUp() = scope.cancel()

    /** Made-up sound at [rate]: tones and a little noise, or silence; [opened] counts how often it was opened. */
    private class FakeMic(val rate: Int = 16_000, val silent: Boolean = false, val problem: MicProblem? = null) : Microphone {
        @Volatile var opened = 0
        @Volatile var closed = 0
        private val random = java.util.Random(7)
        override fun open(): MicStream {
            problem?.let { throw it }
            opened++
            return object : MicStream {
                override val rate = this@FakeMic.rate
                var at = 0L
                override fun read(buf: ShortArray, off: Int, len: Int): Int {
                    for (i in 0 until len) {
                        val t = (at + i).toDouble() / rate
                        val v = if (silent) 0.0 else 0.3 * sin(2 * PI * 440 * t) + 0.2 * sin(2 * PI * 1250 * t) + 0.02 * random.nextGaussian()
                        buf[off + i] = (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
                    }
                    at += len
                    return len
                }
                override fun close() { closed++ }
            }
        }
    }

    /** The phone's RecognitionDao in memory. */
    private class MemoryDao : RecognitionDao {
        val rows = MutableStateFlow<List<RecognitionEntity>>(emptyList())
        private var next = 1L
        override fun historyFlow(): Flow<List<RecognitionEntity>> = rows.map { r -> r.filter { it.status != "none" }.sortedByDescending { it.at } }
        override suspend fun pending() = rows.value.filter { it.status == "pending" }.sortedBy { it.at }
        override suspend fun insert(r: RecognitionEntity): Long { val id = next++; rows.value = rows.value + r.copy(id = id); return id }
        override suspend fun put(r: RecognitionEntity) { rows.value = rows.value.map { if (it.id == r.id) r else it } }
        override suspend fun delete(id: Long) { rows.value = rows.value.filter { it.id != id } }
    }

    private val match = ShazamResult.Match("Made-up Title", "Made-up Artist", "Made-up Album", null, "k1", null, offsetMs = 30_000)
    private val ytSong = Song("yt1", "Made-up Title", listOf(ArtistRef("Made-up Artist")), durationSec = 200)

    private fun recognizer(
        mic: Microphone, dao: RecognitionDao? = MemoryDao(), lookup: (ShazamSignature) -> ShazamResult,
        playing: Boolean = false, played: MutableList<Boolean> = ArrayList(),
    ) = DesktopRecognizer(
        mic, lookup, findSong = { ytSong }, history = { dao }, scope = scope,
        playing = { playing }, setPlaying = { played += it }, now = { 1_000_000L },
    )

    private fun DesktopRecognizer.await(): DesktopRecognizer.State {
        val end = System.currentTimeMillis() + 20_000
        while (listening || state.value is DesktopRecognizer.State.Listening) {
            if (System.currentTimeMillis() > end) throw AssertionError("still listening")
            Thread.sleep(10)
        }
        return state.value
    }

    @Test fun aSongFoundIsKeptAndPlaysOnFromWhereItWasHeard() {
        val dao = MemoryDao()
        val asked = Collections.synchronizedList(ArrayList<ShazamSignature>())
        val played = Collections.synchronizedList(ArrayList<Boolean>())
        val mic = FakeMic()
        val r = recognizer(mic, dao, { asked += it; match }, playing = true, played = played)
        r.start(pausePrism = true)
        val s = r.await() as DesktopRecognizer.State.Found
        assertEquals("Made-up Title", s.recognition.title)
        assertEquals("yt1", s.song?.id)
        assertEquals("yt1", dao.rows.value.single().videoId)
        assertEquals("found", dao.rows.value.single().status)
        assertTrue("asked from 4 s on", asked.isNotEmpty() && asked.minOf { it.sampleMs } in 3_900..4_100)
        assertEquals("the microphone let go", 1, mic.closed)
        assertEquals("Prism paused while listening, and played after", listOf(false, true), played.toList())
        assertEquals("30 s in, plus the 5 s since", 35_000L, s.startAt(1_005_000L))
    }

    @Test fun nothingFoundAfterTwelveSeconds() {
        var asks = 0
        val r = recognizer(FakeMic(), lookup = { asks++; ShazamResult.NoMatch })
        r.start()
        assertEquals(DesktopRecognizer.State.NotFound, r.await())
        assertEquals("asked at 4, 8 and 12 s", 3, asks)
    }

    @Test fun aMicrophoneAt48kHzIsBroughtDownForTheFingerprint() {
        val asked = Collections.synchronizedList(ArrayList<ShazamSignature>())
        val r = recognizer(FakeMic(rate = 48_000), lookup = { asked += it; match })
        r.start()
        assertTrue(r.await() is DesktopRecognizer.State.Found)
        assertEquals(16_000, ShazamSignature.RATE)
        assertTrue("4 s of it at 16 kHz: ${asked.map { it.sampleMs }}", asked.minOf { it.sampleMs } in 3_900..4_100)
    }

    @Test fun shazamAskingToWaitIsSaid() {
        val r = recognizer(FakeMic(), lookup = { ShazamResult.RateLimited })
        r.start()
        assertEquals(DesktopRecognizer.State.RateLimited, r.await())
    }

    @Test fun offlineTheFingerprintIsKeptAndLookedUpLater() {
        val dao = MemoryDao()
        var online = false
        val r = recognizer(FakeMic(), dao, lookup = { if (!online) throw IOException("made-up: no network") else match })
        r.start()
        assertEquals(DesktopRecognizer.State.Saved, r.await())
        val kept = dao.rows.value.single()
        assertEquals("pending", kept.status)
        assertTrue("only the fingerprint is kept", kept.signature!!.isNotBlank() && kept.title == null)
        online = true
        assertEquals(1, runBlocking { r.lookUpPending() })
        val found = dao.rows.value.single()
        assertEquals("found", found.status)
        assertEquals("yt1", found.videoId)
        assertNull("the fingerprint goes once it's found", found.signature)
    }

    @Test fun silenceFromTheMicrophoneSaysWindowsMayBeBlockingIt() {
        val r = recognizer(FakeMic(silent = true), lookup = { throw AssertionError("nothing to ask about") })
        r.start()
        val s = r.await() as DesktopRecognizer.State.Failed
        assertEquals(tr(R.string.d_mic_silent), s.message)
        assertTrue(s.blocked)
    }

    @Test fun aBlockedOrMissingMicrophoneIsSaidPlainly() {
        val blocked = recognizer(FakeMic(problem = MicProblem.Blocked()), lookup = { match })
        blocked.start()
        val b = blocked.await() as DesktopRecognizer.State.Failed
        assertEquals(tr(R.string.d_mic_blocked), b.message)
        assertTrue(b.blocked)
        val missing = recognizer(FakeMic(problem = MicProblem.Missing()), lookup = { match })
        missing.start()
        val m = missing.await() as DesktopRecognizer.State.Failed
        assertEquals(tr(R.string.the_microphone_isn_t_available), m.message)
        assertFalse(m.blocked)
    }

    @Test fun windowsPrivacySwitchesAreReadNeverChanged() {
        val path = "Software\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\microphone"
        fun reader(vararg deny: Pair<Boolean, String>): (Boolean, String) -> String? = { hklm, p -> if ((hklm to p) in deny) "Deny" else "Allow" }
        assertFalse(MicPrivacy.blocked(reader()))
        assertTrue("off for the whole computer", MicPrivacy.blocked(reader(true to path)))
        assertTrue("off for this user", MicPrivacy.blocked(reader(false to path)))
        assertTrue("off for desktop apps", MicPrivacy.blocked(reader(false to "$path\\NonPackaged")))
        assertFalse("nothing to read", MicPrivacy.blocked { _, _ -> null })
    }

    @Test fun aBlockedSwitchStopsBeforeTheMicrophoneIsOpened() {
        val mic = JavaSoundMicrophone(privacyBlocked = { true })
        try { mic.open(); throw AssertionError("opened") } catch (e: MicProblem.Blocked) { /* said before any line is touched */ }
    }

    @Test fun theBestYouTubeMatchAgreesOnTitleAndArtist() {
        val other = Song("yt2", "Made-up Title (Live)", listOf(ArtistRef("Someone Else")))
        val cover = Song("yt3", "Another Song", listOf(ArtistRef("Made-up Artist")))
        assertEquals("yt1", DesktopRecognizer.pick(match, listOf(other, cover, ytSong))?.id)
        assertEquals("none agree: the first", "yt2", DesktopRecognizer.pick(match, listOf(other))?.id)
    }

    @Test fun shazamsAnswerIsReadThePhonesWay() {
        val json = """{"matches":[{"offset":12.5}],"track":{"title":"Made-up Title","subtitle":"Made-up Artist","key":"k9",
            "images":{"coverart":"https://example.invalid/c.jpg"},
            "sections":[{"metadata":[{"title":"Album","text":"Made-up Album"}]}]}}"""
        val r = Shazam.parse(Json.parseToJsonElement(json).jsonObject) as ShazamResult.Match
        assertEquals("Made-up Title", r.title)
        assertEquals("Made-up Album", r.album)
        assertEquals(12_500L, r.offsetMs)
        assertEquals(ShazamResult.NoMatch, Shazam.parse(Json.parseToJsonElement("""{"matches":[]}""").jsonObject))
    }

    @Test fun aSignatureSurvivesBeingKept() {
        val samples = ShortArray(16_000 * 5) { ((0.3 * sin(2 * PI * 523 * it / 16_000.0)) * 32767).toInt().toShort() }
        val sig = ShazamSignature.of(samples)
        val back = ShazamSignature.decode(sig.encode())
        assertEquals(sig.uri(), back.uri())
    }

    /** A stand-in for a Windows input line (never the real one): busy, or failing to start, as asked. */
    private class FakeLine(val busy: Boolean = false, val failStart: Boolean = false) {
        @Volatile var opened = false
        @Volatile var closed = false
        val line: javax.sound.sampled.TargetDataLine = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(javax.sound.sampled.TargetDataLine::class.java),
        ) { _, m, _ ->
            when (m.name) {
                "open" -> { if (busy) throw javax.sound.sampled.LineUnavailableException("made-up: in use"); opened = true; null }
                "start" -> { if (failStart) throw IllegalStateException("made-up: won't start"); null }
                "close" -> { closed = true; null }
                "isOpen" -> opened && !closed
                else -> when (m.returnType) {
                    java.lang.Boolean.TYPE -> false
                    Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
        } as javax.sound.sampled.TargetDataLine
    }

    @Test fun aMicrophoneBusyAtOneRateStillOpensAtAnother() {
        val lines = HashMap<Int, FakeLine>()
        val mic = JavaSoundMicrophone({ false }) { f -> FakeLine(busy = f.sampleRate == 16_000f).also { lines[f.sampleRate.toInt()] = it }.line }
        val stream = mic.open()
        assertEquals(48_000, stream.rate)
        assertTrue("the busy one let go", lines.getValue(16_000).closed)
        stream.close()
        assertTrue(lines.getValue(48_000).closed)
    }

    @Test fun busyOnlyWhenNoRateOpens() {
        val mic = JavaSoundMicrophone({ false }) { FakeLine(busy = true).line }
        val e = runCatching { mic.open() }.exceptionOrNull()
        assertTrue("busy: $e", e is MicProblem.Busy)
    }

    @Test fun aLineThatWontStartIsClosed() {
        val made = ArrayList<FakeLine>()
        val mic = JavaSoundMicrophone({ false }) { FakeLine(failStart = true).also { made += it }.line }
        assertTrue(runCatching { mic.open() }.exceptionOrNull() is MicProblem.Missing)
        assertEquals(3, made.size)
        assertTrue("each one closed", made.all { it.closed })
    }

    @Test fun cancelLetsGoOfAMicrophoneStillWaiting() {
        val letGo = java.util.concurrent.CountDownLatch(1)
        val stuck = Microphone {
            object : MicStream {
                override val rate = 16_000
                // A read that waits until the microphone is closed (a Windows line with nothing to hand over yet).
                override fun read(buf: ShortArray, off: Int, len: Int): Int { letGo.await(); return -1 }
                override fun close() { letGo.countDown() }
            }
        }
        val r = recognizer(stuck, lookup = { ShazamResult.NoMatch })
        r.start()
        Thread.sleep(200)
        assertTrue(r.listening)
        r.cancel()
        assertTrue("the microphone was closed", letGo.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(DesktopRecognizer.State.Idle, r.await())
    }

    @Test fun aFoundSongDoesntWaitForAnEarlierSlowTry() {
        val calledOff = java.util.concurrent.CountDownLatch(1)
        var asks = 0
        val r = recognizer(FakeMic(), lookup = {
            if (++asks == 1) {
                // The first try hangs (a slow network); it's called off once the second finds the song.
                try { Thread.sleep(30_000) } catch (_: InterruptedException) { calledOff.countDown() }
                ShazamResult.NoMatch
            } else match
        })
        r.start()
        assertTrue(r.await() is DesktopRecognizer.State.Found)
        assertTrue("the slow try was called off", calledOff.await(2, java.util.concurrent.TimeUnit.SECONDS))
    }
}
