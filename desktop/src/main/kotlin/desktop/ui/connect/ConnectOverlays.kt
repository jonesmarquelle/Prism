package desktop.ui.connect

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import com.prism.music.R
import com.prism.music.tr
import desktop.connect.DesktopConnect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge

/**
 * Prism Connect's parts that show over any screen (desktop/devices): the pairing code this computer shows while another
 * device pairs with it (with Cancel, which ends that pairing), the code asked for when this computer pairs with
 * another, and a short notice of what casting, moving and Listen Together have to say ("Playing on Pixel", "Sam joined").
 */
@Composable
fun ConnectOverlays(connect: DesktopConnect?) {
    connect ?: return
    val handoff = connect.handoff
    val shown by handoff.shownCode.collectAsState()
    val asking by handoff.askingCodeFor.collectAsState()
    shown?.let { s ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(tr(R.string.pairing_code)) },
            text = { Text(tr(R.string.type_it_on, s.code.take(3), s.code.drop(3), s.from)) },
            confirmButton = {},
            dismissButton = { TextButton({ connect.inBackground { handoff.cancelPairing() } }) { Text(tr(R.string.cancel)) } },
        )
    }
    asking?.let { them ->
        var typed by remember(them) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { handoff.submitCode(null) },
            title = { Text(tr(R.string.pair_with, them)) },
            text = {
                Column {
                    Text(tr(R.string.d_type_the_code_shown))
                    OutlinedTextField(typed, { v -> typed = v.filter { it.isDigit() }.take(6) }, singleLine = true)
                }
            },
            confirmButton = { TextButton({ handoff.submitCode(typed) }, enabled = typed.length == 6) { Text(tr(R.string.pair)) } },
            dismissButton = { TextButton({ handoff.submitCode(null) }) { Text(tr(R.string.cancel)) } },
        )
    }
    Notice(connect)
}

/** The latest thing casting, moving or Listen Together said, for a few seconds at the bottom of the window. */
@Composable
private fun Notice(connect: DesktopConnect) {
    var text by remember { mutableStateOf<String?>(null) }
    var shownAt by remember { mutableStateOf(0L) }
    LaunchedEffect(connect) {
        merge(connect.cast.events, connect.handoff.events, connect.together.events).collect { text = it; shownAt = System.nanoTime() }
    }
    LaunchedEffect(shownAt) {
        if (text == null) return@LaunchedEffect
        delay(NOTICE_MS)
        text = null
    }
    val t = text ?: return
    Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, -120)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.inverseSurface, tonalElevation = 6.dp) {
            Text(t, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        }
    }
}

private const val NOTICE_MS = 5_000L
