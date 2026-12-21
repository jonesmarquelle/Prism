package desktop.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import com.prism.music.R
import com.prism.music.data.looks.LookLabels
import com.prism.music.data.looks.LookStore
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import com.prism.music.ui.components.PrismSheet
import com.prism.music.ui.components.PrismSlider
import com.prism.music.ui.screens.settings.PickRow
import com.prism.music.ui.screens.settings.RowsSheet
import com.prism.music.ui.screens.settings.SettingsGroup
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.AccentSwatches
import com.prism.music.ui.theme.ColorMath
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.launch

/** What a page needs: the settings as stored ([s]) and their store ([prefs]), the Looks, and the app's actions. */
class PageContext(
    val s: AppSettings,
    val prefs: SettingsRepository,
    val looks: LookStore?,
    val actions: SettingsActions,
) {
    /** How Prism comes (a new install's own defaults where they apply): a page's rows show the changed dot against these. */
    val d: AppSettings = desktop.app.DesktopDefaults.comes(s)
}

/** What Settings asks the rest of the app for: the About page, the sign-in page, a file of the diagnostics log. */
class SettingsActions(
    val openAbout: () -> Unit = {},
    val openSignIn: () -> Unit = {},
    val signedIn: Boolean = false,
    /** Phone/desktop sync (Speakers & TVs → Sync): its controls and the pairing QR; null leaves only the switch. */
    val sync: desktop.signin.SyncPanel? = null,
    val accountName: String? = null,
    /** Copies text to the clipboard (a Look code); tests catch it. */
    val copy: (String) -> Unit = {},
    /** Reads the clipboard's text (Paste a Look code). */
    val paste: () -> String? = { null },
    /** Headphone correction's store (Sound & quality → Equalizer); null hides it. */
    val corrections: desktop.data.HeadphoneCorrections? = null,
    /** Your equalizer presets and a preset per sound device (Sound & quality → Equalizer); null hides them. */
    val eqPresets: com.prism.music.data.prefs.EqPresetStore? = null,
    /** Where the icon style is saved (the phone's `icon_style` prefs, in the looks folder); null hides Text & icons → Pack. */
    val iconPrefs: android.content.Context? = null,
    /** Last.fm and Discord (Accounts & sharing); null hides their rows. */
    val services: desktop.services.DesktopServices? = null,
    /** Backing up and restoring (Backup & about → Backup); null hides the group. */
    val backups: desktop.ui.settings.pages.BackupActions? = null,
    /** Bring your history (Accounts & sharing); null hides it. */
    val imports: desktop.ui.settings.pages.ImportActions? = null,
    /** The community Looks gallery (Settings → Looks → Community); null hides it. */
    val gallery: com.prism.music.data.looks.LookGallery? = null,
    /** Opens a web page in the browser (only on a click); tests catch it. */
    val openLink: (String) -> Unit = { url -> runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) } },
    /** The self-test, the diagnostics log and the crash log (Backup & about → Diagnostics); null leaves only the switch. */
    val diagnostics: desktop.diagnostics.DiagnosticsActions? = null,
    /** The years with plays on this computer, newest first (Customize Home's "Most played in" sections). */
    val playedYears: suspend () -> List<Int> = { emptyList() },
    /** Spotify with the listener's own developer app (Accounts & sharing → Other services); null hides its row. */
    val spotify: desktop.spotify.DesktopSpotify? = null,
    /** Whether this account has uploads (keeps Uploads in Library tiles even after it's unchecked). */
    val hasUploads: Boolean = false,
    // desktop/finish-m9 (B46): Guide and What's new entry points in Backup & about.
    val openGuide: (() -> Unit)? = null,
    val openWhatsNew: (() -> Unit)? = null,
)

/** The group a search result opened its page at: it scrolls into view and is ringed for a moment. */
val LocalSettingsFind = compositionLocalOf<String?> { null }

/** Tags for tests. */
object SettingsScreenTags {
    const val SCREEN = "settings_screen"
    const val ROOT = "settings_root"
    const val SEARCH = "settings_search"
    const val RESULTS = "settings_results"
    const val RESULT = "settings_result"
    const val PAGE = "settings_page"
    const val PAGE_TITLE = "settings_page_title"
    const val RESET = "settings_reset"
    const val RESET_CONFIRM = "settings_reset_confirm"
    fun entry(page: SettingsPage) = "settings_entry_${page.key}"
}

/**
 * One group of a page: the shared kit's [SettingsGroup] (a title above one card of rows), which a search result
 * scrolls into view and rings for a moment when it names this group.
 */
@Composable
fun Group(title: String?, info: String? = null, content: @Composable () -> Unit) {
    val found = LocalSettingsFind.current != null && LocalSettingsFind.current == title
    val bring = remember { BringIntoViewRequester() }
    if (found) LaunchedEffect(title) { kotlinx.coroutines.delay(80); bring.bringIntoView() }
    SettingsGroup(title, Modifier.bringIntoViewRequester(bring), info = info, highlight = found, content = content)
}

