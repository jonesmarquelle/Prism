package desktop.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.innertube.ChartsPage
import com.prism.music.data.innertube.Explore
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import desktop.data.MusicSource
import desktop.ui.components.FilterPill
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.ShelfSection
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

private data class ExploreContent(
    val exploreShelves: List<Shelf>,
    val moodShelves: List<Shelf>,
    val charts: ChartsPage?,
) {
    val isEmpty: Boolean
        get() = exploreShelves.isEmpty() && moodShelves.isEmpty() && (charts == null || charts.shelves.isEmpty())
}

private sealed interface ExploreUiState {
    data object Loading : ExploreUiState
    data class Ready(val content: ExploreContent) : ExploreUiState
    data class Error(val message: String) : ExploreUiState
}

/** Explore screen: new releases, moods and genres, and charts by country. */
@Composable
fun ExploreScreen(
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing

    var selectedCountry by remember { mutableStateOf<String?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(musicSource) { mutableStateOf<ExploreUiState>(ExploreUiState.Loading) }

    LaunchedEffect(musicSource, selectedCountry, retryTick) {
        uiState = ExploreUiState.Loading
        uiState = runCatching {
            coroutineScope {
                val exploreJob = async { runCatching { musicSource.explore() } }
                val moodsJob = async { runCatching { musicSource.moodsAndGenres() } }
                val chartsJob = async { runCatching { musicSource.charts(selectedCountry) } }

                val exploreRes = exploreJob.await()
                val moodsRes = moodsJob.await()
                val chartsRes = chartsJob.await()

                if (exploreRes.isFailure && moodsRes.isFailure && chartsRes.isFailure) {
                    throw exploreRes.exceptionOrNull()
                        ?: chartsRes.exceptionOrNull()
                        ?: moodsRes.exceptionOrNull()
                        ?: IllegalStateException("Could not load Explore")
                }

                val moodShelves = moodsRes.getOrDefault(emptyList()).filter { it.items.isNotEmpty() }
                // If moodsAndGenres() loaded, drop the shorter mood shelf from explore() so we don't duplicate it.
                val exploreShelves = exploreRes.getOrDefault(emptyList())
                    .filter { it.items.isNotEmpty() && !(moodShelves.isNotEmpty() && Explore.isMoods(it)) }
                val charts = chartsRes.getOrNull()

                ExploreContent(exploreShelves, moodShelves, charts)
            }
        }.fold(
            onSuccess = { ExploreUiState.Ready(it) },
            onFailure = { ExploreUiState.Error(it.message ?: com.prism.music.tr(com.prism.music.R.string.d_explore_error)) },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_explore"),
    ) {
        Text(
            text = com.prism.music.tr(com.prism.music.R.string.explore),
            style = MaterialTheme.typography.displaySmall,
            color = colors.material.onSurface,
        )
        Spacer(Modifier.height(spacing.md))

        when (val state = uiState) {
            ExploreUiState.Loading -> {
                ScreenLoadingState(
                    label = com.prism.music.tr(com.prism.music.R.string.d_explore_loading),
                    tag = "explore_loading",
                    modifier = Modifier.weight(1f),
                )
            }

            is ExploreUiState.Error -> {
                ScreenErrorState(
                    title = com.prism.music.tr(com.prism.music.R.string.d_explore_error),
                    message = state.message,
                    onRetry = { retryTick++ },
                    tag = "explore_error",
                    retryTag = "explore_retry",
                    modifier = Modifier.weight(1f),
                )
            }

            is ExploreUiState.Ready -> {
                val content = state.content
                if (content.isEmpty) {
                    ScreenEmptyState(
                        title = com.prism.music.tr(com.prism.music.R.string.d_explore_empty_title),
                        subtitle = com.prism.music.tr(com.prism.music.R.string.d_explore_empty_subtitle),
                        tag = "explore_empty",
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(spacing.lg),
                    ) {
                        // New releases & trending from Explore
                        content.exploreShelves.forEachIndexed { idx, shelf ->
                            ShelfSection(
                                shelf = shelf,
                                tagPrefix = "explore_shelf_$idx",
                                onPlaySongs = onPlaySongs,
                                onNavigate = onNavigate,
                            )
                        }

                        // Moods & genres
                        content.moodShelves.forEachIndexed { idx, shelf ->
                            ShelfSection(
                                shelf = shelf,
                                tagPrefix = "explore_moods_$idx",
                                onPlaySongs = onPlaySongs,
                                onNavigate = onNavigate,
                            )
                        }

                        // Charts
                        val charts = content.charts
                        if (charts != null && charts.shelves.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = com.prism.music.tr(com.prism.music.R.string.explore_charts),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = colors.material.onSurface,
                                )
                                if (charts.countries.size > 1) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        charts.countries.take(20).forEach { country ->
                                            val active = (selectedCountry ?: charts.selected?.code) == country.code
                                            FilterPill(
                                                label = country.name,
                                                active = active,
                                                onClick = { selectedCountry = country.code },
                                                tag = "explore_country_${country.code}",
                                            )
                                        }
                                    }
                                }
                            }
                            charts.shelves.forEachIndexed { idx, shelf ->
                                ShelfSection(
                                    shelf = shelf,
                                    tagPrefix = "explore_charts_$idx",
                                    onPlaySongs = onPlaySongs,
                                    onNavigate = onNavigate,
                                )
                            }
                        }

                        Spacer(Modifier.height(spacing.lg))
                    }
                }
            }
        }
    }
}

