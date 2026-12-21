package desktop.ui.extras

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.SongVersions
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.data.extras.SongExtras
import desktop.data.extras.art
import desktop.ui.components.CoverArt
import desktop.ui.theme.PrismDesktopTheme
import com.prism.music.ui.theme.PrismIcons

/** Tags for tests. */
object AboutTags {
    const val PANEL = "about_panel"
    const val VERSION = "about_version"
    const val BEST_PART = "about_best_part"
    const val COVER = "about_cover"
    const val CREDITS = "about_credits"
    const val DETAILS = "about_details"
}

/**
 * The full player's About tab (milestone 4, B12): the song as it shows (its own cover or the one picked, its picked
 * version's name), its plays and dates, its credits, and what the listener can change: the version that plays, their
 * own best part (with where it is now), and its cover. [onExtra] opens a song extra's dialog; [onBestPart] the best
 * part's.
 */
@Composable
fun SongAboutPanel(
    song: Song?, extras: SongExtras?, bestMs: Long?, onExtra: (SongExtra) -> Unit, onBestPart: () -> Unit,
    onColor: Color, mutedColor: Color, modifier: Modifier = Modifier,
) {
    if (song == null) {
        Text(tr(R.string.d_player_no_track), style = MaterialTheme.typography.bodySmall, color = mutedColor, modifier = modifier)
        return
    }
    val shown = SongVersions.shownOf(song)
    CompositionLocalProvider(LocalContentColor provides onColor) {
        Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag(AboutTags.PANEL), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverArt(song.art, song.id, PrismDesktopTheme.shapes.rounded(8.dp), Modifier.size(56.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(shown.title, style = MaterialTheme.typography.titleMedium, color = onColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(shown.artistText, shown.album?.title.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = mutedColor, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (extras == null) return@Column
            val picks by extras.versions.picks.collectAsState()
            val pick = picks[song.id]
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!song.isLocal && !song.isEpisode) {
                    AboutAction(PrismIcons.named("SwapVertical"), tr(R.string.play_a_different_version), pick?.label?.ifBlank { null } ?: tr(R.string.version_original), mutedColor, AboutTags.VERSION) { onExtra(SongExtra.VERSIONS) }
                }
                AboutAction(PrismIcons.named("Flame"), tr(R.string.your_best_part), bestMs?.let(::clock) ?: tr(R.string.pick_a_moment_on_the_bar), mutedColor, AboutTags.BEST_PART, onBestPart)
                AboutAction(PrismIcons.named("Photo"), tr(R.string.change_cover), if (extras.covers.picked(song) != null) tr(R.string.yours) else tr(R.string.its_own_cover), mutedColor, AboutTags.COVER) { onExtra(SongExtra.COVER) }
            }
            HorizontalDivider(color = mutedColor.copy(alpha = 0.25f))
            Text(tr(R.string.song_details), style = MaterialTheme.typography.titleSmall, color = onColor)
            Column(Modifier.testTag(AboutTags.DETAILS), verticalArrangement = Arrangement.spacedBy(10.dp)) { DetailsBody(song, extras) }
            HorizontalDivider(color = mutedColor.copy(alpha = 0.25f))
            Text(tr(R.string.song_credits), style = MaterialTheme.typography.titleSmall, color = onColor)
            Column(Modifier.testTag(AboutTags.CREDITS), verticalArrangement = Arrangement.spacedBy(10.dp)) { CreditsBody(song, extras) }
        }
    }
}

@Composable
private fun AboutAction(icon: ImageVector, title: String, value: String, muted: Color, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A page's "Change cover" (an album's, a playlist's) or "Change picture" (an artist's photo) button beside Play and
 * Shuffle; nothing where this run has no song extras.
 */
@Composable
fun ChangePictureButton(target: CoverTarget, onMessage: (String) -> Unit, modifier: Modifier = Modifier) {
    val extras = desktop.data.extras.LocalSongExtras.current ?: return
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val label = if (target.photo) tr(R.string.change_picture) else tr(R.string.change_cover)
    androidx.compose.foundation.layout.Box(
        modifier.size(38.dp).clip(shapes.pill)
            .border(1.dp, colors.chipBorder, shapes.pill)
            .background(colors.tileSurface)
            .clickable { open = true }.testTag("change_picture"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(PrismIcons.named("Photo"), label, Modifier.size(18.dp), tint = colors.material.onSurface)
    }
    if (open) ChangeCoverDialog(target, extras, onMessage, onDismiss = { open = false })
}
