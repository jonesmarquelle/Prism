package com.prism.music.ui.floating

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.prism.music.AppContainer
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.CarLyricsCard
import com.prism.music.playback.toSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Floating lyrics' rules, apart from Android so they can be tested. */
internal object FloatingLyricsRules {
    /** Paused this long, the bubble goes; it comes back with the music. */
    const val PAUSE_GRACE_MS = 30_000L

    /** A line is held this long past its end before the bubble shows the break mark, as the car's card does. */
    const val LINE_HOLD_MS = 1_500L

    /** What a break between lines (or the time before the first) shows. */
    const val BREAK = "♪"

    /**
     * Whether the bubble is up. [on]: the setting; [canDraw]: "Display over other apps" is allowed; [playing]: the music
     * plays (or is about to); [pausedSince]: when it was paused (elapsed realtime, 0 while it plays or never played);
     * [hasLyrics]: the song has timed lyrics; [closed]: its Close was tapped since Prism was last opened.
     */
    fun shows(
        on: Boolean, canDraw: Boolean, tv: Boolean, playing: Boolean, pausedSince: Long, now: Long,
        screenOn: Boolean, prismInFront: Boolean, closed: Boolean, hasLyrics: Boolean,
    ): Boolean {
        if (!on || !canDraw || tv || !screenOn || prismInFront || closed || !hasLyrics) return false
        if (playing) return true
        return pausedSince != 0L && now - pausedSince < PAUSE_GRACE_MS
    }

    /** What the bubble says: the sung [line], and the [next] one (dimmer), null when none is left. */
    data class Shown(val line: String, val next: String?)

    /**
     * Whether [lines] can follow the music: at least one sung line, and the sung lines don't all share one time. A "synced"
     * set stamped at a single moment (a sync saved with one line tapped: the rest take its time) can't follow anything: the
     * bubble sat on the break mark for the rest of the song, so such lyrics show no bubble, like plain ones.
     */
    fun follows(lines: List<LyricLine>): Boolean {
        val sung = lines.filter { it.isSung }
        // One sung line (an interlude, a chant) has nothing to share its time with: it follows.
        return sung.size == 1 || sung.map { it.timeMs }.distinct().size > 1
    }

    /** The bubble's text at [ms] of the song (the lyrics' time). Null: nothing to show (no lines). */
    fun shownAt(lines: List<LyricLine>, ms: Long): Shown? {
        if (lines.none { it.isSung }) return null
        val idx = CarLyricsCard.lineAt(lines, ms)
        val next = lines.drop(idx + 1).firstOrNull { it.isSung }?.text?.trim()
        val line = lines.getOrNull(idx)?.takeIf { it.isSung && !(it.endMs > 0 && ms >= it.endMs + LINE_HOLD_MS) }
        return Shown(line?.text?.trim() ?: BREAK, next)
    }

    /** How long until the bubble's text can change after [ms] (the next line, or the sung one's end); null: never. */
    fun nextChangeIn(lines: List<LyricLine>, ms: Long): Long? {
        val idx = CarLyricsCard.lineAt(lines, ms)
        val ends = lines.getOrNull(idx)?.endMs?.takeIf { it > 0 }?.plus(LINE_HOLD_MS)?.takeIf { it > ms }
        val starts = lines.drop(idx + 1).firstOrNull { it.timeMs > ms }?.timeMs
        return listOfNotNull(ends, starts).minOrNull()?.minus(ms)
    }

    /** The window took the bubble down: it had attached it, and it isn't attached now (just added isn't yet attached). */
    fun windowLost(attachedBefore: Boolean, attached: Boolean): Boolean = attachedBefore && !attached

    private val LyricLine.isSung get() = !isGap && text.isNotBlank()

    /** Where the bubble was left: "x,y" in px of the screen. Null: blank or unreadable (its starting place). */
    fun placeOf(stored: String): Pair<Int, Int>? {
        val parts = stored.split(',')
        if (parts.size != 2) return null
        val x = parts[0].trim().toIntOrNull() ?: return null
        val y = parts[1].trim().toIntOrNull() ?: return null
        return x to y
    }

    fun placeText(x: Int, y: Int): String = "$x,$y"

