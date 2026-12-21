package com.prism.music.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.screens.ShowOption
import com.prism.music.playback.CAR_ROOT_FOLDERS
import com.prism.music.playback.MediaTree
import com.prism.music.playback.rootFolderIds
import com.prism.music.data.prefs.CarLyricsLines
import com.prism.music.data.prefs.CarLyricsStyle
import com.prism.music.playback.CarLyricsCard
import com.prism.music.tr
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Routes
import com.prism.music.ui.carToMark
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.screens.Needs
import com.prism.music.ui.screens.SettingEntry
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val page = SettingsPageId.CAR

/**
 * Whether the rows that shape the lyric line outside Prism show (Style, Keep the song title, Long lines): with
 * "Lyrics in the car" on, or with "Lyrics in the notification" on (Gestures & buttons), since the one media session
 * feeds both (#392).
 */
internal fun carLyricRowsShow(s: AppSettings): Boolean = s.carLyrics || s.carLyricsOnPhone

/** "Keep the song title" only means something with a lyric card on the cover (as `CarLyrics.tick` reads it). */
internal fun carKeepsTitle(s: AppSettings): Boolean = s.carLyricsKeepTitle && s.carLyricsStyle != CarLyricsStyle.TEXT

/**
 * Whether "Long lines" does anything: not while the song's own title is kept (`carLyricText` then never looks at it:
 * the title is the song's, there is no lyric in it to wrap).
 */
internal fun carLongLinesApply(s: AppSettings): Boolean = !carKeepsTitle(s)

/** A root folder's name in the car ([CAR_ROOT_FOLDERS]), as the car lists it. */
internal fun carFolderLabel(id: String): String = when (id) {
    MediaTree.HOME -> tr(R.string.home)
    MediaTree.MADE_FOR_YOU -> tr(R.string.made_for_you)
    MediaTree.RECENT -> tr(R.string.recents)
    else -> tr(R.string.library)
}

/** The stored list after [id] is ticked or unticked: appended in the order ticked, and the last one can't be unticked. */
internal fun carFoldersAfter(stored: String, id: String, show: Boolean): String {
    val now = rootFolderIds(stored)
    val next = if (show) (now + id).distinct() else now - id
    // Nothing left would be the usual four again, which is not what unticking meant: keep the last one.
    if (next.isEmpty()) return stored
    // All four in the usual order is the usual root: store nothing.
    return if (next == CAR_ROOT_FOLDERS) "" else next.joinToString(",")
}

/** The row's value in a "reset" line: the folders' names, or the usual four's. */
internal fun carFoldersValue(stored: String): String = rootFolderIds(stored).joinToString(" · ") { carFolderLabel(it) }

/** Where "Buttons in the car" leads: the buttons' one home, Gestures & buttons → Notification and car. */
internal val carButtonsRoute: String get() = Routes.settings(SettingsPageId.GESTURES_BUTTONS.key, tr(R.string.notification_and_car))

/**
 * Settings → Car (1.8.4's map, plan §2.3), built with the kit: Android Auto's lyrics (their switch, style, whether the
 * song's title stays, and what a long line does), its home as a grid, and a link to its buttons. This file is the only
 * place for the page: its composable, its lines in Settings' search ([carIndex]), its "Reset this page" keys
 * ([carLookKeys]), its line on the root ([carValue]) and the old group names it answers to ([carOldGroups]).
 *
 * "Lyrics in the notification" ("On this phone too" before 1.8.4) is on Gestures & buttons, its one home. The old
 * page's Connections list is the Settings root now, and Sharing and links is on Accounts & sharing.
 */