/** A line of state inside a group (nothing to list yet, something under way): not a row, it sets nothing. */
@Composable
fun StateLine(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
    )
}

/** "On" / "Off" in Prism's words. */
fun onOff(on: Boolean): String = if (on) tr(R.string.tl_on) else tr(R.string.off)

/** A percentage, as the phone's rows write one. */
fun percent(v: Float): String = "${kotlin.math.round(v * 100).toInt()}%"

/**
 * A page in the window: its title with "Reset this page" beside it, then its groups in one column as wide as reads
 * well, scrolling. Reset this page lists what goes back (the phone's confirm) and puts the page's [keys] back to how
 * Prism comes: the look settings through the phone's own reset (a new install's own defaults included), the rest by
 * clearing them.
 */
@Composable
fun SettingsPageFrame(page: SettingsPage, ctx: PageContext, keys: List<String>, content: @Composable ColumnScope.() -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val stored = ctx.prefs.prefsNow.value
    val changed = remember(stored, keys) { changedKeys(stored, keys) }
    Column(Modifier.fillMaxSize().testTag(SettingsScreenTags.PAGE)) {
        Row(
            Modifier.fillMaxWidth().widthIn(max = 820.dp).padding(start = 32.dp, end = 24.dp, top = 22.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(page.title, Modifier.weight(1f).testTag(SettingsScreenTags.PAGE_TITLE), style = MaterialTheme.typography.headlineSmall)
            if (keys.isNotEmpty()) TextButton(onClick = { confirming = true }, enabled = changed.isNotEmpty(), modifier = Modifier.testTag(SettingsScreenTags.RESET)) {
                Text(tr(R.string.reset_this_page))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            ) {
                Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp), content = content)
            }
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        modifier = Modifier.testTag("settings_reset_dialog"),
        title = { Text(tr(R.string.reset_this_page)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr(R.string.settings_reset_lists))
                changed.forEach { Text("· " + keyTitle(it), style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                confirming = false
                scope.launch { resetKeys(ctx.prefs, keys) }
            }, modifier = Modifier.testTag(SettingsScreenTags.RESET_CONFIRM)) { Text(tr(R.string.reset)) }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(tr(R.string.cancel)) } },
    )
}

/** The page's keys that are stored (set away from how Prism comes, or set to it by hand). */
internal fun changedKeys(stored: Preferences, keys: List<String>): List<String> {
    val names = stored.asMap().keys.map { it.name }.toSet()
    return keys.filter { it in names }
}

/** A stored key's name in words: a Look's label where it has one. */
internal fun keyTitle(key: String): String = LookLabels.title(key)

/** Puts [keys] back to how Prism comes: look settings as the phone's reset does, the rest cleared. */
suspend fun resetKeys(prefs: SettingsRepository, keys: List<String>) {
    val look = keys.filter { it in prefs.lookKinds }
    if (look.isNotEmpty()) prefs.resetLookKeys(look)
    val rest = keys.filter { it !in prefs.lookKinds }.toSet()
    if (rest.isNotEmpty()) prefs.editNow { p -> p.asMap().keys.filter { it.name in rest }.forEach { p.remove(it) } }
}

/**
 * A color, picked in a window's dialog: Prism's swatches, a hue and lightness to slide, and the color as #RRGGBB to
 * type or paste. [reset]: a way back to no color of one's own ("Use the same"), with its label.
 */
@Composable
fun ColorPickDialog(title: String, initial: Int, onDismiss: () -> Unit, reset: Pair<String, () -> Unit>? = null, onPick: (Int) -> Unit) {
    var argb by remember { mutableStateOf(initial or 0xFF000000.toInt()) }
    var hex by remember { mutableStateOf(ColorMath.toHex(argb)) }
    val hsl = remember(argb) { FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(argb, it) } }
    fun set(c: Int) { argb = c or 0xFF000000.toInt(); hex = ColorMath.toHex(argb) }
    PrismSheet(onDismiss) { close ->
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp).testTag("settings_color_dialog"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Color(argb)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)))
                Spacer(Modifier.width(14.dp))
                OutlinedTextField(
                    hex, { t -> hex = t; ColorMath.parseHex(t)?.let { argb = it or 0xFF000000.toInt() } },
                    singleLine = true, label = { Text("#RRGGBB") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onPick(argb); close {} }),
                    modifier = Modifier.weight(1f).testTag("settings_color_hex"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentSwatches.forEach { c ->
                    val on = c.toArgb() == argb
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(c)
                            .border(if (on) 2.5.dp else 1.dp, if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable { set(c.toArgb()) },
                    )
                }
            }
            Text(DesktopWords.HUE, style = MaterialTheme.typography.labelLarge)
            PrismSlider(hsl[0] / 360f, { h -> set(androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(h * 360f, hsl[1].coerceAtLeast(0.35f), hsl[2]))) })
            Text(DesktopWords.LIGHTNESS, style = MaterialTheme.typography.labelLarge)
            PrismSlider(hsl[2], { l -> set(androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(hsl[0], hsl[1], l.coerceIn(0.04f, 0.96f)))) })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (reset != null) TextButton(onClick = { reset.second(); close {} }) { Text(reset.first) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { close {} }) { Text(tr(R.string.cancel)) }
                TextButton(onClick = { onPick(argb); close {} }, modifier = Modifier.testTag("settings_color_done")) { Text(tr(R.string.done)) }
            }
        }
    }
}

