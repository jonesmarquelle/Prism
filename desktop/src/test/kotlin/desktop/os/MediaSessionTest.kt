package desktop.os

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.ui.debug.FakePlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionTest {
    private class Recorder : MediaSessionSink {
        val calls = mutableListOf<String>()
        override fun setInfo(info: MediaInfo?) { calls += "info:${info?.title}/${info?.artist}/${info?.album}" }
        override fun setStatus(status: MediaStatus) { calls += "status:$status" }
        override fun setTimeline(positionMs: Long, durationMs: Long) { calls += "timeline:$positionMs/$durationMs" }
        fun take(): List<String> = calls.toList().also { calls.clear() }
    }

    private val a = Song("a", "Neon Harbor", listOf(ArtistRef("Lumen Bay"), ArtistRef("Rue")), AlbumRef("Glass Hours"), 221,
        thumbnail = "https://lh3.googleusercontent.com/abc=w60-h60-l90-rj")
    private val b = Song("b", "Paper Moons", listOf(ArtistRef("Rue Laurel")), null, 198)

    private fun playing(song: Song = a, pos: Long = 0, playing: Boolean = true) =
        PlayerState(queue = listOf(a, b), index = if (song == a) 0 else 1, playing = playing, positionMs = pos, durationMs = song.durationSec * 1000L)

    @Test
    fun firstSongSendsDetailsStatusAndTimeline() {
        val r = Recorder()
        MediaSessionSync(r).update(playing(), 0)
        assertEquals(listOf("info:Neon Harbor/Lumen Bay, Rue/Glass Hours", "status:PLAYING", "timeline:0/221000"), r.take())
    }

    @Test
    fun positionUpdatesAreThrottledWhilePlaying() {
        val r = Recorder()
        val sync = MediaSessionSync(r, timelineEveryMs = 5_000)
        sync.update(playing(pos = 0), 0)
        r.take()
        // Position moving with the clock: nothing until 5 s have passed.
        for (t in 250L..4_750L step 250) sync.update(playing(pos = t), t)
        assertEquals(emptyList<String>(), r.take())
        sync.update(playing(pos = 5_000), 5_000)
        assertEquals(listOf("timeline:5000/221000"), r.take())
    }

    @Test
    fun aSeekIsSentAtOnce() {
        val r = Recorder()
        val sync = MediaSessionSync(r)
        sync.update(playing(pos = 0), 0)
        r.take()
        sync.update(playing(pos = 90_000), 1_000)
        assertEquals(listOf("timeline:90000/221000"), r.take())
        // A seek while paused, too.
        sync.update(playing(pos = 90_500, playing = false), 1_500)
        assertEquals(listOf("status:PAUSED", "timeline:90500/221000"), r.take())
        sync.update(playing(pos = 90_500, playing = false), 60_000)
        assertEquals(emptyList<String>(), r.take())
        sync.update(playing(pos = 10_000, playing = false), 61_000)
        assertEquals(listOf("timeline:10000/221000"), r.take())
    }

    @Test
    fun songChangeAndStopAreSent() {
        val r = Recorder()
        val sync = MediaSessionSync(r)
        sync.update(playing(), 0)
        r.take()
        sync.update(playing(song = b), 100)
        assertEquals(listOf("info:Paper Moons/Rue Laurel/", "timeline:0/198000"), r.take())
        sync.update(PlayerState(), 200)
        assertEquals(listOf("info:null/null/null", "status:STOPPED"), r.take())
        sync.update(PlayerState(), 300)
        assertEquals(emptyList<String>(), r.take())
    }

    @Test
    fun bufferingWhilePlayingStaysPlaying() {
        assertEquals(MediaStatus.PLAYING, MediaSessionSync.statusOf(playing().copy(buffering = true)))
        assertEquals(MediaStatus.PAUSED, MediaSessionSync.statusOf(playing(playing = false)))
        assertEquals(MediaStatus.STOPPED, MediaSessionSync.statusOf(PlayerState()))
    }

    @Test
    fun thumbnailAsksForALargeSquare() {
        assertEquals("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj", MediaSessionSync.thumbnailFor(a.thumbnail))
        assertEquals("https://i.ytimg.com/vi/xyz/hqdefault.jpg", MediaSessionSync.thumbnailFor("https://i.ytimg.com/vi/xyz/sddefault.jpg"))
        assertNull(MediaSessionSync.thumbnailFor(null))
        assertNull(MediaSessionSync.thumbnailFor("file:///C:/cover.jpg"))
    }

    @Test
    fun buttonsGoToThePlayer() {
        val p = FakePlayer()
        p.playQueue(listOf(a, b), 0)
        p.onMediaButton(MediaButton.PAUSE)
        assertEquals(false, p.state.value.playing)
        p.onMediaButton(MediaButton.PLAY)
        assertEquals(true, p.state.value.playing)
        p.onMediaButton(MediaButton.NEXT)
        assertEquals(1, p.state.value.index)
        p.onMediaButton(MediaButton.PREVIOUS)
        assertEquals(0, p.state.value.index)
        p.seekTo(60_000)
        p.onMediaButton(MediaButton.FAST_FORWARD)
        assertEquals(70_000, p.state.value.positionMs)
        p.onMediaButton(MediaButton.STOP)
        assertEquals(false, p.state.value.playing)
        assertEquals(0, p.state.value.positionMs)
        p.onMediaButton(MediaButton.RECORD) // ignored
        assertEquals(MediaButton.NEXT, MediaButton.fromWin(6))
        assertNull(MediaButton.fromWin(42))
    }

    @Test
    fun guidBytesAreComLayout() {
        val g = Guid("{99fa3ff4-1742-42a6-902e-087d41f965ec}")
        val b = g.bytes()
        assertEquals(listOf(0xf4, 0x3f, 0xfa, 0x99, 0x42, 0x17, 0xa6, 0x42, 0x90, 0x2e), b.take(10).map { it.toInt() and 0xff })
        assertEquals(g, Guid.fromBytes(b))
        assertEquals("{99fa3ff4-1742-42a6-902e-087d41f965ec}", g.toString())
    }

    @Test
    fun parameterizedIidsMatchWindowsHeaders() {
        // IVector<String>, from windows.foundation.collections.h.
        assertEquals(Guid("98b9acc1-4b56-532e-ac73-03d5291cca90"),
            Guid.parameterized("pinterface({913337e9-11a1-4345-a3a2-4e7f956e222d};string)"))
        // TypedEventHandler<SystemMediaTransportControls, ...ButtonPressedEventArgs> (windows.media.h); Windows calling
        // our handler in smtcOnAHiddenFrame / the live check is what proves it.
        assertEquals(Guid("0557e996-7b23-5bae-aa81-ea0d671143a4"), Smtc.IID_BUTTON_HANDLER)
    }

    @Test
    fun hstringRoundTrip() {
        org.junit.Assume.assumeTrue(WindowsMedia.isWindows)
        val text = "Beyoncé — 夜に駆ける 🎵"
        val h = WinRt.createString(text)
        try {
            assertEquals(text, WinRt.readString(h))
        } finally {
            WinRt.deleteString(h)
        }
        assertNull(WinRt.createString(""))
        assertEquals("", WinRt.readString(null))
    }

    /** Windows only: a real SMTC on a hidden frame takes a title and status and gives them back. */
    @Test
    fun smtcOnAHiddenFrame() {
        org.junit.Assume.assumeTrue(WindowsMedia.isWindows && !java.awt.GraphicsEnvironment.isHeadless())
        val hr = WinRt.roInitialize()
        assertTrue("RoInitialize 0x%08X".format(hr), hr >= 0 || hr == WinRt.RPC_E_CHANGED_MODE)
        var frame: javax.swing.JFrame? = null
        javax.swing.SwingUtilities.invokeAndWait {
            frame = javax.swing.JFrame("Prism test").apply { isUndecorated = true; addNotify() }
        }
        val handlersBefore = ComEventHandler.liveCount
        try {
            val smtc = Smtc.forWindow(com.sun.jna.Native.getComponentPointer(frame))
            smtc.onButton {}
            smtc.onSeek {}
            assertEquals("handlers registered", handlersBefore + 2, ComEventHandler.liveCount)
            smtc.setInfo(MediaInfo("Neon Harbor", "Lumen Bay", "Glass Hours", null))
            assertEquals("Neon Harbor", smtc.readTitle())
            assertEquals("Lumen Bay", smtc.readArtist())
            smtc.setStatus(MediaStatus.PAUSED)
            assertEquals(MediaStatus.PAUSED.winValue, smtc.readStatus())
            smtc.setTimeline(30_000, 221_000)
            smtc.setInfo(MediaInfo("Paper Moons", "Rue Laurel", "", "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj"))
            assertEquals("Paper Moons", smtc.readTitle())
            smtc.setInfo(null)
            smtc.setStatus(MediaStatus.CLOSED)
            // Closed: Windows takes the handlers back and lets them go, and every later call is ignored.
            smtc.close()
            awaitHandlers(handlersBefore)
            smtc.setInfo(MediaInfo("After", "Close", "", null))
            smtc.setStatus(MediaStatus.PLAYING)
            smtc.setTimeline(1_000, 2_000)
            assertEquals("", smtc.readTitle())
            smtc.close()
        } finally {
            javax.swing.SwingUtilities.invokeAndWait { frame?.dispose() }
        }
    }

    /**
     * Windows calls a handler's AddRef/Release from several threads at once (it says it's agile): the count mustn't
     * lose any. Called here through the handler's own vtable, as Windows does.
     */
    @Test
    fun handlerRefCountIsExactFromManyThreads() {
        org.junit.Assume.assumeTrue(WindowsMedia.isWindows)
        val h = ComEventHandler(Smtc.IID_BUTTON_HANDLER) { _, _ -> }
        val obj = ComPtr(h.pointer)
        val threads = (1..8).map {
            Thread {
                repeat(20_000) { obj.call(1); obj.call(2) }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        // One AddRef more: the count is our own reference plus that one.
        assertEquals(2, obj.call(1))
        assertEquals(1, obj.call(2))
        h.dispose()
    }

    /**
     * Windows only: sessions started and closed (as the app does at exit), then the garbage collector runs. Windows
     * mustn't be left holding handlers whose code was freed (it would crash the process when it lets them go or a
     * media key fires), and nothing of the session may be left behind.
     */
    @Test
    fun closedSessionsLeaveNothingBehind() {
        org.junit.Assume.assumeTrue(WindowsMedia.isWindows && !java.awt.GraphicsEnvironment.isHeadless())
        val handlersBefore = ComEventHandler.liveCount
        repeat(3) {
            val media = WindowsMedia.start(FakePlayer())!!
            val until = System.currentTimeMillis() + 5_000
            while (ComEventHandler.liveCount < handlersBefore + 2 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertEquals("the session's handlers", handlersBefore + 2, ComEventHandler.liveCount)
            media.close()
        }
        // Closed at once, while the session is still starting (it used to leave its window behind).
        repeat(5) { WindowsMedia.start(FakePlayer())!!.close() }
        repeat(5) { System.gc(); ByteArray(64 shl 20).also { it[it.size - 1] = 1 }; Thread.sleep(200) }
        awaitHandlers(handlersBefore)
        val until = System.currentTimeMillis() + 5_000
        while (sessionFrames().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("session windows left", emptyList<String>(), sessionFrames())
        repeat(3) { System.gc(); Thread.sleep(200) }
    }

    private fun sessionFrames() = java.awt.Frame.getFrames().filter { it.isDisplayable && it.title == "Prism" }.map { it.title }

    /** Windows lets go of removed handlers (maybe a little later, from its own thread). */
    private fun awaitHandlers(count: Int) {
        val until = System.currentTimeMillis() + 5_000
        while (ComEventHandler.liveCount != count && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals("handlers still held", count, ComEventHandler.liveCount)
    }
}
