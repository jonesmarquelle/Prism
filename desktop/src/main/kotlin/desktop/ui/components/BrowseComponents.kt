package desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.MoodItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.PodcastItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.model.formatDuration
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme

@Composable
fun ScreenLoadingState(
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    Box(
        modifier = modifier.fillMaxSize().testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(color = colors.material.primary)
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.material.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun ScreenErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
    tag: String,
    retryTag: String,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    Box(
        modifier = modifier.fillMaxSize().testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.material.onSurface,
            )
            if (message.isNotBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.material.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(4.dp))
            Button(onClick = onRetry, modifier = Modifier.testTag(retryTag)) {
                Text(com.prism.music.tr(com.prism.music.R.string.d_retry))
            }
        }
    }
}

@Composable
fun ScreenEmptyState(
    title: String,
    subtitle: String = "",
    tag: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionTag: String = "",
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    Box(
        modifier = modifier.fillMaxSize().testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.material.onSurface,
                textAlign = TextAlign.Center,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onAction,
                    modifier = if (actionTag.isNotEmpty()) Modifier.testTag(actionTag) else Modifier,
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

/** Whether a Play button is drawn as its outline only (Settings → Text & icons → Play button), for tests. */
val PlayOutlinedKey = androidx.compose.ui.semantics.SemanticsPropertyKey<Boolean>("PlayOutlined")
private var androidx.compose.ui.semantics.SemanticsPropertyReceiver.playOutlined by PlayOutlinedKey

/**
 * The page's Play button, in the theme's button shape (Text & icons → Button shape, the phone's `LocalUi.button`):
 * filled in the accent, or with [outlined] (Text & icons → "Play on album and playlist pages": Outlined, the phone's
 * `playOutlined`) only its outline in the text color.
 */
@Composable
fun PrimaryActionButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    tag: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val ink = if (outlined) colors.material.onSurface else colors.playButtonIcon
    Row(
        modifier = modifier
            .clip(shapes.button)
            .then(
                if (outlined) Modifier.border(1.5.dp, colors.material.onSurface, shapes.button)
                else Modifier.background(if (enabled) colors.playButtonBg else colors.playButtonBg.copy(alpha = 0.35f)),
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (outlined && !enabled) Modifier.alpha(0.45f) else Modifier)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .semantics { playOutlined = outlined }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = ink,
        )
    }
}

@Composable
fun SecondaryActionButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    tag: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        modifier = modifier
            .clip(shapes.button)
            .border(1.dp, colors.chipBorder, shapes.button)
            .background(colors.tileSurface)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.material.onSurface, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = colors.material.onSurface,
        )
    }
}

@Composable
fun FilterPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Box(
        modifier = modifier
            .clip(shapes.pill)
            .then(
                if (active) Modifier.background(colors.chipActiveBg)
                else Modifier.border(1.dp, colors.chipBorder, shapes.pill)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) colors.chipActiveText else colors.navText,
        )
    }
}

/** Opens a [BrowseItem]: plays a song with its row as the queue, or navigates to an album/artist/playlist/mood page. */
fun openBrowseItem(
    item: BrowseItem,
    rowSongs: List<Song>,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
) {
    when (item) {
        is SongItem -> {
            if (item.song.unavailable) return
            val playable = rowSongs.filter { !it.unavailable }
            val idx = playable.indexOfFirst { it.id == item.song.id }
            if (idx >= 0) {
                onPlaySongs(playable, idx)
            } else {
                onPlaySongs(listOf(item.song), 0)
            }
        }
        is AlbumItem -> onNavigate(Route.Album(item.id, item.title))
        is ArtistItem -> onNavigate(Route.Artist(item.id, item.title))
        // One of Prism's own isn't on YouTube: it opens on the page that reads it from this computer.
        is PlaylistItem -> onNavigate(if (com.prism.music.data.PrismLibrary.isPrismList(item.id)) Route.SmartPlaylist(item.id, item.title) else Route.PlaylistPage(item.id, item.title))
        is MoodItem -> onNavigate(Route.Mood(item.id, item.params, item.title))
        is PodcastItem -> onNavigate(Route.Podcast(item.id, item.title))
    }
}

