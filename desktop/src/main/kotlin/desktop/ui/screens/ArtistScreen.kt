package desktop.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import desktop.data.ArtistEssentials
import desktop.data.ArtistYou
import desktop.data.ListeningData
import desktop.data.MusicSource
import desktop.data.Played
import desktop.data.isByArtist
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import desktop.ui.components.CoverArt
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.ShelfSection
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

private sealed interface ArtistUiState {
    data object Loading : ArtistUiState
    data class Ready(val page: ArtistPage) : ArtistUiState
    data class Error(val message: String) : ArtistUiState
}

/** Artist page: header, top songs, albums, singles, and similar artists. */
@Composable
fun ArtistScreen(
    artistId: String,
    initialTitle: String = "",
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    songActions: SongActions = SongActions.None,
    modifier: Modifier = Modifier,
    /** This computer's plays and likes ("You and this artist", Essentials, your liked songs) and Wikipedia's bios. */
    listening: ListeningData = ListeningData.None,
    /** A song clicked (Settings → Playback, "Clicking a song"); null: [onPlaySongs]. */
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    /** The Shuffle button; null: [onPlaySongs] with the songs shuffled. */
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
) {
    val tap = onPlayTapped ?: onPlaySongs
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing

    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(artistId, musicSource) { mutableStateOf<ArtistUiState>(ArtistUiState.Loading) }

    LaunchedEffect(artistId, musicSource, retryTick) {
        uiState = ArtistUiState.Loading
        uiState = runCatching { musicSource.artist(artistId) }
            .fold(
                onSuccess = { ArtistUiState.Ready(it) },
                onFailure = { ArtistUiState.Error(it.message ?: com.prism.music.tr(com.prism.music.R.string.d_artist_error)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_artist"),
    ) {
        when (val state = uiState) {
            ArtistUiState.Loading -> {
                ScreenLoadingState(
                    label = if (initialTitle.isNotBlank()) com.prism.music.tr(com.prism.music.R.string.d_loading_named, initialTitle) else com.prism.music.tr(com.prism.music.R.string.d_artist_loading),
                    tag = "artist_loading",
                    modifier = Modifier.weight(1f),
                )
            }

            is ArtistUiState.Error -> {
                ScreenErrorState(
                    title = com.prism.music.tr(com.prism.music.R.string.d_artist_error),
                    message = state.message,
                    onRetry = { retryTick++ },
                    tag = "artist_error",
                    retryTag = "artist_retry",
                    modifier = Modifier.weight(1f),
                )
            }

            is ArtistUiState.Ready -> {
                val page = state.page
                val nonEmptyShelves = remember(page.shelves) { page.shelves.filter { it.items.isNotEmpty() } }
                val topSongsShelfIndex = remember(nonEmptyShelves) {
                    nonEmptyShelves.indexOfFirst { s ->
                        s.items.all { it is SongItem } && s.items.any { !(it as SongItem).song.isVideo }
                    }
                }
                val topSongs = remember(nonEmptyShelves, topSongsShelfIndex) {
                    if (topSongsShelfIndex >= 0) {
                        nonEmptyShelves[topSongsShelfIndex].items
                            .filterIsInstance<SongItem>()
                            .map { it.song }
                            .filter { !it.unavailable }
                    } else emptyList()
                }

                // The page's own extras (Settings → Home & library → Show on artist pages), each with its switch, as on the phone.
                val b = PrismDesktopTheme.settings.behavior
                val wantsPlays = b.artistYou || b.artistEssentials
                val plays by produceState(emptyList<Played>(), listening, page.id, wantsPlays) {
                    value = if (wantsPlays) runCatching { listening.plays() }.getOrDefault(emptyList()) else emptyList()
                }
                val you = remember(plays, page.id, page.name, b.artistYou) { if (b.artistYou) ArtistYou.of(plays, page.id, page.name) else null }
                val essentials = remember(plays, topSongs, b.artistEssentials) {
                    if (b.artistEssentials) ArtistEssentials.of(topSongs, plays, page.id, page.name) else emptyList()
                }
                val likedAll by produceState(emptyList<Song>(), listening, page.id, b.artistLiked) {
                    value = if (b.artistLiked) runCatching { listening.liked() }.getOrDefault(emptyList()) else emptyList()
                }
                val likedHere = remember(likedAll, page.id, page.name, b.artistLiked) {
                    if (b.artistLiked) likedAll.filter { isByArtist(it, page.id, page.name) } else emptyList()
                }
                val bio by produceState<com.prism.music.data.ArtistBio?>(null, listening, page.id, b.artistBio) {
                    value = if (b.artistBio) runCatching { listening.bio(page, com.prism.music.Strings.activeLocale()) }.getOrNull() else null
                }

                if (page.name.isBlank() && nonEmptyShelves.isEmpty()) {
                    ScreenEmptyState(
                        title = com.prism.music.tr(com.prism.music.R.string.d_artist_not_found),
                        tag = "artist_empty",
                        modifier = Modifier.weight(1f),
                    )
                    return@Column
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverArt(
                            // The artist's own photo, if the listener picked one (1.7.6).
                            thumbnail = desktop.data.extras.OwnCovers.shared?.artistArt(page.id, page.thumbnail) ?: page.thumbnail,
                            seedKey = page.id.ifBlank { page.name },
                            shape = shapes.pill,
                            modifier = Modifier.size(160.dp),
                            contentDescription = page.name,
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = com.prism.music.tr(com.prism.music.R.string.artist).uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.sectionEyebrow,
                            )
                            Text(
                                text = page.name.ifBlank { initialTitle },
                                style = MaterialTheme.typography.displaySmall,
                                color = colors.material.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("artist_name"),
                            )
                            val subscribers = page.subscribers
                            if (!subscribers.isNullOrBlank()) {
                                Text(
                                    text = subscribers,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.material.onSurfaceVariant,
                                )
                            }
                            val description = page.description
                            if (!description.isNullOrBlank()) {
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.material.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val photoTarget = desktop.ui.extras.CoverTarget.artist(page.id.ifBlank { artistId }, page.name.ifBlank { initialTitle }, page.thumbnail)
                            if (topSongs.isEmpty()) desktop.ui.extras.ChangePictureButton(photoTarget, songActions.onMessage)
                            if (topSongs.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    PrimaryActionButton(
                                        label = com.prism.music.tr(com.prism.music.R.string.widget_play),
                                        icon = PrismIcons.Play,
                                        onClick = { onPlaySongs(topSongs, 0) },
                                        tag = "artist_play",
                                    )
                                    SecondaryActionButton(
                                        label = com.prism.music.tr(com.prism.music.R.string.shuffle),
                                        icon = PrismIcons.Shuffle,
                                        onClick = { onShuffleSongs?.invoke(topSongs) ?: onPlaySongs(topSongs.shuffled(), 0) },
                                        tag = "artist_shuffle",
                                    )
                                    desktop.ui.extras.ChangePictureButton(photoTarget, songActions.onMessage)
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(spacing.lg))

                    if (nonEmptyShelves.isEmpty()) {
                        ScreenEmptyState(
                            title = com.prism.music.tr(com.prism.music.R.string.d_artist_empty),
                            tag = "artist_empty",
                            modifier = Modifier.fillMaxWidth().height(180.dp),
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(spacing.lg)) {
                            you?.let { ArtistYouPanel(it, tap) }
                            // Top songs as rows
                            if (topSongsShelfIndex >= 0 && topSongs.isNotEmpty()) {
                                val topShelf = nonEmptyShelves[topSongsShelfIndex]
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = topShelf.title.ifBlank { com.prism.music.tr(com.prism.music.R.string.top_songs_2) },
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = colors.material.onSurface,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    topSongs.take(10).forEachIndexed { idx, song ->
                                        TrackRow(
                                            index = idx,
                                            song = song,
                                            showIndex = true,
                                            showCover = true,
                                            onClick = { tap(topSongs, idx) },
                                            songActions = songActions,
                                            modifier = Modifier.testTag("artist_song_${song.id}"),
                                        )
                                    }
                                }
                            }

                            if (essentials.isNotEmpty()) ArtistSongs(com.prism.music.tr(com.prism.music.R.string.artist_essentials_title), essentials, "artist_essentials", tap, songActions)
                            if (likedHere.isNotEmpty()) ArtistSongs(com.prism.music.tr(com.prism.music.R.string.artist_liked_title), likedHere, "artist_liked", tap, songActions)
                            // Albums, singles, playlists, similar artists
                            nonEmptyShelves.forEachIndexed { idx, shelf ->
                                if (idx == topSongsShelfIndex) return@forEachIndexed
                                ShelfSection(
                                    shelf = shelf,
                                    tagPrefix = "artist_shelf_$idx",
                                    onPlaySongs = tap,
                                    onNavigate = onNavigate,
                                )
                            }
                            bio?.let { ArtistBioPanel(it) }
                        }
                    }

                    Spacer(Modifier.height(spacing.lg))
                }
            }
        }
    }
}

/** "You and this artist": your plays, the time, your first play and your top song (a click plays it), from this computer. */
@Composable
private fun ArtistYouPanel(you: ArtistYou, onPlaySongs: (List<Song>, Int) -> Unit) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    fun time(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes < 60) com.prism.music.tr(com.prism.music.R.string.min, minutes.coerceAtLeast(1).toString())
        else com.prism.music.tr(com.prism.music.R.string.hr, (minutes / 60).toString())
    }
    val first = remember(you.firstPlayedAt) {
        val locale = com.prism.music.Strings.activeLocale()
        java.time.Instant.ofEpochMilli(you.firstPlayedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG).withLocale(locale))
    }
    Column(Modifier.fillMaxWidth().testTag("artist_you"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(com.prism.music.tr(com.prism.music.R.string.artist_you_title), style = MaterialTheme.typography.headlineSmall, color = colors.material.onSurface)
        Row(
            Modifier.fillMaxWidth().clip(shapes.card).background(colors.tileSurface).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            YouFact(com.prism.music.tr(com.prism.music.R.string.artist_you_plays), you.plays.toString())
            YouFact(com.prism.music.tr(com.prism.music.R.string.artist_you_time), time(you.ms))
            YouFact(com.prism.music.tr(com.prism.music.R.string.artist_you_first_play), first)
            YouFact(
                com.prism.music.tr(com.prism.music.R.string.artist_you_top_song), "${you.topSong.title} · ${you.topSongPlays}",
                Modifier.weight(1f).clickable { onPlaySongs(listOf(you.topSong), 0) }.testTag("artist_you_top"),
            )
        }
    }
}

@Composable
private fun YouFact(label: String, value: String, modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    Column(modifier) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = colors.material.onSurfaceVariant, fontWeight = FontWeight.Medium)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = colors.material.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A list of the artist's songs under a heading (Essentials for you, Your liked songs). */
@Composable
private fun ArtistSongs(title: String, songs: List<Song>, tag: String, onPlaySongs: (List<Song>, Int) -> Unit, songActions: SongActions) {
    val playable = remember(songs) { songs.filter { !it.unavailable } }
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = PrismDesktopTheme.colors.material.onSurface)
        Spacer(Modifier.height(4.dp))
        songs.take(10).forEachIndexed { idx, song ->
            TrackRow(
                index = idx, song = song, showIndex = true, showCover = true,
                onClick = { playable.indexOfFirst { it.id == song.id }.takeIf { it >= 0 }?.let { onPlaySongs(playable, it) } },
                songActions = songActions,
                modifier = Modifier.testTag("${tag}_${song.id}"),
            )
        }
    }
}