    /** [x], [y] kept so the whole bubble ([w] × [h]) is on a screen of [screenW] × [screenH]. */
    fun onScreen(x: Int, y: Int, w: Int, h: Int, screenW: Int, screenH: Int): Pair<Int, Int> =
        x.coerceIn(0, (screenW - w).coerceAtLeast(0)) to y.coerceIn(0, (screenH - h).coerceAtLeast(0))
}

/**
 * Floating lyrics (1.8.9.5, L2; off by default): a small bubble with the sung line, and the next one dimmer, over other
 * apps while Prism plays. Created by the playback service, like the lock screen's gate, and drawn with a plain View in
 * one overlay window: no service of its own and no Compose in that window.
 *
 * Nothing runs while the setting is off: no window, no receiver, no lyrics looked up, no clock. On, the bubble is up only
 * while the music plays (or was paused under 30 s), the screen is on, none of Prism's own screens is showing, and the
 * song has timed lyrics; it goes the moment the setting is turned off, and is never drawn without "Display over other apps". Its
 * clock wakes only when the line changes (or a second at most, for the playback speed), never while it's hidden.
 *
 * Drag moves it, and it stays where it was left (`floating_lyrics_place`, saved once the finger lifts); double tap opens Prism; a long
 * press shows Close, which hides it until Prism is next opened. Never on a TV.
 */
