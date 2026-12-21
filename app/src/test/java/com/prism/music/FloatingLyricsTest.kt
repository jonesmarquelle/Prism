package com.prism.music

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsPrefs
import com.prism.music.ui.floating.FloatingLyrics
import com.prism.music.ui.floating.FloatingLyricsBubble
import com.prism.music.ui.floating.FloatingLyricsRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration

/**
 * L2 floating lyrics (1.8.9.5): when the bubble is in its window over other apps and what it says, with the player, the
 * screen, Prism's own screens and the permission played by hand.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class FloatingLyricsTest {
    private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var playing = true
        var songs = listOf("one")
        var at = 0
        var stoppedByStop = false

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(songs.map { MediaItemData.Builder(it).setMediaItem(MediaItem.Builder().setMediaId(it).build()).build() })
            .setCurrentMediaItemIndex(at)
            .setPlaybackState(if (songs.isEmpty() || stoppedByStop) Player.STATE_IDLE else Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        fun change(block: FakePlayer.() -> Unit) {
            block()
            invalidateState()
        }
    }

    private val app: Application = RuntimeEnvironment.getApplication()
    private val player = FakePlayer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val settings = MutableStateFlow(AppSettings(lyrics = LyricsPrefs(floating = true)))
    private val front = MutableStateFlow(false)
    private val prismOpened = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var screenSize = 1_080 to 2_000
    private var allowed = true
    private var positionMs = 0L
    private val saved = mutableListOf<String>()
    private var opened = 0
    private var gate: FloatingLyrics? = null

    private val timed = Lyrics(
        LyricsSource.LRCLIB, synced = true,
        listOf(
            LyricLine(1_000, "First line", endMs = 3_000),
            LyricLine(3_000, "Second line", endMs = 5_000),
            LyricLine(5_000, "", isGap = true),
            LyricLine(20_000, "Third line", endMs = 22_000),
        ),
    )
    private var lyricsFor: (String) -> Lyrics? = { timed }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun start(tv: Boolean = false) {
        gate = FloatingLyrics(
            app, settings, player, scope, front, prismOpened,
            lyricsOf = { lyricsFor(it.mediaId) },
            position = { positionMs },
            savePlace = { saved += it },
            openPrism = { opened++ },
            isTv = tv,
            canDraw = { allowed },
            screen = { screenSize },
            loadOn = Dispatchers.Unconfined,
        ).also { it.start() }
        idle()
    }

    private fun change(block: FakePlayer.() -> Unit) {
        player.change(block)
        idle()
    }

    private val windows get() = Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(WindowManager::class.java))
    private fun bubbles() = windows.views.filterIsInstance<FloatingLyricsBubble>()
    private fun up(): Boolean {
        val shown = gate!!.showing
        assertEquals("the gate and the window agree", if (shown) 1 else 0, bubbles().size)
        return shown
    }

    @After fun cleanUp() {
        gate?.stop()
        scope.cancel()
        idle()
    }

    @Test fun onAndPlayingTheBubbleShowsTheSungLineAndMovesWithTheClock() {
        positionMs = 1_200
        start()
        assertTrue(up())
        assertEquals(FloatingLyricsRules.Shown("First line", "Second line"), gate!!.shownText)
        // The clock wakes for the next line, not before.
        positionMs = 3_100
        pass(2_000)
        assertEquals(FloatingLyricsRules.Shown("Second line", "Third line"), gate!!.shownText)
        // A break between lines shows the mark, with the line to come.
        positionMs = 6_600
        pass(2_000)
        assertEquals(FloatingLyricsRules.Shown(FloatingLyricsRules.BREAK, "Third line"), gate!!.shownText)
    }

    @Test fun offByDefaultAndGoneTheMomentItIsTurnedOff() {
        assertFalse("a fresh install has it off", AppSettings().lyrics.floating)
        settings.value = AppSettings()
        start()
        assertFalse(up())
        settings.value = AppSettings(lyrics = LyricsPrefs(floating = true))
        idle()
        assertTrue(up())
        settings.value = AppSettings(lyrics = LyricsPrefs(floating = false))
        idle()
        assertFalse("turned off, the bubble goes at once", up())
        assertTrue("and nothing of it is left", windows.views.isEmpty())
    }

    @Test fun withoutThePermissionNothingIsEverAdded() {
        allowed = false
        start()
        change { playing = false }
        change { playing = true }
        assertFalse(up())
        assertTrue(windows.views.isEmpty())
        // Allowed later (from Settings), it comes with the next change.
        allowed = true
        change { playing = false }
        change { playing = true }
        assertTrue(up())
    }

    @Test fun pausedThirtySecondsItGoesAndComesBackWithTheMusic() {
        start()
        change { playing = false }
        pass(10_000)
        assertTrue("a short pause keeps it", up())
        pass(21_000)
        assertFalse("paused 30 s, it goes", up())
        change { playing = true }
        assertTrue("playing again, it's back", up())
    }

    @Test fun stoppedNotPausedItGoesAtOnce() {
        start()
        change { playing = false; stoppedByStop = true }
        assertFalse("a stop isn't a pause: no 30 s of grace", up())
    }

    @Test fun hiddenWhilePrismIsInFront() {
        start()
        front.value = true
        idle()
        assertFalse(up())
        front.value = false
        idle()
        assertTrue(up())
    }

    @Test fun hiddenWhileTheScreenIsOff() {
        start()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        idle()
        assertFalse(up())
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        idle()
        assertTrue(up())
    }

    @Test fun neverOnATv() {
        start(tv = true)
        assertFalse(up())
        assertTrue(windows.views.isEmpty())
    }

    @Test fun aSongWithoutTimedLyricsShowsNoBubble() {
        lyricsFor = { id -> if (id == "two") Lyrics(LyricsSource.LRCLIB, synced = false, listOf(LyricLine(-1, "Plain words"))) else timed }
        player.songs = listOf("one", "two")
        start()
        assertTrue(up())
        change { at = 1 }
        assertFalse("plain lyrics have no sung line", up())
        change { at = 0 }
        assertTrue(up())
    }

    // L2 (A16 check): the owner's own sync of a song had one line stamped and every other line took that time, so the
    // bubble sat on the break mark all the song while the lyrics were "synced".
    @Test fun lyricsAllStampedAtOneTimeShowNoBubble() {
        val oneStamp = Lyrics(
            LyricsSource.USER, synced = true,
            listOf(LyricLine(0, "", isGap = true, endMs = 72_440)) + (1..5).map { LyricLine(72_440, "line $it") },
        )
        lyricsFor = { id -> if (id == "two") oneStamp else timed }
        player.songs = listOf("one", "two")
        start()
        assertTrue(up())
        change { at = 1 }
        assertFalse("lines at one time can't follow the music", up())
        assertFalse(FloatingLyricsRules.follows(oneStamp.lines))
        assertTrue(FloatingLyricsRules.follows(timed.lines))
        // A song with one sung line (an interlude, a chant) still follows; an opening pair at one time doesn't stop a sync.
        assertTrue(FloatingLyricsRules.follows(listOf(LyricLine(12_000, "line one"))))
        assertTrue(FloatingLyricsRules.follows(listOf(LyricLine(5_000, "line one"), LyricLine(5_000, "line two"), LyricLine(9_000, "line three"))))
    }

    @Test fun closeHidesItUntilPrismIsNextOpened() {
        start()
        bubbles().single().showClose()
        assertTrue(bubbles().single().closeShown)
        bubbles().single().performAccessibilityAction(closeAction(), null)
        idle()
        assertFalse(up())
        change { playing = false }
        change { playing = true }
        assertFalse("still closed with the next song or play", up())
        prismOpened.tryEmit(Unit)
        idle()
        assertTrue("opening Prism undoes Close", up())
    }

    @Test fun theLockScreenPlayerComingAndGoingKeepsItClosed() {
        start()
        bubbles().single().performAccessibilityAction(closeAction(), null)
        idle()
        assertFalse(up())
        // The lock screen's player is a screen of Prism's (in front), but it isn't Prism being opened.
        front.value = true
        idle()
        front.value = false
        idle()
        assertFalse("still closed after the lock screen's player", up())
        change { playing = false }
        change { playing = true }
        assertFalse(up())
        prismOpened.tryEmit(Unit)
        idle()
        assertTrue(up())
    }

    @Test fun stoppedByHandItIsGoneAtOnceEvenWithAChildStillBusy() {
        start()
        assertTrue(up())
        val release = CountDownLatch(1)
        // A child that can't be cancelled: the scope's end (and its completion callback) waits for it.
        scope.launch(Dispatchers.Default) { withContext(NonCancellable) { release.await() } }
        scope.cancel()
        idle()
        gate!!.stop()
        assertTrue("the service's onDestroy takes it down, not the scope's end", windows.views.isEmpty())
        assertFalse(gate!!.showing)
        release.countDown()
        idle()
        gate!!.stop() // again, as the scope finally ends: harmless
        assertTrue(windows.views.isEmpty())
        gate = null
    }

    @org.robolectric.annotation.Config(sdk = [34], application = Application::class, qualifiers = "ar-rtl")
    @Test fun dragFollowsTheFingerInARightToLeftLayoutToo() {
        settings.value = AppSettings(lyrics = LyricsPrefs(floating = true, floatingPlace = "40,100"))
        start()
        val bubble = bubbles().single()
        assertEquals(View.LAYOUT_DIRECTION_RTL, app.resources.configuration.layoutDirection)
        bubble.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        bubble.layout(0, 0, 300, 100)
        val lp = bubble.layoutParams as WindowManager.LayoutParams
        assertEquals(
            "x counts from the left edge in either direction",
            Gravity.LEFT, Gravity.getAbsoluteGravity(lp.gravity, View.LAYOUT_DIRECTION_RTL) and Gravity.HORIZONTAL_GRAVITY_MASK,
        )
        val t = SystemClock.uptimeMillis()
        bubble.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_MOVE, 160f, 180f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(t, t + 32, MotionEvent.ACTION_UP, 160f, 180f, 0))
        idle()
        assertEquals("dragged right, it goes right", listOf("100,180"), saved)
        // And not off the right edge: the measured width counts.
        val t2 = SystemClock.uptimeMillis()
        bubble.dispatchTouchEvent(MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 16, MotionEvent.ACTION_MOVE, 2_100f, 100f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 32, MotionEvent.ACTION_UP, 2_100f, 100f, 0))
        idle()
        assertEquals("the right edge is its edge", 1_080 - bubble.width, lp.x)
        assertTrue(bubble.width > 0)
    }

    @Test fun aTurnBringsTheBubbleBackOnTheScreen() {
        settings.value = AppSettings(lyrics = LyricsPrefs(floating = true, floatingPlace = "900,1800"))
        start()
        val bubble = bubbles().single()
        bubble.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        bubble.layout(0, 0, 200, 100)
        val lp = bubble.layoutParams as WindowManager.LayoutParams
        // Measured 200 wide, the saved x of 900 would run past a 1,080-wide screen: brought back on as it's laid out.
        assertEquals(880 to 1_800, lp.x to lp.y)
        screenSize = 2_000 to 1_080 // turned sideways
        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()
        assertEquals(880 to 1_080 - bubble.height, lp.x to lp.y)
        screenSize = 600 to 800 // a smaller display
        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()
        assertEquals(600 - bubble.width to 800 - bubble.height, lp.x to lp.y)
        // Down, nothing is left listening.
        settings.value = AppSettings()
        idle()
        screenSize = 100 to 100
        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()
        assertTrue(windows.views.isEmpty())
    }

    @Test fun thePermissionTakenAwayWhileItIsUpTakesItDownAtTheNextTick() {
        positionMs = 1_200
        start()
        assertTrue(up())
        allowed = false
        pass(1_100)
        assertFalse("no ticker keeps drawing on a window it may not have", up())
        assertTrue(windows.views.isEmpty())
        allowed = true
        change { playing = false }
        change { playing = true }
        assertTrue("and it comes back once allowed again", up())
    }

    @Test fun aWindowThatWentAwayIsToldFromOneNotYetAttached() {
        // Right after addView it isn't attached yet (the first frame does that): not a lost window.
        assertFalse(FloatingLyricsRules.windowLost(attachedBefore = false, attached = false))
        assertFalse(FloatingLyricsRules.windowLost(attachedBefore = true, attached = true))
        assertTrue("attached once, not any more: the system took it down", FloatingLyricsRules.windowLost(attachedBefore = true, attached = false))
    }

    @Test fun theLastLineIsNotStuckAtExactlyItsHoldEnd() {
        positionMs = 22_000 + FloatingLyricsRules.LINE_HOLD_MS - 100
        start()
        assertEquals("Third line", gate!!.shownText!!.line)
        positionMs = 22_000 + FloatingLyricsRules.LINE_HOLD_MS
        pass(200)
        assertEquals(FloatingLyricsRules.BREAK, gate!!.shownText!!.line)
        assertNull("nothing more to wake for", FloatingLyricsRules.nextChangeIn(timed.lines, positionMs))
        assertEquals(FloatingLyricsRules.Shown(FloatingLyricsRules.BREAK, null), FloatingLyricsRules.shownAt(timed.lines, 22_000 + FloatingLyricsRules.LINE_HOLD_MS))
    }

    @Test fun theBubbleSpeaksOnceAndNeverTheBreakMark() {
        positionMs = 1_200
        start()
        val bubble = bubbles().single()
        assertEquals("First line\nSecond line", bubble.contentDescription.toString())
        for (i in 0 until bubble.childCount) {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, bubble.getChildAt(i).importantForAccessibility)
        }
        positionMs = 30_000
        pass(2_000)
        assertNull("a break with nothing to come says nothing", bubble.contentDescription)
        bubble.showClose()
        val close = (0 until bubble.childCount).map { bubble.getChildAt(it) }.last() as android.widget.TextView
        assertTrue("Close is at least 48 dp tall", close.minHeight >= 48 * app.resources.displayMetrics.density)
        assertTrue("and 48 dp wide", close.minWidth >= 48 * app.resources.displayMetrics.density)
    }

    @Test fun dragMovesItAndItStaysWhereItWasLeft() {
        settings.value = AppSettings(lyrics = LyricsPrefs(floating = true, floatingPlace = "40,100"))
        start()
        val bubble = bubbles().single()
        val lp = bubble.layoutParams as WindowManager.LayoutParams
        assertEquals(40 to 100, lp.x to lp.y)
        val t = SystemClock.uptimeMillis()
        bubble.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 100f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_MOVE, 160f, 180f, 0))
        bubble.dispatchTouchEvent(MotionEvent.obtain(t, t + 32, MotionEvent.ACTION_UP, 160f, 180f, 0))
        idle()
        assertEquals(listOf("100,180"), saved)
        assertEquals("a drag doesn't open Prism", 0, opened)
    }

    @Test fun theServiceTakesItDownWithItsScope() {
        start()
        assertTrue(up())
        scope.cancel()
        idle()
        assertTrue(windows.views.isEmpty())
        gate = null
    }

    @Test fun theRulesForWhatItSays() {
        val lines = timed.lines
        assertEquals("before the first line: the mark, and the line to come", FloatingLyricsRules.Shown(FloatingLyricsRules.BREAK, "First line"), FloatingLyricsRules.shownAt(lines, 0))
        assertEquals(FloatingLyricsRules.Shown("Third line", null), FloatingLyricsRules.shownAt(lines, 21_000))
        assertEquals("held a moment past its end", FloatingLyricsRules.Shown("Third line", null), FloatingLyricsRules.shownAt(lines, 23_000))
        assertEquals(FloatingLyricsRules.Shown(FloatingLyricsRules.BREAK, null), FloatingLyricsRules.shownAt(lines, 30_000))
        assertNull("nothing to sing, nothing to show", FloatingLyricsRules.shownAt(listOf(LyricLine(0, "", isGap = true)), 0))
        assertEquals(800L, FloatingLyricsRules.nextChangeIn(lines, 200))
        assertEquals(1_000L, FloatingLyricsRules.nextChangeIn(lines, 2_000))
        assertNull(FloatingLyricsRules.nextChangeIn(lines, 30_000))
        assertEquals(12 to 34, FloatingLyricsRules.placeOf("12,34"))
        assertNull(FloatingLyricsRules.placeOf(""))
        assertNull(FloatingLyricsRules.placeOf("a,b"))
        assertEquals("a place off a smaller screen is brought back on", 980 to 1_900, FloatingLyricsRules.onScreen(2_000, 3_000, 100, 100, 1_080, 2_000))
    }

    @Test fun theRulesForWhenItShows() {
        fun shows(on: Boolean = true, canDraw: Boolean = true, tv: Boolean = false, playing: Boolean = true, pausedSince: Long = 0L, now: Long = 100_000L,
                  screenOn: Boolean = true, front: Boolean = false, closed: Boolean = false, lyrics: Boolean = true) =
            FloatingLyricsRules.shows(on, canDraw, tv, playing, pausedSince, now, screenOn, front, closed, lyrics)
        assertTrue(shows())
        assertFalse(shows(on = false))
        assertFalse(shows(canDraw = false))
        assertFalse(shows(tv = true))
        assertFalse(shows(screenOn = false))
        assertFalse(shows(front = true))
        assertFalse(shows(closed = true))
        assertFalse(shows(lyrics = false))
        assertTrue(shows(playing = false, pausedSince = 90_000L))
        assertFalse(shows(playing = false, pausedSince = 70_000L))
        assertFalse("never played", shows(playing = false, pausedSince = 0L))
    }

    @Test fun sizeSettingScalesTheBubblesTextAnd100PercentIsUnchanged() {
        start()
        val baseLine = gate!!.bubbleLineTextSizePx!!
        val baseNext = gate!!.bubbleNextTextSizePx!!
        val scaledDensity = app.resources.displayMetrics.scaledDensity
        assertEquals("default 100% keeps 15 sp main line", 15f * scaledDensity, baseLine, 0.01f)
        assertEquals("default 100% keeps 13 sp next line", 13f * scaledDensity, baseNext, 0.01f)

        settings.value = AppSettings(lyrics = LyricsPrefs(floating = true, floatingSize = 1.4f))
        idle()
        assertEquals("140% scales main line", baseLine * 1.4f, gate!!.bubbleLineTextSizePx!!, 0.01f)
        assertEquals("140% scales next line", baseNext * 1.4f, gate!!.bubbleNextTextSizePx!!, 0.01f)

        settings.value = AppSettings(lyrics = LyricsPrefs(floating = true, floatingSize = 0.8f))
        idle()
        assertEquals("80% scales main line", baseLine * 0.8f, gate!!.bubbleLineTextSizePx!!, 0.01f)
        assertEquals("80% scales next line", baseNext * 0.8f, gate!!.bubbleNextTextSizePx!!, 0.01f)
    }

    private fun closeAction(): Int {
        val info = android.view.accessibility.AccessibilityNodeInfo.obtain()
        bubbles().single().onInitializeAccessibilityNodeInfo(info)
        return info.actionList.single { it.label == app.getString(R.string.close) }.id
    }
}
