package desktop.replay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.music.R
import com.prism.music.tr
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.delay

/** Tags of the share menu. */
object ShareTags {
    const val SAVE = "replay_share_save"
    const val COPY = "replay_share_copy"
    const val DONE = "replay_share_done"
}

/**
 * A share card (the phone's recorded section cards and story cards): [brand] across the top, [title] and [subtitle],
 * [content] in the middle, "Made with Prism Replay" at the foot, on Replay's [gradient]. Drawn alone (off screen, no
 * theme of the window's), so its colors are its own.
 */
@Composable
fun ShareCard(gradient: List<Color>, brand: String, title: String, subtitle: String, footer: String = tr(R.string.made_with_prism_replay), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        Column(
            Modifier.fillMaxSize().background(Brush.linearGradient(gradient)).padding(36.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(brand, color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            Text(title, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black, lineHeight = 38.sp)
            if (subtitle.isNotBlank()) Text(subtitle, color = Color.White.copy(alpha = 0.85f), fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { content() }
            Text(footer, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
        }
    }
}

/**
 * The share button beside a section or on a story's last slide: "Save as a picture…" (Windows' save dialog) or "Copy
 * the picture". [card] is drawn into the picture when one is picked.
 */
@Composable
fun ShareButton(tag: String, title: String, tint: Color = PrismDesktopTheme.colors.material.onSurface, card: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(done) { if (done != null) { delay(3_000); done = null } }
    Box(Modifier.wrapContentSize()) {
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
            done?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = tint, modifier = Modifier.testTag(ShareTags.DONE)) }
            IconButton(onClick = { open = true }, modifier = Modifier.testTag(tag)) {
                Icon(com.prism.music.ui.theme.PrismIcons.Share, tr(R.string.share), tint = tint)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(tr(R.string.d_share_save)) }, modifier = Modifier.testTag(ShareTags.SAVE), onClick = {
                open = false
                done = runCatching { SharePicture.saveAs(SharePicture.render(content = card), title)?.let { tr(R.string.d_share_saved, it.name) } }
                    .getOrElse { tr(R.string.d_share_failed) }
            })
            DropdownMenuItem(text = { Text(tr(R.string.d_share_copy)) }, modifier = Modifier.testTag(ShareTags.COPY), onClick = {
                open = false
                done = runCatching { SharePicture.copy(SharePicture.render(content = card)); tr(R.string.d_share_copied) }.getOrElse { tr(R.string.d_share_failed) }
            })
        }
    }
}
