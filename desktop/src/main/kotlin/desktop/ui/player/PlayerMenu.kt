package desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.MenuLayout
import com.prism.music.data.prefs.menuFolds
import com.prism.music.data.prefs.menuFromPlayer
import com.prism.music.data.prefs.menuLayout
import com.prism.music.tr
import desktop.ui.settings.pages.menuLabel

/** The ⋯ menu's actions the desktop can do now, for the song playing (each with what it does). */
class PlayerMenuActions(val run: Map<MenuAction, () -> Unit>)

/**
 * The player's ⋯ menu laid out as Settings → Player → Edit this menu sets it (the phone's menuLayout): the quick tiles
 * first, then each group's actions, the hidden ones folded under More. Only actions the desktop has; the ones from the
 * player (Up next, previous / next…) only while their part of the player is hidden.
 */
fun playerMenuLayout(s: AppSettings, can: Set<MenuAction>): MenuLayout {
    val fromPlayer = s.menuFromPlayer().toSet()
    val available = can.filter { !it.fromPlayer || it in fromPlayer }
    return s.view.parts.menuLayout(available, s.menuFolds())
}

/** The ⋯ menu itself, as a window's drop-down. */
@Composable
fun PlayerMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    s: AppSettings,
    actions: PlayerMenuActions,
    onAmbient: (() -> Unit)? = null,
) {
    val layout = playerMenuLayout(s, actions.run.keys)
    var more by remember(expanded) { mutableStateOf(false) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag("player_menu")) {
        fun go(a: MenuAction) { onDismiss(); actions.run[a]?.invoke() }
        if (layout.tiles.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                layout.tiles.forEach { a ->
                    Text(
                        menuLabel(a), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(84.dp).clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).clickable { go(a) }
                            .padding(horizontal = 6.dp, vertical = 10.dp).testTag("player_menu_tile_${a.name.lowercase()}"),
                    )
                }
            }
        }
        layout.groups.forEachIndexed { i, (_, list) ->
            if (i > 0 || layout.tiles.isNotEmpty()) HorizontalDivider()
            list.forEach { a ->
                DropdownMenuItem(text = { Text(menuLabel(a)) }, onClick = { go(a) }, modifier = Modifier.testTag("player_menu_${a.name.lowercase()}"))
            }
        }
        if (onAmbient != null) {
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(tr(R.string.tv_ambient_screen)) },
                onClick = { onDismiss(); onAmbient() },
                modifier = Modifier.testTag("player_menu_ambient"),
            )
        }
        if (layout.more.isNotEmpty()) {
            HorizontalDivider()
            if (!more) DropdownMenuItem(text = { Text(tr(R.string.more)) }, onClick = { more = true }, modifier = Modifier.testTag("player_menu_more"))
            else Column {
                layout.more.forEach { a ->
                    DropdownMenuItem(text = { Text(menuLabel(a)) }, onClick = { go(a) }, modifier = Modifier.testTag("player_menu_${a.name.lowercase()}"))
                }
            }
        }
    }
}
