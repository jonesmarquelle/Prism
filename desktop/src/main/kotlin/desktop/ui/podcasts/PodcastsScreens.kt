package desktop.ui.podcasts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.EpisodeProgress
import com.prism.music.data.model.Episode
import com.prism.music.data.model.PodcastItem
import com.prism.music.data.model.PodcastPage
import com.prism.music.data.model.Song
import com.prism.music.data.podcast.EpisodeSearch
import com.prism.music.data.podcast.RssException
import com.prism.music.data.podcast.RssShow
import com.prism.music.data.podcast.song
import com.prism.music.tr
import desktop.podcasts.DesktopPodcasts
import desktop.podcasts.PodcastsHome
import desktop.ui.components.CoverArt
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.ShelfSection
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import com.prism.music.ui.theme.PrismIcons as PhoneIcons

private sealed interface PodcastsHomeState {
    data object Loading : PodcastsHomeState
    data class Ready(val home: PodcastsHome) : PodcastsHomeState
    data class Error(val message: String) : PodcastsHomeState
}

private data class PodcastSearchState(
    val query: String,
    val loading: Boolean,
    val shows: List<PodcastItem> = emptyList(),
    val episodes: List<Song> = emptyList(),
)

/**
 * Podcasts hub (B10): episode/show search, continue listening, RSS shows (with add dialog),
 * episode speed control, and YouTube Music's podcasts home/saved shows/episodes.
 */
