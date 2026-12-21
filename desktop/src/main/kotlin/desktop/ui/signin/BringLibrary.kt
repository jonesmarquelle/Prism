package desktop.ui.signin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import desktop.data.backup.BringLibraryStrings
import desktop.data.backup.BringState
import desktop.data.backup.LibraryImporter
import desktop.ui.theme.PrismDesktopTheme
import java.io.File

/**
 * "Bring your library from your phone": a phone backup's plays, likes and Prism playlists into this computer's
 * database. [importer] null (no database this run) says why there's nowhere to bring it.
 */
@Composable
fun BringLibraryCard(importer: LibraryImporter?, pick: () -> File?, modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    Column(
        modifier.fillMaxWidth().clip(PrismDesktopTheme.shapes.card).background(colors.tileSurface).padding(22.dp)
            .testTag("bring_library"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(BringLibraryStrings.TITLE, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
        Text(BringLibraryStrings.HOW, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant)
        if (importer == null) {
            Note(BringLibraryStrings.NO_DATABASE)
            return@Column
        }
        val state by importer.state.collectAsState()
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = state != BringState.Working,
                onClick = { pick()?.let { importer.start(it) } },
                modifier = Modifier.testTag("bring_library_choose"),
            ) { Text(BringLibraryStrings.CHOOSE) }
            if (state == BringState.Working) Note(BringLibraryStrings.WORKING)
        }
        when (val s = state) {
            is BringState.Done -> {
                Note(BringLibraryStrings.done(s.songs, s.plays))
                Note(BringLibraryStrings.KEPT.format(s.keptCopy.parentFile?.path ?: s.keptCopy.path))
            }
            BringState.NoLibrary -> Note(BringLibraryStrings.NO_LIBRARY)
            is BringState.Failed -> Note(s.reason)
            is BringState.AskReplace -> AlertDialog(
                onDismissRequest = { importer.answerReplace(false) },
                title = { Text(BringLibraryStrings.ASK_TITLE) },
                text = { Text(BringLibraryStrings.ASK_TEXT) },
                confirmButton = {
                    Button(onClick = { importer.answerReplace(true) }, modifier = Modifier.testTag("bring_library_replace")) {
                        Text(BringLibraryStrings.REPLACE)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { importer.answerReplace(false) }, modifier = Modifier.testTag("bring_library_cancel")) {
                        Text(BringLibraryStrings.CANCEL)
                    }
                },
            )
            BringState.Idle, BringState.Working -> Unit
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = PrismDesktopTheme.colors.material.onSurfaceVariant,
        modifier = Modifier.testTag("bring_library_message"),
    )
}

/** A line across the top of the window: the library couldn't be opened this run (from a newer Prism, or unreadable). */
@Composable
fun StartupNotice(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    Row(
        modifier.fillMaxWidth().background(colors.material.errorContainer).padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("startup_notice"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.material.onErrorContainer, modifier = Modifier.weight(1f))
        TextButton(onClick = onDismiss, modifier = Modifier.testTag("startup_notice_dismiss")) {
            Text(BringLibraryStrings.DISMISS, color = colors.material.onErrorContainer)
        }
    }
}
