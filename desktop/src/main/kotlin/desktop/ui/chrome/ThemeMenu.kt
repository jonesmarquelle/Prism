package desktop.ui.chrome

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.tr
import desktop.ui.components.accessibleButtonSemantics
import desktop.ui.components.desktopFocusRing
import desktop.ui.theme.DesktopLooks
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlinx.coroutines.launch

/**
 * The title bar's theme menu: the theme mode (the real setting, `theme_mode`), pasting a Look code from the phone, and
 * putting the look back to Prism's own. The full Looks and Appearance pages come with the settings pages.
 */
class ThemeMenuActions(
    val mode: ThemeMode,
    val onMode: (ThemeMode) -> Unit,
    val looks: DesktopLooks,
)

object ThemeMenuStrings {
    val LIGHT get() = tr(R.string.light)
    val DARK get() = tr(R.string.dark)
    val SAME_AS_WINDOWS get() = tr(R.string.d_same_as_windows)
    val PASTE_LOOK get() = tr(R.string.paste_a_look_code)
    val RESET_LOOK get() = tr(R.string.d_reset_look)
    val APPLY get() = tr(R.string.d_apply)
    val CANCEL get() = tr(R.string.cancel)
    val NOT_A_LOOK get() = tr(R.string.that_look_code_couldn_t_be)
    val THEME get() = tr(R.string.d_theme_and_looks)
}

/** The title bar's theme button with its menu; [tint] is the title bar's ink. */
@Composable
internal fun ThemeMenuButton(actions: ThemeMenuActions, isDark: Boolean, tint: Color) {
    var open by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(PrismDesktopTheme.shapes.keycap)
                .desktopFocusRing(PrismDesktopTheme.shapes.keycap)
                .accessibleButtonSemantics(ThemeMenuStrings.THEME)
                .clickable { open = true }
                .testTag("title_theme_toggle"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (isDark) PrismIcons.ThemeSun else PrismIcons.ThemeMoon,
                contentDescription = ThemeMenuStrings.THEME, tint = tint, modifier = Modifier.size(15.dp),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.testTag("theme_menu")) {
            listOf(
                ThemeMode.LIGHT to ThemeMenuStrings.LIGHT,
                ThemeMode.DARK to ThemeMenuStrings.DARK,
                ThemeMode.SYSTEM to ThemeMenuStrings.SAME_AS_WINDOWS,
            ).forEach { (mode, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    trailingIcon = if (actions.mode == mode) ({ Text("✓") }) else null,
                    onClick = { open = false; actions.onMode(mode) },
                    modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}"),
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(ThemeMenuStrings.PASTE_LOOK) },
                onClick = { open = false; pasting = true },
                modifier = Modifier.testTag("theme_paste_look"),
            )
            DropdownMenuItem(
                text = { Text(ThemeMenuStrings.RESET_LOOK) },
                onClick = { open = false; scope.launch { actions.looks.reset() } },
                modifier = Modifier.testTag("theme_reset_look"),
            )
        }
    }
    if (pasting) LookCodeDialog(actions.looks, onDone = { pasting = false })
}

/** Where a Look code is pasted; it closes once the Look is in place, and says so when the code can't be read. */
@Composable
private fun LookCodeDialog(looks: DesktopLooks, onDone: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun apply() {
        if (code.isBlank() || busy) return
        busy = true
        scope.launch {
            val result = runCatching { looks.applyCode(code) }.getOrDefault(DesktopLooks.Result.NotALook)
            busy = false
            if (result is DesktopLooks.Result.Applied) onDone() else failed = true
        }
    }
    AlertDialog(
        onDismissRequest = onDone,
        modifier = Modifier.width(460.dp).testTag("dialog_look_code"),
        title = { Text(ThemeMenuStrings.PASTE_LOOK, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it; failed = false },
                    placeholder = { Text("PRISMLOOK1:…") },
                    singleLine = true,
                    isError = failed,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { apply() }),
                    modifier = Modifier.fillMaxWidth().testTag("dialog_look_code_input"),
                )
                if (failed) Text(
                    ThemeMenuStrings.NOT_A_LOOK,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("dialog_look_code_error"),
                )
            }
        },
        confirmButton = {
            Button(onClick = ::apply, enabled = code.isNotBlank() && !busy, modifier = Modifier.testTag("dialog_look_code_apply")) {
                Text(ThemeMenuStrings.APPLY)
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(ThemeMenuStrings.CANCEL) } },
    )
}
