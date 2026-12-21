package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PlayerGesture
import com.prism.music.data.prefs.SessionButton
import com.prism.music.tr
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.PickListRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.ui.settings.DesktopWords
import desktop.ui.settings.Group
import desktop.ui.settings.OrderRow
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import kotlin.math.roundToInt

/** One of the gesture menus: its row's [title], the stored [key], what it does [now] and as Prism comes, and its [choices]. */
private class MouseMenu(val title: String, val key: String, val now: PlayerGesture, val default: PlayerGesture, val choices: List<PlayerGesture>, val info: String? = null)

/** The steps a double click on the cover's side may seek, in seconds (the phone's DOUBLE_TAP_STEPS). */
private val DOUBLE_CLICK_STEPS = listOf(3, 5, 10, 15)

/**
 * Settings → Keys & mouse: the phone's Gestures & buttons for a mouse. The cover's tap, double tap and long press are a
 * click, a double-click and a right-click; its swipes are a scroll; the mini player's swipes are scrolls on the player
 * bar. The same stored keys as the phone (a phone backup's gestures come along). The buttons outside Prism are the
 * tray's and the mini player's. Haptics, tab swipes, portrait lock and picture in picture are phone-only.
 */
object KeysMousePage : PageSpec {
    override val keys = listOf(
        "cover_tap", "cover_swipe_left", "cover_swipe_right", "cover_swipe_up", "cover_double_tap", "double_tap_seek_seconds", "cover_long_press",
        "mini_swipe_left", "mini_swipe_right", "mini_swipe_up", "mini_swipe_down",
        "player_gestures_everywhere", "hold_seek_seconds", "row_swipes", "lyrics_cover_plays", "session_buttons",
    )

    override fun value(s: AppSettings): String = DesktopWords.COVER_CLICK + ": " + s.gestures.coverTap.label

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        val g = s.gestures
        val dg = d.gestures
        val seconds: (Int) -> String = { "$it s" }
        val holdText: (Int) -> String = { if (it == 0) tr(R.string.off) else seconds(it) }
        val cover = listOf(
            MouseMenu(DesktopWords.COVER_CLICK, "cover_tap", g.coverTap, dg.coverTap, PlayerGesture.choices(), info = tr(R.string.d_override_cover_click_info)),
            MouseMenu(DesktopWords.COVER_DOUBLE_CLICK, "cover_double_tap", g.coverDoubleTap, dg.coverDoubleTap, PlayerGesture.choices(double = true)),
            MouseMenu(DesktopWords.COVER_RIGHT_CLICK, "cover_long_press", g.coverLongPress, dg.coverLongPress, PlayerGesture.choices()),
            MouseMenu(DesktopWords.SIDE_SCROLL_LEFT, "cover_swipe_left", g.coverSwipeLeft, dg.coverSwipeLeft, PlayerGesture.choices()),
            MouseMenu(DesktopWords.SIDE_SCROLL_RIGHT, "cover_swipe_right", g.coverSwipeRight, dg.coverSwipeRight, PlayerGesture.choices()),
            MouseMenu(DesktopWords.SCROLL_ON_COVER, "cover_swipe_up", g.coverSwipeUp, dg.coverSwipeUp, PlayerGesture.choices()),
        )
        val bar = listOf(
            MouseMenu(DesktopWords.BAR_SCROLL_LEFT, "mini_swipe_left", g.miniSwipeLeft, dg.miniSwipeLeft, PlayerGesture.choices(mini = true)),
            MouseMenu(DesktopWords.BAR_SCROLL_RIGHT, "mini_swipe_right", g.miniSwipeRight, dg.miniSwipeRight, PlayerGesture.choices(mini = true)),
            MouseMenu(DesktopWords.BAR_SCROLL_UP, "mini_swipe_up", g.miniSwipeUp, dg.miniSwipeUp, PlayerGesture.choices(mini = true)),
            MouseMenu(DesktopWords.BAR_SCROLL_DOWN, "mini_swipe_down", g.miniSwipeDown, dg.miniSwipeDown, PlayerGesture.choices(mini = true)),
        )
        SettingsPageFrame(SettingsPage.KEYS_MOUSE, ctx, keys) {
            Group(tr(R.string.gb_on_the_cover)) {
                cover.forEach { m ->
                    PickListRow(m.title, m.choices, m.now, { it.label }, info = m.info, changed = m.now != m.default) {
                        prefs.setGesture(m.key, it)
                        if (it == PlayerGesture.SEEK_SIDES && s.doubleTapSeekSeconds <= 0) prefs.setDoubleTapSeekSeconds(10)
                    }
                    if (m.key == "cover_double_tap" && g.coverDoubleTap == PlayerGesture.SEEK_SIDES) ChoiceRow(
                        tr(R.string.d_override_double_click_seeks), DOUBLE_CLICK_STEPS, s.doubleTapSeekSeconds.coerceAtLeast(DOUBLE_CLICK_STEPS.first()), seconds,
                        changed = s.doubleTapSeekSeconds != d.doubleTapSeekSeconds,
                    ) { prefs.setDoubleTapSeekSeconds(it) }
                }
                SwitchRow(
                    DesktopWords.WHOLE_PLAYER, s.behavior.gesturesEverywhere, info = tr(R.string.d_override_mouse_actions_work_info),
                    changed = s.behavior.gesturesEverywhere != d.behavior.gesturesEverywhere,
                ) { prefs.setGesturesEverywhere(it) }
            }
            Group(DesktopWords.PLAYER_BAR) {
                bar.forEach { m ->
                    PickListRow(m.title, m.choices, m.now, { it.label }, changed = m.now != m.default) { prefs.setGesture(m.key, it) }
                }
                SliderRow(
                    tr(R.string.hold_previous_next_to_seek), s.holdSeekSeconds.toFloat(), 0f..20f, { holdText(it.roundToInt()) }, steps = 19,
                    info = tr(R.string.d_override_click_still_changes), changed = s.holdSeekSeconds != d.holdSeekSeconds,
                ) { prefs.setHoldSeekSeconds(it.roundToInt()) }
            }
            Group(tr(R.string.d_override_mouse_and_scroll)) {
                SwitchRow(
                    DesktopWords.HOVER_ADD, s.behavior.rowSwipes, info = tr(R.string.d_override_hover_add_info),
                    changed = s.behavior.rowSwipes != d.behavior.rowSwipes,
                ) { prefs.setRowSwipes(it) }
                SwitchRow(
                    DesktopWords.COVER_BESIDE_LYRICS, s.behavior.lyricsCoverPlays, info = tr(R.string.d_override_lyrics_cover_plays_info),
                    changed = s.behavior.lyricsCoverPlays != d.behavior.lyricsCoverPlays,
                ) { prefs.setLyricsCoverPlays(it) }
            }
            Group(tr(R.string.buttons)) {
                OrderRow(
                    DesktopWords.MEDIA_BUTTONS, SessionButton.entries, s.sessionButtons, { it.label },
                    changed = s.sessionButtons != d.sessionButtons,
                ) { prefs.setSessionButtons(it) }
            }
        }
    }
}