/** Renders a YouTube Music [Shelf] as a heading plus a horizontal row of cards or mood tiles. */
@Composable
fun ShelfSection(
    shelf: Shelf,
    tagPrefix: String,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (shelf.items.isEmpty()) return
    val colors = PrismDesktopTheme.colors
    val rowSongs = remember(shelf.items) {
        shelf.items.filterIsInstance<SongItem>().map { it.song }
    }
    val allMoods = remember(shelf.items) { shelf.items.all { it is MoodItem } }

    Column(modifier = modifier.fillMaxWidth().testTag(tagPrefix)) {
        val strapline = shelf.strapline
        if (!strapline.isNullOrBlank()) {
            Text(
                text = strapline.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = colors.sectionEyebrow,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
        }
        if (shelf.title.isNotBlank()) {
            Text(
                text = shelf.title,
                style = MaterialTheme.typography.headlineSmall,
                color = colors.material.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(if (allMoods) 10.dp else 16.dp),
        ) {
            shelf.items.forEachIndexed { idx, item ->
                val itemTag = "${tagPrefix}_item_${item.id}"
                if (item is MoodItem) {
                    MoodTile(
                        mood = item,
                        onClick = { onNavigate(Route.Mood(item.id, item.params, item.title)) },
                        modifier = Modifier.testTag(itemTag),
                    )
                } else {
                    BrowseCard(
                        item = item,
                        onClick = { openBrowseItem(item, rowSongs, onPlaySongs, onNavigate) },
                        modifier = Modifier.testTag(itemTag),
                    )
                }
            }
        }
    }
}

@Composable
fun BrowseCard(
    item: BrowseItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val isArtist = item is ArtistItem
    val artShape = if (isArtist) shapes.pill else shapes.tile

    Column(
        modifier = modifier
            .width(158.dp)
            .clickable(onClick = onClick)
            .padding(bottom = 4.dp),
        horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        CoverArt(
            thumbnail = desktop.data.extras.OwnCovers.itemArt(item),
            seedKey = item.id.ifBlank { item.title },
            shape = artShape,
            modifier = Modifier.size(158.dp),
            contentDescription = item.title,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth(),
        )
        if (item.subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun MoodTile(
    mood: MoodItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val stripeColor = remember(mood.color) {
        val raw = mood.color
        if (raw != 0L) Color((raw or 0xFF000000L).toInt()) else colors.material.primary
    }

    Row(
        modifier = modifier
            .width(168.dp)
            .height(50.dp)
            .clip(shapes.rounded(12.dp))
            .background(colors.tileSurface)
            .border(1.dp, colors.sidebarBorder, shapes.rounded(12.dp))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(50.dp)
                .background(stripeColor),
        )
        Text(
            text = mood.title,
            style = MaterialTheme.typography.titleSmall,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
fun TrackRow(
    index: Int,
    song: Song,
    showIndex: Boolean = true,
    showCover: Boolean = true,
    onClick: () -> Unit,
    onArtistClick: ((ArtistRef) -> Unit)? = null,
    songActions: SongActions = SongActions.None,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** desktop/sound (B21): "Transition to the next song" in its ⋯ menu; null hides it. */
    onTransition: (() -> Unit)? = null,
    /** Its place in the list, for "Rows in lists" (lined, or every other one shaded); null draws it on its own, as a card. */
    listPosition: Int? = index,
    /**
     * The page's picture color while this row's song plays (Theme & colors → "Playing song in the page's color", the
     * phone's LocalPageColor): its title takes it. Null draws the row as it is.
     */
    playingMark: Color? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    var menuExpanded by remember(song.id) { mutableStateOf(false) }
    val look = rowLook(PrismDesktopTheme.settings.view.listRows, listPosition)
    val ink = colors.material.onSurface

    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { rowLookKey = look }
            .then(
                if (look == RowLook.LINE) Modifier.drawBehind {
                    val stroke = maxOf(1f, 0.6.dp.toPx())
                    val y = size.height - stroke / 2f
                    drawLine(ink.copy(alpha = 0.14f), Offset(0f, y), Offset(size.width, y), stroke)
                } else Modifier,
            )
            .clip(shapes.rounded(if (look == RowLook.LINE) 0.dp else 12.dp))
            .background(if (look == RowLook.CARD) colors.tileSurface else if (look == RowLook.STRIPE) ink.copy(alpha = 0.06f) else Color.Transparent)
            .then(if (!song.unavailable) Modifier.clickable(onClick = onClick) else Modifier)
            .then(
                if (songActions.enabled && !song.unavailable) {
                    Modifier.onSecondaryClick { menuExpanded = true }
                } else Modifier,
            )
            .alpha(if (song.unavailable) 0.45f else 1f)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showIndex) {
            Text(
                text = "${index + 1}",
                style = MaterialTheme.typography.labelMedium,
                color = colors.material.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.width(24.dp),
            )
        }
        if (showCover) {
            CoverArt(
                thumbnail = desktop.data.extras.OwnCovers.artOf(song),
                seedKey = song.id,
                shape = shapes.smallArt,
                modifier = Modifier.size(44.dp),
                contentDescription = song.title,
            )
        }
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = song.title,
                    style = if (playingMark != null) MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.titleSmall,
                    color = playingMark ?: colors.material.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).then(if (playingMark != null) Modifier.testTag("page_color_title") else Modifier),
                )
                if (song.explicit) {
                    Box(
                        modifier = Modifier
                            .clip(shapes.keycap)
                            .border(1.dp, colors.keycapBorder, shapes.keycap)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "E",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.material.onSurfaceVariant,
                        )
                    }
                }
            }
            val firstLinkedArtist = song.artists.firstOrNull { !it.id.isNullOrBlank() }
            Text(
                text = song.artistText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (onArtistClick != null && firstLinkedArtist != null && !song.unavailable) {
                    Modifier.clickable { onArtistClick(firstLinkedArtist) }
                } else Modifier,
            )
        }
        val dur = formatDuration(song.durationSec)
        if (dur.isNotEmpty()) {
            Text(
                text = dur,
                style = MaterialTheme.typography.labelMedium,
                color = colors.material.onSurfaceVariant,
            )
        }
        if (songActions.enabled && !song.unavailable) {
            SongMenuButton(
                song = song,
                actions = songActions,
                expanded = menuExpanded,
                onExpandedChange = { menuExpanded = it },
                onRemoveFromPlaylist = onRemoveFromPlaylist,
                onTransition = onTransition,
            )
        }
    }
}

/**
 * How a song row is set apart in a list (Settings → Home & library → Rows in lists): plain rows are the desktop's cards;
 * lined rows have a faint line under each; alternating ones shade every other row ([position] odd).
 */
enum class RowLook { CARD, LINE, STRIPE, PLAIN }

fun rowLook(rows: com.prism.music.data.prefs.ListRows, position: Int?): RowLook = when {
    position == null || rows == com.prism.music.data.prefs.ListRows.PLAIN -> RowLook.CARD
    rows == com.prism.music.data.prefs.ListRows.LINES -> RowLook.LINE
    position % 2 == 1 -> RowLook.STRIPE
    else -> RowLook.PLAIN
}

/** The row's look, for tests. */
val RowLookKey = SemanticsPropertyKey<RowLook>("RowLook")
var SemanticsPropertyReceiver.rowLookKey by RowLookKey
