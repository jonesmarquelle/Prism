package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.Related
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.ui.components.CoverArt
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CancellationException

/** What the Related tab shows for the song playing. */
internal sealed interface RelatedState {
    data object Loading : RelatedState
    data class Shown(val related: Related) : RelatedState
    data object Nothing : RelatedState
}

/**
 * The full player's Related tab: YouTube Music's own "Related" for the song playing (songs like it, then artists like
 * its artist), asked once per song. A song clicked plays the list from there; an artist opens their page.
 */
@Composable
internal fun RelatedPanel(
    song: Song?,
    load: suspend (Song) -> Related,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onOpenArtist: (ArtistItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    var state by remember(song?.id) { mutableStateOf<RelatedState>(RelatedState.Loading) }
    LaunchedEffect(song?.id) {
        if (song == null) { state = RelatedState.Nothing; return@LaunchedEffect }
        state = try {
            val r = load(song)
            val songs = r.songs.filter { it.id != song.id }
            if (songs.isEmpty() && r.artists.isEmpty()) RelatedState.Nothing else RelatedState.Shown(Related(songs, r.artists))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            RelatedState.Nothing
        }
    }
    when (val s = state) {
        RelatedState.Loading, RelatedState.Nothing -> Box(modifier.fillMaxSize().testTag("related_${if (s == RelatedState.Loading) "loading" else "none"}"), contentAlignment = Alignment.Center) {
            Text(
                text = tr(if (s == RelatedState.Loading) R.string.loading else R.string.d_player_related_none),
                style = MaterialTheme.typography.bodySmall,
                color = colors.fullPlayerMuted,
            )
        }
        is RelatedState.Shown -> LazyColumn(modifier.fillMaxSize().testTag("related_list"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val songs = s.related.songs
            if (songs.isNotEmpty()) item { Heading(tr(R.string.songs)) }
            itemsIndexed(songs, key = { i, it -> "s_${it.id}_$i" }) { i, it ->
                RelatedRow(it.thumbnail, it.id, it.title, it.artistText, round = false, tag = "related_song_$i") { onPlaySongs(songs, i) }
            }
            if (s.related.artists.isNotEmpty()) item { Heading(tr(R.string.similar_artists)) }
            itemsIndexed(s.related.artists, key = { i, it -> "a_${it.id}_$i" }) { i, it ->
                RelatedRow(it.thumbnail, it.id, it.title, it.subtitle, round = true, tag = "related_artist_$i") { onOpenArtist(it) }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = PrismDesktopTheme.colors.fullPlayerMuted,
        modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun RelatedRow(thumbnail: String?, seed: String, title: String, subtitle: String, round: Boolean, tag: String, onClick: () -> Unit) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        modifier = Modifier.fillMaxWidth().clip(shapes.smallArt).background(Color.Transparent).clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CoverArt(thumbnail = thumbnail, seedKey = seed, shape = if (round) CircleShape else shapes.rounded(8.dp), modifier = Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.fullPlayerOnBg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.fullPlayerMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