private sealed interface MoodUiState {
    data object Loading : MoodUiState
    data class Ready(val shelves: List<Shelf>) : MoodUiState
    data class Error(val message: String) : MoodUiState
}

/** Mood / genre category page opened from Explore's mood tiles. */
@Composable
fun MoodScreen(
    browseId: String,
    params: String?,
    title: String,
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing

    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(browseId, params, musicSource) { mutableStateOf<MoodUiState>(MoodUiState.Loading) }

    LaunchedEffect(browseId, params, musicSource, retryTick) {
        uiState = MoodUiState.Loading
        uiState = runCatching { musicSource.browseMood(browseId, params) }
            .fold(
                onSuccess = { MoodUiState.Ready(it.filter { s -> s.items.isNotEmpty() }) },
                onFailure = { MoodUiState.Error(it.message ?: com.prism.music.tr(com.prism.music.R.string.d_explore_category_error)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_mood"),
    ) {
        Text(
            text = title.ifBlank { com.prism.music.tr(com.prism.music.R.string.moods_genres) },
            style = MaterialTheme.typography.displaySmall,
            color = colors.material.onSurface,
        )
        Spacer(Modifier.height(spacing.md))

        when (val state = uiState) {
            MoodUiState.Loading -> ScreenLoadingState(com.prism.music.tr(com.prism.music.R.string.d_loading), "mood_loading", Modifier.weight(1f))
            is MoodUiState.Error -> ScreenErrorState(
                title = com.prism.music.tr(com.prism.music.R.string.d_explore_category_error),
                message = state.message,
                onRetry = { retryTick++ },
                tag = "mood_error",
                retryTag = "mood_retry",
                modifier = Modifier.weight(1f),
            )
            is MoodUiState.Ready -> {
                if (state.shelves.isEmpty()) {
                    ScreenEmptyState(com.prism.music.tr(com.prism.music.R.string.nothing_here_yet), tag = "mood_empty", modifier = Modifier.weight(1f))
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(spacing.lg),
                    ) {
                        state.shelves.forEachIndexed { idx, shelf ->
                            ShelfSection(
                                shelf = shelf,
                                tagPrefix = "mood_shelf_$idx",
                                onPlaySongs = onPlaySongs,
                                onNavigate = onNavigate,
                            )
                        }
                        Spacer(Modifier.height(spacing.lg))
                    }
                }
            }
        }
    }
}
