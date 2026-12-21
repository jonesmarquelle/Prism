package desktop.video

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.Lyrics
import desktop.ui.lyrics.activeLineIndex
import kotlinx.coroutines.delay

/**
 * The line being sung, over a moving picture (B29 Canvas's "Lyrics" over a full-window canvas; B28 lyrics over a music
 * video): one line, white with a soft shadow, at the bottom. Synced lyrics only; nothing between lines.
 */
@Composable
fun SungLine(lyrics: Lyrics?, positionNow: () -> Long, modifier: Modifier = Modifier, reduceMotion: Boolean = false) {
    val lines = lyrics?.takeIf { it.synced }?.lines ?: return
    val now by rememberUpdatedState(positionNow)
    var at by remember(lyrics) { mutableIntStateOf(-1) }
    LaunchedEffect(lyrics) {
        while (true) { at = activeLineIndex(lines, now()); delay(LINE_CHECK_MS) }
    }
    val text = lines.getOrNull(at)?.takeIf { !it.isGap }?.text.orEmpty()
    Box(modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 28.dp).testTag("sung_line"), contentAlignment = Alignment.BottomCenter) {
        AnimatedContent(text, transitionSpec = { fadeIn(tween(if (reduceMotion) 0 else 220)) togetherWith fadeOut(tween(if (reduceMotion) 0 else 160)) }, label = "sungLine") { t ->
            Text(
                t, color = Color.White, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, shadow = Shadow(Color.Black.copy(alpha = 0.7f), blurRadius = 12f)),
            )
        }
    }
}

/** How often the line is looked for (a line lasts seconds; a tenth of one is soon enough). */
private const val LINE_CHECK_MS = 100L
