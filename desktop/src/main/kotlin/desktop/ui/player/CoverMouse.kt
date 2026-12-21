package desktop.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.GesturePrefs
import com.prism.music.data.prefs.PlayerGesture
import kotlin.math.abs

/** What the cover's mouse actions can do on the desktop's full player. */
class PlayerGestureActions(
    val next: () -> Unit = {},
    val previous: () -> Unit = {},
    /** Moves the playhead by this many milliseconds (back when negative). */
    val seekBy: (Long) -> Unit = {},
    val togglePlay: () -> Unit = {},
    val like: () -> Unit = {},
    /** Shows Up next in the side panel. */
    val queue: () -> Unit = {},
    /** Opens or closes the lyrics. */
    val lyrics: () -> Unit = {},
    /** Turns Player → Edge to edge on or off. */
    val fullBleed: () -> Unit = {},
    /** Turns the full window view on or off. */
    val immersive: () -> Unit = {},
    /** Opens the player's ⋯ menu. */
    val menu: () -> Unit = {},
    /** Opens the sleep timer. */
    val sleep: () -> Unit = {},
)

/** One of the cover's mouse actions (Settings → Keys & mouse → On the cover), as the phone names its gestures. */
enum class CoverMouseAction { CLICK, DOUBLE_CLICK, RIGHT_CLICK, SCROLL_LEFT, SCROLL_RIGHT, SCROLL }

/** What [action] is set to do ([GesturePrefs]: the phone's keys, a tap being a click and a swipe a drag or a scroll). */
fun GesturePrefs.gestureFor(action: CoverMouseAction): PlayerGesture = when (action) {
    CoverMouseAction.CLICK -> coverTap
    CoverMouseAction.DOUBLE_CLICK -> coverDoubleTap
    CoverMouseAction.RIGHT_CLICK -> coverLongPress
    CoverMouseAction.SCROLL_LEFT -> coverSwipeLeft
    CoverMouseAction.SCROLL_RIGHT -> coverSwipeRight
    CoverMouseAction.SCROLL -> coverSwipeUp
}

/**
 * Does [g] (the phone's runGesture, for a window). [sideFraction] is where a double-click landed across the cover (0 its
 * left edge, 1 its right): "Seek by side" goes back on the left half and ahead on the right by [sideSeconds] (Double-click
 * seeks; 0: off). What the desktop has no part for yet (video, Sing, stop) does nothing.
 */
fun runPlayerGesture(g: PlayerGesture, a: PlayerGestureActions, sideFraction: Float = 0.5f, sideSeconds: Int = 10) {
    when (g) {
        PlayerGesture.NEXT -> a.next()
        PlayerGesture.PREVIOUS -> a.previous()
        PlayerGesture.SEEK_BACK -> a.seekBy(-10_000L)
        PlayerGesture.SEEK_AHEAD -> a.seekBy(10_000L)
        PlayerGesture.SEEK_SIDES -> if (sideSeconds > 0) a.seekBy(if (sideFraction < 0.5f) -sideSeconds * 1000L else sideSeconds * 1000L)
        PlayerGesture.PLAY_PAUSE -> a.togglePlay()
        PlayerGesture.LIKE -> a.like()
        PlayerGesture.QUEUE -> a.queue()
        PlayerGesture.LYRICS -> a.lyrics()
        PlayerGesture.FULL_BLEED -> a.fullBleed()
        PlayerGesture.IMMERSIVE -> a.immersive()
        PlayerGesture.MENU -> a.menu()
        PlayerGesture.SLEEP -> a.sleep()
        PlayerGesture.VIDEO, PlayerGesture.SING, PlayerGesture.STOP, PlayerGesture.OPEN, PlayerGesture.NONE -> {}
    }
}

/** A drag on the cover this far (and mostly one way) is a swipe. */
private val SWIPE_DISTANCE = 80.dp

/** One flick of the wheel or the trackpad does one action, not one per notch. */
private const val SCROLL_REST_MS = 450L