/** A [PickRow] for a color: its swatch, and the picker. */
@Composable
fun ColorRow(title: String, argb: Int, changed: Boolean, info: String? = null, value: String = ColorMath.toHex(argb), reset: Pair<String, () -> Unit>? = null, onPick: (Int) -> Unit) {
    var open by remember(title) { mutableStateOf(false) }
    PickRow(title, value, info = info, changed = changed, showValue = value != ColorMath.toHex(argb), thumbnail = { Box(Modifier.fillMaxSize().background(Color(argb))) }) { open = true }
    if (open) ColorPickDialog(title, argb, { open = false }, reset, onPick)
}

/**
 * Which of [all] show, and in what order: a row that says how many, opening a sheet with each one's switch and a way
 * to move it up or down. [onChange] gets the shown ones in order. [fixedOrder]: only shown or hidden, no moving.
 */
@Composable
fun <T> OrderRow(
    title: String,
    all: List<T>,
    shown: List<T>,
    label: (T) -> String,
    changed: Boolean,
    info: String? = null,
    fixedOrder: Boolean = false,
    min: Int = 0,
    onChange: (List<T>) -> Unit,
) {
    var open by remember(title) { mutableStateOf(false) }
    val value = shown.joinToString(" · ") { label(it) }.ifBlank { tr(R.string.none) }
    PickRow(title, value, info = info, changed = changed) { open = true }
    if (open) RowsSheet(title, { open = false }, info) {
        // The shown ones in their order, then the hidden ones.
        val order = shown + all.filter { it !in shown }
        order.forEachIndexed { i, item ->
            val on = item in shown
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    SwitchRow(label(item), on, enabled = !on || shown.size > min) { now ->
                        onChange(if (now) shown + item else shown - item)
                    }
                }
                if (!fixedOrder && on) {
                    val at = shown.indexOf(item)
                    IconButton(onClick = { onChange(shown.toMutableList().apply { add(at - 1, removeAt(at)) }) }, enabled = at > 0) {
                        Icon(PrismIcons.named("ChevronUp"), tr(R.string.move_up), Modifier.size(18.dp))
                    }
                    IconButton(onClick = { onChange(shown.toMutableList().apply { add(at + 1, removeAt(at)) }) }, enabled = at < shown.lastIndex) {
                        Icon(PrismIcons.named("ChevronDown"), tr(R.string.move_down), Modifier.size(18.dp))
                    }
                }
            }
            if (i < order.lastIndex) Spacer(Modifier.height(0.dp))
        }
    }
}

/** A row whose value is text the listener types (a greeting, a tab's name): the text, and a dialog to change it. */
@Composable
fun TextRow(title: String, text: String, placeholder: String, changed: Boolean, info: String? = null, onSave: (String) -> Unit) {
    var open by remember(title) { mutableStateOf(false) }
    PickRow(title, text.ifBlank { placeholder }, info = info, changed = changed) { open = true }
    if (open) {
        var typed by remember { mutableStateOf(text) }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { OutlinedTextField(typed, { typed = it }, singleLine = true, placeholder = { Text(placeholder) }, modifier = Modifier.fillMaxWidth().testTag("settings_text_input")) },
            confirmButton = { TextButton(onClick = { onSave(typed.trim()); open = false }, modifier = Modifier.testTag("settings_text_save")) { Text(tr(R.string.save)) } },
            dismissButton = { TextButton(onClick = { open = false }) { Text(tr(R.string.cancel)) } },
        )
    }
}

/** The kit's sheet of rows, for a desktop page (a re-export so pages read alike). */
@Composable
fun SheetOfRows(title: String, onDismiss: () -> Unit, info: String? = null, content: @Composable ColumnScope.() -> Unit) = RowsSheet(title, onDismiss, info, content)

/** Provides the group a search result opens a page at. */
@Composable
fun FindingGroup(find: String?, content: @Composable () -> Unit) = CompositionLocalProvider(LocalSettingsFind provides find, content = content)

/** The system clipboard, for Look codes (copy and paste). */
object DesktopClipboard {
    fun copy(text: String) {
        runCatching {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
        }
    }

    fun paste(): String? = runCatching {
        java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
    }.getOrNull()
}