@Composable
fun CarPage(bottomPadding: Dp, find: String? = null, showBack: Boolean = true, onSearch: (() -> Unit)? = null) {
    val s = LocalAppSettings.current
    val prefs = LocalContainer.current.settings
    val nav = LocalNavigator.current
    val d = remember { AppSettings() }
    val reset = ListeningResets()
    val onOff: (Boolean) -> String = { ListeningResets.onOff(it) }

    val lyricsChanged = reset.add(tr(R.string.lyrics_in_the_car), s.carLyrics, d.carLyrics, onOff) { prefs.setCarLyrics(it) }
    val styleChanged = reset.add(tr(R.string.car_lyrics_style), s.carLyricsStyle, d.carLyricsStyle, { it.label }) { prefs.setCarLyricsStyle(it) }
    val keepTitleChanged = reset.add(tr(R.string.keep_the_song_title), s.carLyricsKeepTitle, d.carLyricsKeepTitle, onOff) { prefs.setCarLyricsKeepTitle(it) }
    val linesChanged = reset.add(tr(R.string.car_long_lines), s.behavior.carLyricsLines, d.behavior.carLyricsLines, { it.label }) { prefs.setCarLyricsLines(it) }
    val translationChanged = reset.add(tr(R.string.car_translated_line), s.behavior.carTranslation, d.behavior.carTranslation, onOff) { prefs.setCarLyricsTranslation(it) }
    val gridChanged = reset.add(tr(R.string.covers_in_a_grid), s.autoGrid, d.autoGrid, onOff) { prefs.setAutoGrid(it) }
    val foldersChanged = reset.add(tr(R.string.car_folders), s.behavior.carFolders, d.behavior.carFolders, { carFoldersValue(it) }) { prefs.setCarFolders(it) }
    val screenChanged = reset.add(tr(R.string.car_screen_on), s.behavior.carScreenOn, d.behavior.carScreenOn, onOff) { prefs.setCarScreenOn(it) }
    val container = LocalContainer.current
    // Said after a tap that found no Bluetooth output; gone when a car is marked or forgotten, or the page is left.
    var notBluetooth by remember(s.behavior.carDeviceKey) { mutableStateOf(false) }

    SettingsPageScaffold(page.title, bottomPadding, showBack = showBack, onSearch = onSearch, find = find, reset = reset.pageReset()) {
        group(tr(R.string.android_auto)) {
            SwitchRow(tr(R.string.lyrics_in_the_car), s.carLyrics, info = tr(R.string.in_place_of_the_song_title), changed = lyricsChanged) { prefs.setCarLyrics(it) }
            // These three shape the notification's lyrics too, so they also show with only that switch on.
            if (carLyricRowsShow(s)) {
                PickCardsRow(
                    tr(R.string.car_lyrics_style), CarLyricsStyle.entries, s.carLyricsStyle, { it.label },
                    info = tr(R.string.car_style_info), changed = styleChanged, exampleScale = 1f,
                    onPick = { prefs.setCarLyricsStyle(it) },
                ) { CarLyricsExample(it) }
                // With "Title only" there'd be nothing left to show.
                if (s.carLyricsStyle != CarLyricsStyle.TEXT) SwitchRow(
                    tr(R.string.keep_the_song_title), s.carLyricsKeepTitle, info = tr(R.string.the_car_s_small_media_card), changed = keepTitleChanged,
                ) { prefs.setCarLyricsKeepTitle(it) }
                // PR #400 (1.8.4). Greyed while the song's own title is kept: there is no lyric in the title to wrap.
                ChoiceRow(
                    tr(R.string.car_long_lines), CarLyricsLines.entries, s.behavior.carLyricsLines, { it.label },
                    info = tr(R.string.car_long_lines_info), changed = linesChanged, enabled = carLongLinesApply(s),
                ) { prefs.setCarLyricsLines(it) }
                // L3 (1.8.9.5, #700): shown only while lyric translation is on.
                if (s.lyrics.translate) SwitchRow(
                    tr(R.string.car_translated_line), s.behavior.carTranslation,
                    info = tr(R.string.car_translated_line_info), changed = translationChanged,
                ) { prefs.setCarLyricsTranslation(it) }
            }
            SwitchRow(tr(R.string.covers_in_a_grid), s.autoGrid, info = tr(R.string.the_car_shows_home_s_sections), changed = gridChanged) { prefs.setAutoGrid(it) }
            // I262 (#791): which folders the car's home lists, in the order they are ticked. Nothing stored is the usual four.
            val shownFolders = rootFolderIds(s.behavior.carFolders)
            ShowChipsRow(
                tr(R.string.car_folders),
                CAR_ROOT_FOLDERS.map { id ->
                    ShowOption(carFolderLabel(id), id in shownFolders) { show -> prefs.setCarFolders(carFoldersAfter(s.behavior.carFolders, id, show)) }
                },
                info = tr(R.string.car_folders_info), changed = foldersChanged,
            )
            // 1.8.7.5: the value is the buttons themselves (as on Gestures & buttons); the sentence moved behind the ⓘ.
            LinkRow(
                tr(R.string.buttons_in_the_car), value = carButtonsValue(s.sessionButtons.map { it.label }),
                info = tr(R.string.beside_play_in_the_order_the),
            ) { nav.go(carButtonsRoute) }
        }
        // #616 (1.8.8.5): a car without Android Auto, known by the Bluetooth device the listener marks (no permission).
        group(tr(R.string.car_bluetooth_group)) {
            SwitchRow(tr(R.string.car_screen_on), s.behavior.carScreenOn, info = tr(R.string.car_screen_on_info), changed = screenChanged) {
                prefs.setCarScreenOn(it)
            }
            if (s.behavior.carScreenOn) {
                LinkRow(tr(R.string.car_mark), value = carMarkValue(s, notBluetooth), action = true) {
                    val eq = container.headphoneEq
                    eq.refreshOutput()
                    val mark = carToMark(eq.output.value)
                    notBluetooth = mark == null
                    if (mark != null) prefs.setCarDevice(mark.first, mark.second)
                }
                if (s.behavior.carDeviceKey.isNotBlank()) LinkRow(tr(R.string.car_forget), action = true) {
                    notBluetooth = false
                    prefs.setCarDevice("", "")
                }
            }
        }
    }
}