/**
 * Wikipedia's bio, its credit beside it as the license asks: the article by name and link, its writers, the license by
 * name and link. A click shows the whole of what's kept.
 */
@Composable
private fun ArtistBioPanel(bio: com.prism.music.data.ArtistBio) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    var whole by remember { mutableStateOf(false) }
    val link = androidx.compose.ui.text.TextLinkStyles(androidx.compose.ui.text.SpanStyle(color = colors.material.primary))
    val creditText = com.prism.music.tr(com.prism.music.R.string.artist_bio_credit, bio.title, bio.licenseName)
    val credit = remember(creditText, bio, link) {
        androidx.compose.ui.text.AnnotatedString.Builder(creditText).apply {
            creditText.indexOf(bio.title).takeIf { it >= 0 }?.let { addLink(androidx.compose.ui.text.LinkAnnotation.Url(bio.url, link), it, it + bio.title.length) }
            creditText.lastIndexOf(bio.licenseName).takeIf { it >= 0 }?.let { addLink(androidx.compose.ui.text.LinkAnnotation.Url(bio.licenseUrl, link), it, it + bio.licenseName.length) }
        }.toAnnotatedString()
    }
    Column(
        Modifier.fillMaxWidth().clip(shapes.card).background(colors.tileSurface).clickable { whole = !whole }.padding(16.dp).testTag("artist_bio"),
    ) {
        Text(com.prism.music.tr(com.prism.music.R.string.artist_bio_from_wikipedia).uppercase(), style = MaterialTheme.typography.labelSmall, color = colors.sectionEyebrow)
        Text(
            bio.text, Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content),
            color = colors.material.onSurface, maxLines = if (whole) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis,
        )
        Text(credit, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
    }
}
