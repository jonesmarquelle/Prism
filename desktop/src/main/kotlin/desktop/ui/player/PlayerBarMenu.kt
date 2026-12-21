package desktop.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import desktop.player.PlayerState
import desktop.ui.components.accessibleButtonSemantics
import desktop.ui.components.desktopFocusRing
import desktop.ui.theme.PrismDesktopTheme

/** Tags for tests. */
object PlayerBarMenuTags {
    const val BUTTON = "player_bar_menu"
    const val MENU = "player_bar_menu_list"
    const val SLEEP = "player_bar_menu_sleep"
}

/**
 * The player bar's ⋯ (the phone's mini player's long press, for a window): the sleep timer, with the time left beside
 * its name while one runs. While a timer is set the time left also shows on the bar itself ([SleepBadge]), and a click
 * on it opens the timer to change or turn it off.
 */
@Composable
fun PlayerBarMenu(state: PlayerState, sleep: SleepTimerActions, tint: Color) {
    var open by remember { mutableStateOf(false) }
    var sleepOpen by remember { mutableStateOf(false) }
    if (sleepOpen) SleepTimerDialog(state, sleep) { sleepOpen = false }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (SleepTimer.isSet(state)) {
            SleepBadge(state, { sleepOpen = true }, ink = tint)
            Spacer(Modifier.width(8.dp))
        }
        Box {
            val moreDesc = tr(R.string.more_options)
            Box(
                Modifier.size(30.dp).clip(PrismDesktopTheme.shapes.pill)
                    .desktopFocusRing(PrismDesktopTheme.shapes.pill)
                    .accessibleButtonSemantics(moreDesc)
                    .clickable { open = true }.testTag(PlayerBarMenuTags.BUTTON),
                contentAlignment = Alignment.Center,
            ) {
                Icon(PrismIcons.named("More"), moreDesc, tint = tint, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(open, { open = false }, modifier = Modifier.testTag(PlayerBarMenuTags.MENU)) {
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr(R.string.sleep_timer))
                            SleepTimer.shortLabel(state, System.currentTimeMillis())?.let {
                                Spacer(Modifier.width(10.dp))
                                Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    },
                    leadingIcon = { Icon(PrismIcons.named("Moon"), null, Modifier.size(18.dp)) },
                    onClick = { open = false; sleepOpen = true },
                    modifier = Modifier.testTag(PlayerBarMenuTags.SLEEP),
                )
            }
        }
    }
}