/** "Use the device playing now as my car"'s line: the car marked, or none yet, or why a tap marked nothing. */
internal fun carMarkValue(s: AppSettings, notBluetooth: Boolean): String = when {
    notBluetooth -> tr(R.string.car_mark_not_bluetooth)
    s.behavior.carDeviceKey.isNotBlank() -> tr(R.string.car_marked, s.behavior.carDeviceName)
    else -> tr(R.string.car_mark_none)
}

/**
 * A style's card in the Style sheet: what the car shows right now in that style (or would), drawn by the same code
 * that draws it for the car, over what the style does in words. Without a song, or without synced lyrics for it, the
 * cover as the car shows it then.
 *
 * The lyric card is only drawn again when the line (or, in Karaoke, the word) changes.
 */
@Composable
private fun CarLyricsExample(style: CarLyricsStyle) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val song by c.player.currentSong.collectAsState()
    var lyrics by remember { mutableStateOf<Lyrics?>(null) }
    var bg by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var card by remember(style) { mutableStateOf<ImageBitmap?>(null) }
    var line by remember(style) { mutableStateOf<String?>(null) }
    LaunchedEffect(song?.id) {
        lyrics = null; card = null; line = null
        val now = song ?: return@LaunchedEffect
        lyrics = runCatching { c.lyrics.auto(now) }.getOrNull()?.takeIf { it.synced }
        bg = runCatching { CarLyricsCard.background(context, now.thumbnail) }.getOrNull()
    }
    LaunchedEffect(lyrics, style, bg) {
        val l = lyrics ?: return@LaunchedEffect
        var drawn: Pair<Int, Int>? = null
        while (true) {
            val pos = c.player.lyricPosition
            var idx = CarLyricsCard.lineAt(l.lines, pos)
            // Before the first line, or in a gap: the line to come.
            if (idx < 0 || l.lines[idx].isGap) idx = l.lines.indexOfFirst { !it.isGap && it.text.isNotBlank() && it.timeMs >= pos }.takeIf { it >= 0 } ?: idx
            val ln = l.lines.getOrNull(idx)
            if (ln != null && !ln.isGap) {
                val sung = if (style == CarLyricsStyle.KARAOKE && ln.isWordSynced) ln.words.count { it.startMs <= pos } else -1
                if (drawn != idx to sung) {
                    drawn = idx to sung
                    line = ln.text
                    card = if (style == CarLyricsStyle.TEXT) null else withContext(Dispatchers.Default) { CarLyricsCard.render(bg, l.lines, idx, sung).asImageBitmap() }
                }
            }
            delay(300)
        }
    }
    Column {
        val shape = LocalUi.current.shape(12.dp)
        val img = card
        if (img != null) Image(img, tr(R.string.lyric_card), Modifier.fillMaxWidth().aspectRatio(1f).clip(shape))
        else Artwork(song?.thumbnail, Modifier.fillMaxWidth().aspectRatio(1f), shape, size = 300)
        Spacer(Modifier.height(6.dp))
        // The title as the car reads it in this style.
        (line ?: song?.title)?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        Text(style.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The root's line for Car: lyrics in the car and their style when on, else just "Android Auto". */
fun carValue(s: AppSettings, dark: Boolean): String =
    if (s.carLyrics) tr(R.string.lyrics_in_the_car) + " · " + s.carLyricsStyle.label
    // With its own folders (I262) and no lyrics, the line says which: the root's line is true to what is set.
    else if (s.behavior.carFolders.isNotBlank()) tr(R.string.android_auto) + " · " + carFoldersValue(s.behavior.carFolders)
    else tr(R.string.android_auto)

/** The look settings "Reset this page" puts back: none (the car isn't part of a look; the page resets its rows itself). */
val carLookKeys: List<String> = emptyList()

/** Old group titles → this page's groups: none to translate ("Android Auto" is still called that). */
val carOldGroups: Map<String, String> = emptyMap()

/** Style, Keep the song title and Long lines only show with lyrics on in the car or in the notification. */
private val lyricsSomewhere by lazy { Needs(tr(R.string.car_needs_lyrics)) { carLyricRowsShow(it) } }
private val carTranslationNeeded by lazy { Needs(tr(R.string.car_needs_translation)) { carLyricRowsShow(it) && it.lyrics.translate } }

/** #616: marking the car shows with the switch on; forgetting it, once a car is marked too. */
private val carScreenOnNeeded by lazy { Needs(tr(R.string.car_needs_screen_on)) { it.behavior.carScreenOn } }
private val carMarkedNeeded by lazy { Needs(tr(R.string.car_needs_marked)) { it.behavior.carScreenOn && it.behavior.carDeviceKey.isNotBlank() } }

/** The page's lines in Settings' search (each names the group it is drawn in). */
/**
 * 1.8.8.5 words: "Buttons in the car"'s value in one line on a small phone: two buttons named, then how many more
 * ("Like, Start radio and 1 more"; three in a row wrapped). Two or fewer are named as before.
 */
internal fun carButtonsValue(labels: List<String>): String =
    if (labels.size <= 2) labels.joinToString(" · ")
    else com.prism.music.trp(R.plurals.buttons_and_n_more, labels.size - 2, labels.take(2).joinToString(", "), labels.size - 2)

val carIndex: List<SettingEntry> by lazy {
    val auto = tr(R.string.android_auto)
    listOf(
        SettingEntry(page, auto, tr(R.string.lyrics_in_the_car), tr(R.string.android_auto_2)),
        SettingEntry(page, auto, tr(R.string.car_lyrics_style), tr(R.string.android_auto_car), needs = lyricsSomewhere),
        // "Lyrics on the cover only" was the switch's second line.
        SettingEntry(page, auto, tr(R.string.keep_the_song_title), tr(R.string.android_auto_car) + " " + tr(R.string.lyrics_on_the_cover_only), needs = lyricsSomewhere),
        SettingEntry(page, auto, tr(R.string.car_long_lines), tr(R.string.car_long_lines_keywords), needs = lyricsSomewhere),
        SettingEntry(page, auto, tr(R.string.car_translated_line), tr(R.string.car_translated_line_keywords), needs = carTranslationNeeded),
        SettingEntry(page, auto, tr(R.string.covers_in_a_grid), tr(R.string.android_auto_car_home_tiles_grid)),
        SettingEntry(page, auto, tr(R.string.car_folders), tr(R.string.car_folders_keywords)),
        SettingEntry(page, auto, tr(R.string.buttons_in_the_car), tr(R.string.android_auto_car_buttons_shuffle_like)),
        // #616: the Bluetooth car's group.
        SettingEntry(page, tr(R.string.car_bluetooth_group), tr(R.string.car_screen_on), tr(R.string.car_screen_on_keywords)),
        SettingEntry(page, tr(R.string.car_bluetooth_group), tr(R.string.car_mark), tr(R.string.car_mark_keywords), needs = carScreenOnNeeded),
        SettingEntry(page, tr(R.string.car_bluetooth_group), tr(R.string.car_forget), tr(R.string.car_forget_keywords), needs = carMarkedNeeded),
    )
}
