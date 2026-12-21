package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.prism.music.data.foryou.Mix
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.foryou.ForYouHome
import desktop.ui.components.CoverArt
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

/** A row of Prism's mixes on Home ("Made for you", "New to you", "Deep cuts"): a card each, a click opens it. */
@Composable
fun MixShelf(
    title: String,
    mixes: List<Mix>,
    tagPrefix: String,
    onOpen: (Mix) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mixes.isEmpty()) return
    val colors = PrismDesktopTheme.colors
    Column(modifier = modifier.fillMaxWidth().testTag(tagPrefix)) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            mixes.forEach { mix -> MixCard(mix, onClick = { onOpen(mix) }, modifier = Modifier.testTag("${tagPrefix}_item_${mix.id}")) }
        }
    }
}

/** A mix's card: its first cover with the mix's color along the bottom and its name on it, then who's in it. */
@Composable
fun MixCard(mix: Mix, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    Column(
        modifier = modifier.width(158.dp).clickable(onClick = onClick).padding(bottom = 4.dp),
    ) {
        MixCover(mix, Modifier.size(158.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            text = mix.title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (mix.subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = mix.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MixCover(mix: Mix, modifier: Modifier) {
    val shapes = PrismDesktopTheme.shapes
    Box(modifier.clip(shapes.tile).background(Color(mix.color))) {
        CoverArt(
            thumbnail = mix.covers.firstOrNull(),
            seedKey = mix.id,
            shape = shapes.tile,
            modifier = Modifier.fillMaxSize(),
            contentDescription = mix.title,
        )
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(mix.color).copy(alpha = 0.88f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                text = mix.title,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Home's mix sections: Made for you (when there are mixes), then New to you and Deep cuts when they're on Home. */
@Composable
fun ForYouSections(forYou: ForYouHome, onNavigate: (Route) -> Unit) {
    val mixes by forYou.mixes.collectAsState()
    val discovered by forYou.discovered.collectAsState()
    val open: (Mix) -> Unit = { onNavigate(Route.Mix(it.id, it.title)) }
    MixShelf(tr(R.string.made_for_you), mixes.orEmpty(), "home_made_for_you", open)
    if (forYou.discoverOnHome) {
        discovered[com.prism.music.data.foryou.Discover.NEW]?.let { MixShelf(tr(R.string.section_new_to_you), listOf(it), "home_new_to_you", open) }
        discovered[com.prism.music.data.foryou.Discover.DEEP]?.let { MixShelf(tr(R.string.section_deep_cuts), listOf(it), "home_deep_cuts", open) }
    }
}

/** One of Prism's mixes: its name, who's in it, Play and Shuffle, and the songs. */
@Composable
fun MixScreen(
    mixId: String,
    initialTitle: String,
    forYou: ForYouHome,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
    /** A song clicked (Settings → Playback, "Clicking a song"); null: [onPlaySongs]. */
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    /** The Shuffle button; null: [onPlaySongs] with the songs shuffled. */
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    var loaded by remember(mixId) { mutableStateOf(false) }
    var mix by remember(mixId) { mutableStateOf<Mix?>(null) }
    LaunchedEffect(mixId, forYou) {
        mix = runCatching { forYou.mix(mixId) }.getOrNull()
        loaded = true
    }

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = spacing.xl, vertical = spacing.md).testTag("screen_mix"),
    ) {
        val m = mix
        when {
            !loaded -> ScreenLoadingState(label = tr(R.string.d_loading_named, initialTitle.ifBlank { tr(R.string.d_mix_fallback) }), tag = "mix_loading", modifier = Modifier.weight(1f))
            m == null || m.songs.isEmpty() -> ScreenEmptyState(
                title = tr(R.string.d_mix_gone_title),
                subtitle = tr(R.string.d_mix_gone_subtitle),
                tag = "mix_empty",
                modifier = Modifier.weight(1f),
            )
            else -> Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                val playable = m.songs.filter { !it.unavailable }
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Bottom) {
                    MixCover(m, Modifier.size(188.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tr(R.string.made_for_you).uppercase(), style = MaterialTheme.typography.labelSmall, color = colors.sectionEyebrow)
                        Text(
                            m.title, style = MaterialTheme.typography.displaySmall, color = colors.material.onSurface,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("mix_title"),
                        )
                        if (m.subtitle.isNotBlank()) {
                            Text(m.subtitle, style = MaterialTheme.typography.titleMedium, color = colors.material.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text(
                            com.prism.music.trp(R.plurals.n_songs, m.songs.size),
                            style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryActionButton(tr(R.string.widget_play), PrismIcons.Play, { onPlaySongs(playable, 0) }, "mix_play", enabled = playable.isNotEmpty(), outlined = PrismDesktopTheme.settings.shapes.playOutlined)
                            SecondaryActionButton(tr(R.string.shuffle), PrismIcons.Shuffle, { onShuffleSongs?.invoke(playable) ?: onPlaySongs(playable.shuffled(), 0) }, "mix_shuffle", enabled = playable.isNotEmpty())
                        }
                    }
                }
                Spacer(Modifier.height(spacing.lg))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    m.songs.forEachIndexed { idx, song ->
                        TrackRow(
                            index = idx,
                            song = song,
                            onClick = { playable.indexOfFirst { it.id == song.id }.takeIf { it >= 0 }?.let { (onPlayTapped ?: onPlaySongs)(playable, it) } },
                            onArtistClick = { ref -> ref.id?.takeIf { it.isNotBlank() }?.let { onNavigate(Route.Artist(it, ref.name)) } },
                            modifier = Modifier.testTag("mix_track_${song.id}"),
                        )
                    }
                }
                Spacer(Modifier.height(spacing.lg))
            }
        }
    }
}