@Composable
fun PodcastsScreen(
    podcasts: DesktopPodcasts,
    signedIn: Boolean,
    currentSongId: String?,
    onPlayEpisode: (Song) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val shapes = PrismDesktopTheme.shapes

    val resume by podcasts.progress.inProgress.collectAsState()
    val played by podcasts.progress.played.collectAsState()
    val rssShows by podcasts.rss.shows.collectAsState()
    val speed by podcasts.speed.collectAsState()

    var query by remember { mutableStateOf("") }
    var addingRss by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var homeState by remember(podcasts, signedIn) { mutableStateOf<PodcastsHomeState>(PodcastsHomeState.Loading) }

    LaunchedEffect(podcasts, signedIn, retryTick) {
        homeState = PodcastsHomeState.Loading
        homeState = runCatching { podcasts.home(signedIn) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .fold(
                onSuccess = { PodcastsHomeState.Ready(it) },
                onFailure = { PodcastsHomeState.Error(it.message ?: tr(R.string.d_podcasts_error)) },
            )
    }

    val searchState by produceState<PodcastSearchState?>(null, query, rssShows, podcasts) {
        val q = query.trim()
        if (q.length < 2) {
            value = null
            return@produceState
        }
        val localShows = rssShows
            .filter { it.title.contains(q, ignoreCase = true) || it.author?.contains(q, ignoreCase = true) == true }
            .map { PodcastItem(it.id, it.title, it.author.orEmpty(), it.image) }
        val localEps = rssShows.flatMap { show ->
            show.episodes
                .filter { it.title.contains(q, ignoreCase = true) || it.description?.contains(q, ignoreCase = true) == true }
                .map { it.song(show) }
        }
        value = PodcastSearchState(q, loading = true, shows = localShows, episodes = localEps)
        delay(250)
        val (ytShows, ytEps) = podcasts.search(q)
        val allShows = (localShows + ytShows.orEmpty()).distinctBy { it.id }
        val allEps = (localEps + ytEps.orEmpty()).distinctBy { it.id }
        value = PodcastSearchState(q, loading = false, shows = allShows, episodes = allEps)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_podcasts"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = tr(R.string.podcasts),
                style = MaterialTheme.typography.displaySmall,
                color = colors.material.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                EpisodeSpeedButton(speed = speed, onClick = { podcasts.nextSpeed() })
                SecondaryActionButton(
                    label = tr(R.string.rss_add_a_podcast),
                    icon = PrismIcons.Plus,
                    onClick = { addingRss = true },
                    tag = "podcasts_add_rss",
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(tr(R.string.search_shows_and_episodes)) },
            singleLine = true,
            leadingIcon = { Icon(PhoneIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    TextButton(onClick = { query = "" }, modifier = Modifier.testTag("podcasts_search_clear")) {
                        Text(tr(R.string.close))
                    }
                }
            } else null,
            modifier = Modifier.fillMaxWidth().testTag("podcasts_search"),
        )
        Spacer(Modifier.height(spacing.md))

        val activeSearch = searchState
        if (activeSearch != null) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("podcasts_search_results"),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                if (activeSearch.loading && activeSearch.shows.isEmpty() && activeSearch.episodes.isEmpty()) {
                    ScreenLoadingState(label = tr(R.string.d_podcasts_searching), tag = "podcasts_searching", modifier = Modifier.fillMaxWidth())
                } else if (!activeSearch.loading && activeSearch.shows.isEmpty() && activeSearch.episodes.isEmpty()) {
                    ScreenEmptyState(
                        title = tr(R.string.nothing_found),
                        subtitle = tr(R.string.no_shows_or_episodes_for_try, activeSearch.query),
                        tag = "podcasts_search_empty",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    if (activeSearch.shows.isNotEmpty()) {
                        SectionTitle(tr(R.string.shows))
                        ShowCardRow(activeSearch.shows, tagPrefix = "podcast_search_show") { show ->
                            onNavigate(Route.Podcast(show.id, show.title))
                        }
                    }
                    if (activeSearch.episodes.isNotEmpty()) {
                        SectionTitle(tr(R.string.episodes))
                        activeSearch.episodes.take(30).forEach { ep ->
                            val local = resume.firstOrNull { it.song.id == ep.id }
                            EpisodeRow(
                                episode = Episode(ep, date = null, description = null, progress = local?.fraction ?: 0f, played = ep.id in played),
                                showShow = true,
                                playing = currentSongId == ep.id,
                                leftMs = local?.leftMs,
                                onClick = { onPlayEpisode(ep) },
                                onTogglePlayed = {
                                    if (ep.id in played) podcasts.progress.unmarkPlayed(ep.id) else podcasts.progress.markPlayed(ep.id)
                                },
                                onForgetProgress = local?.let { { podcasts.progress.forget(ep.id) } },
                                modifier = Modifier.testTag("podcast_search_ep_${ep.id}"),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(spacing.lg))
            }
        } else {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("podcasts_body"),
                verticalArrangement = Arrangement.spacedBy(spacing.lg),
            ) {
                if (resume.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("podcasts_continue")) {
                        SectionTitle(tr(R.string.continue_listening))
                        resume.take(5).forEach { entry ->
                            androidx.compose.runtime.key(entry.song.id) {
                                EpisodeRow(
                                    episode = Episode(entry.song, date = null, description = null, progress = entry.fraction),
                                    showShow = true,
                                    playing = currentSongId == entry.song.id,
                                    leftMs = entry.leftMs,
                                    onClick = { onPlayEpisode(entry.song) },
                                    onTogglePlayed = { podcasts.progress.markPlayed(entry.song.id) },
                                    onForgetProgress = { podcasts.progress.forget(entry.song.id) },
                                    modifier = Modifier.testTag("podcast_continue_${entry.song.id}"),
                                )
                            }
                        }
                    }
                }

                if (rssShows.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.testTag("podcasts_rss_section")) {
                        SectionTitle(tr(R.string.rss_your_shows))
                        val rssItems = rssShows.map { PodcastItem(it.id, it.title, it.author.orEmpty(), it.image) }
                        ShowCardRow(rssItems, tagPrefix = "podcast_rss_show") { show ->
                            onNavigate(Route.Podcast(show.id, show.title))
                        }
                    }
                }

                when (val st = homeState) {
                    PodcastsHomeState.Loading -> ScreenLoadingState(label = tr(R.string.d_podcasts_loading), tag = "podcasts_loading", modifier = Modifier.fillMaxWidth())
                    is PodcastsHomeState.Error -> ScreenErrorState(
                        title = tr(R.string.d_podcasts_error),
                        message = st.message,
                        onRetry = { retryTick++ },
                        tag = "podcasts_error",
                        retryTag = "podcasts_retry",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    is PodcastsHomeState.Ready -> {
                        val home = st.home
                        if (home.yourShows.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SectionTitle(tr(R.string.your_shows))
                                ShowCardRow(home.yourShows, tagPrefix = "podcast_your_show") { show ->
                                    onNavigate(Route.Podcast(show.id, show.title))
                                }
                            }
                        }
                        if (home.saved.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SectionTitle(tr(R.string.episodes_for_later))
                                home.saved.take(5).forEach { ep ->
                                    val local = resume.firstOrNull { it.song.id == ep.id }
                                    EpisodeRow(
                                        episode = Episode(ep, date = null, description = null, progress = local?.fraction ?: 0f, played = ep.id in played),
                                        showShow = true,
                                        playing = currentSongId == ep.id,
                                        leftMs = local?.leftMs,
                                        onClick = { onPlayEpisode(ep) },
                                        onTogglePlayed = {
                                            if (ep.id in played) podcasts.progress.unmarkPlayed(ep.id) else podcasts.progress.markPlayed(ep.id)
                                        },
                                        onForgetProgress = local?.let { { podcasts.progress.forget(ep.id) } },
                                        modifier = Modifier.testTag("podcast_saved_${ep.id}"),
                                    )
                                }
                            }
                        }
                        if (!signedIn && resume.isEmpty()) {
                            Text(
                                text = tr(R.string.sign_in_to_see_the_shows),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.material.onSurfaceVariant,
                            )
                        }
                        home.shelves.forEachIndexed { idx, shelf ->
                            ShelfSection(
                                shelf = shelf,
                                tagPrefix = "podcast_shelf_$idx",
                                onPlaySongs = { songs, start -> songs.getOrNull(start)?.let(onPlayEpisode) },
                                onNavigate = onNavigate,
                            )
                        }
                        if (home.shelves.isEmpty() && home.yourShows.isEmpty() && rssShows.isEmpty() && resume.isEmpty()) {
                            ScreenEmptyState(
                                title = tr(R.string.no_podcasts_page_here),
                                subtitle = tr(R.string.prism_music_s_podcasts_page_isn),
                                tag = "podcasts_empty",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(spacing.lg))
            }
        }
    }

    if (addingRss) {
        AddRssShowDialog(
            podcasts = podcasts,
            onDismiss = { addingRss = false },
            onAdded = { show ->
                addingRss = false
                onNavigate(Route.Podcast(show.id, show.title))
            },
        )
    }
}

/** A show's detail page (RSS or YouTube): header, speed control, episode search, and episode list. */
@Composable
fun PodcastShowScreen(
    showId: String,
    initialTitle: String = "",
    podcasts: DesktopPodcasts,
    currentSongId: String?,
    onPlayEpisode: (Song) -> Unit,
    onNavigate: (Route) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (showId.startsWith(Song.RSS_PREFIX)) {
        RssShowScreen(showId, initialTitle, podcasts, currentSongId, onPlayEpisode, onBack, modifier)
    } else {
        YouTubeShowScreen(showId, initialTitle, podcasts, currentSongId, onPlayEpisode, onNavigate, modifier)
    }
}

@Composable
private fun RssShowScreen(
    showId: String,
    initialTitle: String,
    podcasts: DesktopPodcasts,
    currentSongId: String?,
    onPlayEpisode: (Song) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val shapes = PrismDesktopTheme.shapes
    val scope = rememberCoroutineScope()

    val shows by podcasts.rss.shows.collectAsState()
    val show = shows.firstOrNull { it.id == showId }
    val resume by podcasts.progress.inProgress.collectAsState()
    val played by podcasts.progress.played.collectAsState()
    val speed by podcasts.speed.collectAsState()

    var refreshError by remember(showId) { mutableStateOf<String?>(null) }
    var query by remember(showId) { mutableStateOf("") }
    var expanded by remember(showId) { mutableStateOf(false) }
    var confirmRemove by remember(showId) { mutableStateOf(false) }

    LaunchedEffect(showId) {
        try {
            podcasts.rss.refresh(showId) { ep -> podcasts.progress.positionOf(ep) > 0 || currentSongId == ep }
        } catch (e: RssException) {
            refreshError = e.message
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_podcast_show"),
    ) {
        if (show == null) {
            ScreenEmptyState(
                title = tr(R.string.rss_show_gone),
                subtitle = tr(R.string.rss_show_gone_detail),
                tag = "podcast_show_gone",
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        val dates = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
        val episodes = remember(show) {
            show.episodes.map { e ->
                Episode(e.song(show), date = e.publishedAt?.let { dates.format(Date(it)) }, description = e.description)
            }
        }
        val shown = remember(episodes, query) { EpisodeSearch.filter(episodes, query) }
        val latest = episodes.firstOrNull { it.song.id !in played } ?: episodes.firstOrNull()

        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                CoverArt(
                    thumbnail = show.image,
                    seedKey = show.id,
                    shape = shapes.tile,
                    modifier = Modifier.size(136.dp),
                    contentDescription = show.title,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = show.title.ifBlank { initialTitle },
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.material.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    show.author?.takeIf { it.isNotBlank() }?.let { author ->
                        Text(author, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (latest != null) {
                            PrimaryActionButton(
                                label = tr(R.string.latest_episode),
                                icon = PrismIcons.Play,
                                onClick = { onPlayEpisode(latest.song) },
                                tag = "podcast_latest_play",
                                outlined = PrismDesktopTheme.settings.shapes.playOutlined,
                            )
                        }
                        EpisodeSpeedButton(speed = speed, onClick = { podcasts.nextSpeed() })
                        SecondaryActionButton(
                            label = tr(R.string.rss_remove_show),
                            icon = PrismIcons.Close,
                            onClick = { confirmRemove = true },
                            tag = "podcast_remove_rss",
                        )
                    }
                }
            }

            show.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { expanded = !expanded },
                )
            }
            refreshError?.let { err ->
                Text(
                    text = tr(R.string.rss_couldnt_refresh, err),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.material.error,
                    modifier = Modifier.testTag("podcast_refresh_error"),
                )
            }

            SectionTitle(tr(R.string.episodes))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(tr(R.string.search_this_show_s_episodes)) },
                singleLine = true,
                leadingIcon = { Icon(PhoneIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.fillMaxWidth().testTag("podcast_episode_search"),
            )

            if (shown.isEmpty() && query.isNotBlank()) {
                ScreenEmptyState(
                    title = tr(R.string.nothing_found),
                    subtitle = tr(R.string.no_episodes_of_this_show_for, query.trim()),
                    tag = "podcast_episodes_empty",
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    shown.forEach { ep ->
                        val local = resume.firstOrNull { it.song.id == ep.song.id }
                        EpisodeRow(
                            episode = ep.copy(progress = local?.fraction ?: 0f, played = ep.song.id in played),
                            showShow = false,
                            playing = currentSongId == ep.song.id,
                            leftMs = local?.leftMs,
                            showTitle = show.title,
                            showDescription = show.description,
                            onClick = { onPlayEpisode(ep.song) },
                            onTogglePlayed = {
                                if (ep.song.id in played) podcasts.progress.unmarkPlayed(ep.song.id) else podcasts.progress.markPlayed(ep.song.id)
                            },
                            onForgetProgress = local?.let { { podcasts.progress.forget(ep.song.id) } },
                            modifier = Modifier.testTag("podcast_ep_${ep.song.id}"),
                        )
                    }
                }
            }
            Spacer(Modifier.height(spacing.lg))
        }
    }

    if (confirmRemove && show != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            modifier = Modifier.testTag("dialog_remove_rss"),
            title = { Text(tr(R.string.rss_remove_show_title, show.title)) },
            text = { Text(tr(R.string.rss_remove_show_detail)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                podcasts.rss.remove(showId).forEach { ep ->
                                    podcasts.progress.forget(ep)
                                    podcasts.progress.unmarkPlayed(ep)
                                }
                            }
                            onBack()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.material.error,
                        contentColor = colors.material.onError,
                    ),
                    modifier = Modifier.testTag("dialog_remove_rss_confirm"),
                ) { Text(tr(R.string.remove)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
}

private sealed interface YouTubeShowState {
    data object Loading : YouTubeShowState
    data class Ready(val page: PodcastPage) : YouTubeShowState
    data class Error(val message: String) : YouTubeShowState
}

@Composable
private fun YouTubeShowScreen(
    showId: String,
    initialTitle: String,
    podcasts: DesktopPodcasts,
    currentSongId: String?,
    onPlayEpisode: (Song) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val shapes = PrismDesktopTheme.shapes
    val scope = rememberCoroutineScope()

    val resume by podcasts.progress.inProgress.collectAsState()
    val played by podcasts.progress.played.collectAsState()
    val speed by podcasts.speed.collectAsState()

    var retryTick by remember { mutableIntStateOf(0) }
    var state by remember(showId) { mutableStateOf<YouTubeShowState>(YouTubeShowState.Loading) }
    val more = remember(showId) { mutableStateListOf<Episode>() }
    var nextToken by remember(showId) { mutableStateOf<String?>(null) }
    var loadingMore by remember(showId) { mutableStateOf(false) }
    var query by remember(showId) { mutableStateOf("") }
    var want by remember(showId, query) { mutableIntStateOf(EpisodeSearch.AT_ONCE) }
    var expanded by remember(showId) { mutableStateOf(false) }

    LaunchedEffect(showId, retryTick) {
        state = YouTubeShowState.Loading
        more.clear()
        nextToken = null
        state = runCatching { podcasts.source.show(showId) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .fold(
                onSuccess = { p ->
                    nextToken = p.continuation
                    YouTubeShowState.Ready(p)
                },
                onFailure = { YouTubeShowState.Error(it.message ?: tr(R.string.d_podcasts_error)) },
            )
    }

    val page = (state as? YouTubeShowState.Ready)?.page
    val showItem = page?.let { PodcastItem(it.id, it.title, it.author?.name.orEmpty(), it.thumbnail) }

    LaunchedEffect(query, want, page) {
        val pg = page ?: return@LaunchedEffect
        val sh = showItem ?: return@LaunchedEffect
        if (query.isBlank() || nextToken == null) return@LaunchedEffect
        delay(300)
        loadingMore = true
        try {
            EpisodeSearch.loadUntilFound(
                have = pg.episodes + more.toList(),
                next = nextToken,
                query = query,
                want = want,
                page = { token -> podcasts.source.more(token, sh) },
            ) { eps, nxt ->
                more += eps
                nextToken = nxt
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep what is already loaded.
        } finally {
            loadingMore = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_podcast_show"),
    ) {
        when (val st = state) {
            YouTubeShowState.Loading -> ScreenLoadingState(label = tr(R.string.d_podcasts_loading), tag = "podcast_show_loading", modifier = Modifier.weight(1f))
            is YouTubeShowState.Error -> ScreenErrorState(
                title = tr(R.string.d_podcasts_error),
                message = st.message,
                onRetry = { retryTick++ },
                tag = "podcast_show_error",
                retryTag = "podcast_show_retry",
                modifier = Modifier.weight(1f),
            )
            is YouTubeShowState.Ready -> {
                val p = st.page
                val episodes = remember(p, more.size) { (p.episodes + more).distinctBy { it.song.id } }
                val shown = remember(episodes, query) { EpisodeSearch.filter(episodes, query) }
                val latest = episodes.firstOrNull { it.song.id !in played } ?: episodes.firstOrNull()

                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(spacing.md),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        CoverArt(
                            thumbnail = p.thumbnail,
                            seedKey = p.id,
                            shape = shapes.tile,
                            modifier = Modifier.size(136.dp),
                            contentDescription = p.title,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = p.title.ifBlank { initialTitle },
                                style = MaterialTheme.typography.headlineMedium,
                                color = colors.material.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            p.author?.let { author ->
                                Text(
                                    text = author.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (author.id != null) colors.material.primary else colors.material.onSurfaceVariant,
                                    modifier = if (author.id != null) Modifier.clickable { onNavigate(Route.Artist(author.id!!, author.name)) } else Modifier,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (latest != null) {
                                    PrimaryActionButton(
                                        label = tr(R.string.latest_episode),
                                        icon = PrismIcons.Play,
                                        onClick = { onPlayEpisode(latest.song) },
                                        tag = "podcast_latest_play",
                                        outlined = PrismDesktopTheme.settings.shapes.playOutlined,
                                    )
                                }
                                EpisodeSpeedButton(speed = speed, onClick = { podcasts.nextSpeed() })
                            }
                        }
                    }

                    Text(
                        text = p.description ?: tr(R.string.youtube_has_no_description_for_this),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.material.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (p.description != null) Modifier.clickable { expanded = !expanded } else Modifier,
                    )

                    SectionTitle(tr(R.string.episodes))
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(tr(R.string.search_this_show_s_episodes)) },
                        singleLine = true,
                        leadingIcon = { Icon(PhoneIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        modifier = Modifier.fillMaxWidth().testTag("podcast_episode_search"),
                    )

                    if (shown.isEmpty() && query.isNotBlank() && !loadingMore && nextToken == null) {
                        ScreenEmptyState(
                            title = tr(R.string.nothing_found),
                            subtitle = tr(R.string.no_episodes_of_this_show_for, query.trim()),
                            tag = "podcast_episodes_empty",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            shown.forEach { ep ->
                                val local = resume.firstOrNull { it.song.id == ep.song.id }
                                EpisodeRow(
                                    episode = ep.copy(progress = local?.fraction ?: ep.progress, played = ep.played || ep.song.id in played),
                                    showShow = false,
                                    playing = currentSongId == ep.song.id,
                                    leftMs = local?.leftMs,
                                    showTitle = p.title,
                                    showDescription = p.description,
                                    onClick = { onPlayEpisode(ep.song) },
                                    onTogglePlayed = {
                                        if (ep.song.id in played) podcasts.progress.unmarkPlayed(ep.song.id) else podcasts.progress.markPlayed(ep.song.id)
                                    },
                                    onForgetProgress = local?.let { { podcasts.progress.forget(ep.song.id) } },
                                    modifier = Modifier.testTag("podcast_ep_${ep.song.id}"),
                                )
                            }
                        }
                    }

                    if ((nextToken != null || loadingMore) && showItem != null) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            if (loadingMore) {
                                Text(tr(R.string.d_podcasts_loading), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
                            } else {
                                TextButton(
                                    onClick = {
                                        if (query.isNotBlank()) {
                                            want = shown.size + EpisodeSearch.AT_ONCE
                                        } else {
                                            val token = nextToken ?: return@TextButton
                                            loadingMore = true
                                            scope.launch {
                                                try {
                                                    runCatching { podcasts.source.more(token, showItem) }
                                                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                                                        .onSuccess { (eps, nxt) -> more += eps; nextToken = nxt?.takeIf { eps.isNotEmpty() } }
                                                } finally {
                                                    loadingMore = false
                                                }
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("podcast_more_episodes"),
                                ) { Text(tr(R.string.more_episodes)) }
                            }
                        }
                    }
                    Spacer(Modifier.height(spacing.lg))
                }
            }
        }
    }
}

@Composable
fun EpisodeSpeedButton(speed: Float, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Surface(
        shape = shapes.pill,
        color = if (speed != 1f) colors.chipActiveBg else colors.tileSurface,
        contentColor = if (speed != 1f) colors.chipActiveText else colors.material.onSurface,
        modifier = modifier.clip(shapes.pill).clickable(onClick = onClick).testTag("podcasts_speed"),
    ) {
        Text(
            text = DesktopPodcasts.speedText(speed),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
fun AddRssShowDialog(
    podcasts: DesktopPodcasts,
    onDismiss: () -> Unit,
    onAdded: (RssShow) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun submit() {
        if (address.isBlank() || busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                val show = podcasts.rss.add(address)
                onAdded(show)
            } catch (e: RssException) {
                problem = e.message
            } catch (e: Exception) {
                problem = e.message ?: tr(R.string.d_podcasts_error)
            }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.testTag("dialog_add_rss"),
        title = { Text(tr(R.string.rss_add_a_podcast), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = tr(R.string.rss_add_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = PrismDesktopTheme.colors.material.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; problem = null },
                    enabled = !busy,
                    singleLine = true,
                    placeholder = { Text(tr(R.string.rss_feed_address)) },
                    isError = problem != null,
                    supportingText = problem?.let { p -> { Text(p, modifier = Modifier.testTag("rss_error_text")) } },
                    modifier = Modifier.fillMaxWidth().testTag("rss_address_input"),
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                onClick = ::submit,
                enabled = address.isNotBlank() && !busy,
                modifier = Modifier.testTag("rss_add_confirm"),
            ) { Text(tr(R.string.add)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(tr(R.string.cancel)) }
        },
    )
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = PrismDesktopTheme.colors.material.onSurface,
    )
}

@Composable
private fun ShowCardRow(
    shows: List<PodcastItem>,
    tagPrefix: String,
    onOpen: (PodcastItem) -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        shows.forEach { show ->
            Column(
                modifier = Modifier
                    .width(152.dp)
                    .clip(shapes.rounded(12.dp))
                    .clickable { onOpen(show) }
                    .padding(4.dp)
                    .testTag("${tagPrefix}_${show.id}"),
            ) {
                CoverArt(
                    thumbnail = show.thumbnail,
                    seedKey = show.id,
                    shape = shapes.tile,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                    contentDescription = show.title,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = show.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.material.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (show.subtitle.isNotBlank()) {
                    Text(
                        text = show.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    showShow: Boolean,
    playing: Boolean,
    leftMs: Long?,
    onClick: () -> Unit,
    onTogglePlayed: () -> Unit,
    onForgetProgress: (() -> Unit)? = null,
    showTitle: String? = null,
    showDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val song = episode.song
    val dim = episode.played && !playing
    var menuOpen by remember(song.id) { mutableStateOf(false) }
    var detailsOpen by remember(song.id) { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.rounded(12.dp))
            .background(if (playing) colors.tileSurface else colors.material.surface.copy(alpha = 0f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        CoverArt(
            thumbnail = song.thumbnail,
            seedKey = song.id,
            shape = shapes.smallArt,
            modifier = Modifier.size(56.dp),
            contentDescription = song.title,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = when {
                    playing -> colors.material.primary
                    dim -> colors.material.onSurfaceVariant
                    else -> colors.material.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val length = when {
                episode.played -> tr(R.string.played)
                leftMs != null && leftMs > 0 -> tr(R.string.left_2, formatEpisodeLength(leftMs / 1000))
                song.durationSec > 0 -> formatEpisodeLength(song.durationSec.toLong())
                else -> null
            }
            val meta = listOfNotNull(
                if (showShow) song.artistText.takeIf { song.artists.isNotEmpty() } else null,
                episode.date,
                length,
            ).joinToString(" • ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.material.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (episode.progress > 0.01f && !episode.played) {
                LinearProgressIndicator(
                    progress = { episode.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.padding(top = 6.dp).fillMaxWidth(0.55f).height(4.dp).clip(shapes.pill),
                )
            }
            episode.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Text(
                    text = desc.replace(Regex("\\s+"), " "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.material.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp).clickable { detailsOpen = true },
                )
            }
        }
        Box {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(shapes.pill)
                    .clickable { menuOpen = true }
                    .testTag("episode_menu_${song.id}"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(PrismIcons.MoreVert, contentDescription = tr(R.string.more), tint = colors.material.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(tr(R.string.episode_details)) },
                    onClick = { menuOpen = false; detailsOpen = true },
                )
                DropdownMenuItem(
                    text = { Text(if (episode.played) tr(R.string.d_episode_mark_unplayed) else tr(R.string.d_episode_mark_played)) },
                    onClick = { menuOpen = false; onTogglePlayed() },
                )
                if (onForgetProgress != null) {
                    DropdownMenuItem(
                        text = { Text(tr(R.string.d_episode_forget_progress)) },
                        onClick = { menuOpen = false; onForgetProgress() },
                    )
                }
            }
        }
    }

    if (detailsOpen) {
        AlertDialog(
            onDismissRequest = { detailsOpen = false },
            title = { Text(song.title, style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = episode.description ?: if (song.isRss) tr(R.string.rss_no_description) else tr(R.string.youtube_has_no_description_for_this_2),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val aboutName = showTitle ?: song.artistText.takeIf { song.artists.isNotEmpty() }
                    if (aboutName != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(tr(R.string.about_the_show), style = MaterialTheme.typography.labelSmall, color = colors.material.onSurfaceVariant)
                        Text(aboutName, style = MaterialTheme.typography.titleSmall)
                        if (!showDescription.isNullOrBlank()) {
                            Text(showDescription, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detailsOpen = false }) { Text(tr(R.string.close)) }
            },
        )
    }
}

private fun formatEpisodeLength(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    return when {
        h > 0 && m > 0 -> tr(R.string.hr_min, h, m)
        h > 0 -> tr(R.string.hr, h)
        m > 0 -> tr(R.string.min, m)
        else -> tr(R.string.sec, sec)
    }
}