/**
 * The cover's mouse actions, as Settings → Keys & mouse sets them ([gestures]): a click, a double-click (where it lands
 * says the side for "Seek by side"), a right-click or a held press, a drag left, right or up (the phone's swipes), and
 * the wheel or trackpad (sideways for the left and right swipes, up or down for "Scroll on the cover"). [onAction] gets
 * each one with where it landed across the area (0…1). Clicks on buttons inside the area stay theirs.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.coverMouse(gestures: GesturePrefs, onAction: (CoverMouseAction, Float) -> Unit): Modifier {
    val act by rememberUpdatedState(onAction)
    val doubleOn by rememberUpdatedState(gestures.coverDoubleTap != PlayerGesture.NONE)
    val lastScroll = remember { longArrayOf(0L) }
    val wheel = remember { floatArrayOf(0f, 0f) }
    return this
        // A right-click (its own press, ahead of the click handling below).
        .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { e ->
            if (e.buttons.isSecondaryPressed) {
                val p = e.changes.firstOrNull() ?: return@onPointerEvent
                p.consume()
                act(CoverMouseAction.RIGHT_CLICK, if (size.width > 0) (p.position.x / size.width).coerceIn(0f, 1f) else 0.5f)
            }
        }
        .pointerInput(Unit) {
            val swipe = SWIPE_DISTANCE.toPx()
            fun across(o: Offset) = if (size.width > 0) (o.x / size.width).coerceIn(0f, 1f) else 0.5f
            awaitEachGesture {
                val down = awaitFirstDown()
                if (currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
                var moved = Offset.Zero
                var dragging = false
                var ended = false
                // Up before the long-press time: a click (or the first of a double-click); a move past the slop: a drag.
                withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (!ended) {
                        val e = awaitPointerEvent()
                        val p = e.changes.firstOrNull { it.id == down.id }
                        if (p == null) { ended = true; break }
                        moved = p.position - down.position
                        if (!dragging && moved.getDistance() > viewConfiguration.touchSlop) dragging = true
                        if (dragging) p.consume()
                        if (!p.pressed) ended = true
                    }
                }
                if (!ended && !dragging) {
                    // Held without moving: the long press (the same action as a right-click).
                    act(CoverMouseAction.RIGHT_CLICK, across(down.position))
                    do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
                    return@awaitEachGesture
                }
                if (dragging) {
                    while (!ended) {
                        val e = awaitPointerEvent()
                        val p = e.changes.firstOrNull { it.id == down.id } ?: break
                        moved = p.position - down.position
                        p.consume()
                        if (!p.pressed) ended = true
                    }
                    when {
                        abs(moved.x) >= swipe && abs(moved.x) > abs(moved.y) ->
                            act(if (moved.x < 0) CoverMouseAction.SCROLL_LEFT else CoverMouseAction.SCROLL_RIGHT, across(down.position))
                        moved.y <= -swipe && abs(moved.y) > abs(moved.x) -> act(CoverMouseAction.SCROLL, across(down.position))
                    }
                    return@awaitEachGesture
                }
                // A click: with a double-click set, wait a moment for the second one.
                if (!doubleOn) { act(CoverMouseAction.CLICK, across(down.position)); return@awaitEachGesture }
                val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
                if (second == null) { act(CoverMouseAction.CLICK, across(down.position)); return@awaitEachGesture }
                second.consume()
                do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
                act(CoverMouseAction.DOUBLE_CLICK, across(second.position))
            }
        }
        .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Main) { e ->
            val change = e.changes.firstOrNull() ?: return@onPointerEvent
            if (change.isConsumed) return@onPointerEvent
            val d = change.scrollDelta
            val now = System.currentTimeMillis()
            if (now - lastScroll[0] < SCROLL_REST_MS) { change.consume(); return@onPointerEvent }
            wheel[0] += d.x; wheel[1] += d.y
            val (x, y) = wheel[0] to wheel[1]
            val action = when {
                abs(x) >= 1f && abs(x) > abs(y) -> if (x < 0) CoverMouseAction.SCROLL_LEFT else CoverMouseAction.SCROLL_RIGHT
                abs(y) >= 1f -> CoverMouseAction.SCROLL
                else -> null
            } ?: return@onPointerEvent
            wheel[0] = 0f; wheel[1] = 0f
            lastScroll[0] = now
            change.consume()
            act(action, 0.5f)
        }
}