class FloatingLyrics internal constructor(
    private val context: Context,
    private val settings: Flow<AppSettings>,
    private val player: Player,
    private val scope: CoroutineScope,
    private val prismInFront: StateFlow<Boolean>,
    /** Prism's own screen was opened (not the lock screen's player): the only thing that undoes Close. */
    private val prismOpened: Flow<Unit> = emptyFlow(),
    private val lyricsOf: suspend (MediaItem) -> Lyrics?,
    private val position: () -> Long,
    private val savePlace: (String) -> Unit,
    private val openPrism: () -> Unit,
    private val isTv: Boolean,
    private val canDraw: () -> Boolean = { canDrawOverlays(context) },
    /** The screen's size in px (tests: set by hand). */
    private val screen: (() -> Pair<Int, Int>)? = null,
    /** Where the lyrics are looked up (tests: right where they're asked for). */
    private val loadOn: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) : Player.Listener {
    companion object {
        const val TAG = "PrismFloat"

        /** "Display over other apps" (Android's own answer; Prism holds it for its lock screen too). */
        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

        /**
         * The playback service's one call: made and started with its player and scope, and taken down with that scope (the
         * service cancels it as it ends), so the service needs nothing more.
         */
        fun startFor(service: Context, c: AppContainer, player: Player, scope: CoroutineScope): FloatingLyrics =
            FloatingLyrics(
                service, c.settings.flow, player, scope, c.visible, c.prismOpened,
                lyricsOf = { item -> item.toSong()?.let { c.lyrics.auto(it) } },
                position = { c.player.lyricPosition },
                savePlace = { c.settings.setFloatingLyricsPlace(it) },
                openPrism = { openPrism(service) },
                isTv = c.isTv,
            ).also { it.start() }

        private fun openPrism(context: Context) {
            val open = Intent(context, com.prism.music.PrismActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { context.startActivity(open) }.onFailure { Log.w(TAG, "couldn't open Prism: $it") }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val windows = context.getSystemService(WindowManager::class.java)
    private var settingsJob: Job? = null
    private var frontJob: Job? = null
    private var loadJob: Job? = null

    private var enabled = false
    private var storedPlace = ""
    private var textScale = 1f
    private var played = false
    private var pausedSince = 0L
    private var screenOn = true
    private var inFront = false
    /** Close was tapped: away until Prism is next opened. */
    private var closed = false
    private var registered = false
    private var stopped = false
    private var openedJob: Job? = null

    /** The song whose lyrics are loaded (its media id), and its timed lyrics (null: none, or still looking). */
    private var lyricsFor: String? = null
    private var lines: List<LyricLine>? = null

    private var bubble: FloatingLyricsBubble? = null
    private var params: WindowManager.LayoutParams? = null

    /** Whether the bubble is on the screen now (for tests). */
    internal val showing: Boolean get() = bubble != null

    /** What the bubble says now (for tests). */
    internal val shownText: FloatingLyricsRules.Shown? get() = bubble?.shown

    /** The bubble's current text sizes in px (for tests). */
    internal val bubbleLineTextSizePx: Float? get() = bubble?.lineTextSizePx
    internal val bubbleNextTextSizePx: Float? get() = bubble?.nextTextSizePx

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOn = false; update() }
                Intent.ACTION_SCREEN_ON -> { screenOn = true; update() }
            }
        }
    }

    private val tick = Runnable { refreshText() }
    private val pausedTooLong = Runnable { update() }

    fun start() {
        player.addListener(this)
        settingsJob = scope.launch(Dispatchers.Main) {
            settings.map { Triple(it.lyrics.floating, it.lyrics.floatingPlace, it.lyrics.floatingSize) }.distinctUntilChanged().collect { (on, place, size) ->
                enabled = on
                storedPlace = place
                textScale = size
                bubble?.setTextScale(size)
                update()
            }
        }
        frontJob = scope.launch(Dispatchers.Main) {
            prismInFront.collect { front ->
                inFront = front
                update()
            }
        }
        // Opening Prism undoes Close; the lock screen's player (also "in front") doesn't.
        openedJob = scope.launch(Dispatchers.Main) {
            prismOpened.collect { closed = false; update() }
        }
        // Backstop only: the service stops it by hand in onDestroy, before the player is released.
        scope.coroutineContext[Job]?.invokeOnCompletion {
            if (Looper.myLooper() == Looper.getMainLooper()) stop() else handler.post { stop() }
        }
    }

    /** Takes everything down at once; safe to call again (the service calls it, then the scope's end does). */
    fun stop() {
        if (stopped) return
        stopped = true
        player.removeListener(this)
        openedJob?.cancel()
        settingsJob?.cancel()
        frontJob?.cancel()
        loadJob?.cancel()
        enabled = false
        handler.removeCallbacksAndMessages(null)
        unregister()
        hide()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = update()
    override fun onPlaybackStateChanged(playbackState: Int) = update()
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = update()
    override fun onIsPlayingChanged(isPlaying: Boolean) = refreshText()
    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = refreshText()
    override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) = refreshText()

    /** Playing, or about to be: a song loading isn't a pause. */
    private fun wantsToPlay() = player.playWhenReady && player.mediaItemCount > 0 &&
        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

    /** Whether the bubble could show at all, lyrics aside: only then is anything looked up or listened for. */
    private fun switchedOn() = enabled && !isTv && canDraw()

    private fun update() {
        if (stopped) return
        handler.removeCallbacks(pausedTooLong)
        val now = SystemClock.elapsedRealtime()
        val playing = wantsToPlay()
        // Stopped (or the queue ran out), not paused: no 30 s of grace, the bubble goes now.
        val stoppedNow = player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED
        if (player.mediaItemCount == 0 || stoppedNow) { played = false; pausedSince = 0L }
        else if (playing) { played = true; pausedSince = 0L }
        else if (played && pausedSince == 0L) pausedSince = now

        if (!switchedOn()) {
            unregister()
            loadJob?.cancel(); loadJob = null; lyricsFor = null; lines = null
            hide()
            return
        }
        register()
        val item = player.currentMediaItem
        if (item == null) { lyricsFor = null; lines = null }
        else if (item.mediaId != lyricsFor) load(item)

        val wanted = FloatingLyricsRules.shows(
            on = true, canDraw = true, tv = false, playing = playing, pausedSince = pausedSince, now = now,
            screenOn = screenOn, prismInFront = inFront, closed = closed, hasLyrics = lines != null,
        )
        if (!wanted) { hide(); return }
        if (pausedSince != 0L) handler.postDelayed(pausedTooLong, FloatingLyricsRules.PAUSE_GRACE_MS - (now - pausedSince))
        show()
        refreshText()
    }

    private fun load(item: MediaItem) {
        lyricsFor = item.mediaId
        lines = null
        loadJob?.cancel()
        loadJob = scope.launch(Dispatchers.Main) {
            val found = withContext(loadOn) { runCatching { lyricsOf(item) }.getOrNull() }
            if (lyricsFor != item.mediaId) return@launch
            lines = found?.takeIf { it.synced }?.lines?.takeIf { l -> FloatingLyricsRules.follows(l) }
            update()
        }
    }

    private fun register() {
        if (registered) return
        registered = true
        screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun unregister() {
        if (!registered) return
        registered = false
        runCatching { context.unregisterReceiver(receiver) }
    }

    private fun show() {
        if (bubble != null) return
        val view = FloatingLyricsBubble(
            context,
            onMoved = { x, y -> moved(x, y) },
            onMovedEnd = { placed() },
            onOpen = openPrism,
            onClose = { closed = true; update() },
            textScale = textScale,
        )
        val start = FloatingLyricsRules.placeOf(storedPlace) ?: startPlace()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Never takes the keyboard or touches outside itself: the app under it works as before.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // LEFT, not START: x is a distance from the left edge, so a drag follows the finger in right-to-left layouts too.
            gravity = Gravity.TOP or Gravity.LEFT
            x = start.first
            y = start.second
            title = "Prism floating lyrics"
        }
        val added = runCatching { windows.addView(view, lp) }
        if (added.isFailure) {
            // The permission went between the check and here: nothing shows, and the next change looks again.
            Log.w(TAG, "couldn't add the bubble: ${added.exceptionOrNull()}")
            return
        }
        bubble = view
        params = lp
        registerCallbacks()
        // A place saved on a bigger screen, or before the phone turned, is brought back on once it's measured; a longer
        // line that widens the bubble near an edge is brought back on too.
        view.post { keepOnScreen() }
        view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) keepOnScreen() }
    }

    private fun hide() {
        handler.removeCallbacks(tick)
        val view = bubble ?: return
        bubble = null
        params = null
        unregisterCallbacks()
        runCatching { windows.removeView(view) }
    }

    /** A turn or a resize while it's up: the bubble is brought back on the screen. */
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            handler.post { keepOnScreen() }
        }
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {}
    }
    private var callbacksOn = false

    private fun registerCallbacks() {
        if (callbacksOn) return
        callbacksOn = true
        context.registerComponentCallbacks(configCallbacks)
    }

    private fun unregisterCallbacks() {
        if (!callbacksOn) return
        callbacksOn = false
        runCatching { context.unregisterComponentCallbacks(configCallbacks) }
    }

    private fun startPlace(): Pair<Int, Int> {
        val m = context.resources.displayMetrics
        return (16 * m.density).toInt() to (m.heightPixels * 0.18f).toInt()
    }

    private fun screenSize(): Pair<Int, Int> {
        screen?.let { return it() }
        // The window's own bounds follow a turn or a resized display; the resources' metrics can lag.
        if (Build.VERSION.SDK_INT >= 30) {
            val b = windows.currentWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) return b.width() to b.height()
        }
        val m = context.resources.displayMetrics
        return m.widthPixels to m.heightPixels
    }

    private fun moved(dx: Int, dy: Int) {
        val view = bubble ?: return
        val lp = params ?: return
        val (w, h) = screenSize()
        val (x, y) = FloatingLyricsRules.onScreen(lp.x + dx, lp.y + dy, view.width, view.height, w, h)
        lp.x = x
        lp.y = y
        if (runCatching { windows.updateViewLayout(view, lp) }.isFailure) hide()
    }

    private fun placed() {
        val lp = params ?: return
        val text = FloatingLyricsRules.placeText(lp.x, lp.y)
        storedPlace = text
        savePlace(text)
    }

    private fun keepOnScreen() {
        val view = bubble ?: return
        val lp = params ?: return
        val (w, h) = screenSize()
        val (x, y) = FloatingLyricsRules.onScreen(lp.x, lp.y, view.width, view.height, w, h)
        if (x == lp.x && y == lp.y) return
        lp.x = x
        lp.y = y
        if (runCatching { windows.updateViewLayout(view, lp) }.isFailure) hide()
    }

    /** The line as it stands, then a wake-up for when it next changes (only while the music moves). */
    private fun refreshText() {
        handler.removeCallbacks(tick)
        val view = bubble ?: return
        // The permission went while it was up (or the window is gone): nothing is drawn or ticked on a detached view.
        if (!canDraw()) { update(); return }
        if (FloatingLyricsRules.windowLost(view.attachedBefore, view.isAttachedToWindow)) { hide(); return }
        val l = lines ?: return
        val pos = position()
        FloatingLyricsRules.shownAt(l, pos)?.let { view.show(it) }
        if (!player.isPlaying) return
        val speed = player.playbackParameters.speed.takeIf { it > 0f } ?: 1f
        val wait = FloatingLyricsRules.nextChangeIn(l, pos)?.let { (it / speed).toLong() } ?: return
        handler.postDelayed(tick, wait.coerceIn(40L, 1_000L))
    }
}
