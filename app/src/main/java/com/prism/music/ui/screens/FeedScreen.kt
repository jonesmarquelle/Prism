package com.prism.music.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.prism.music.PrismApp
import com.prism.music.R
import com.prism.music.data.feed.FeedPicks
import com.prism.music.data.feed.FeedPreload
import com.prism.music.data.feed.FeedSongs
import com.prism.music.data.feed.FeedStart
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.PerformancePart
import com.prism.music.playback.FeedPlayers
import com.prism.music.tr
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.components.LoadingState
import com.prism.music.ui.components.PlaylistPicker
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.player.ArtworkMeshBackdrop
import com.prism.music.ui.player.rememberArtworkMesh
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** U4 (1.9.0 check): once the feed's players are released, a coroutine that was still pending must not make a player again. */
internal fun feedMayApply(released: Boolean): Boolean = !released

/**
 * The swipe feed (1.9.0, a preview, off by default: Settings → Recommendations & history → Made for you → Swipe feed;
 * opened from a card at the top of Explore). Full screen, one song a card, each playing its best part for
 * [FeedStart.CLIP_MS]: swipe up for the next, down to go back. The cards hold the players ([FeedPlayers]); this keeps
 * which cards there are, where each starts, and what the listener asked for (pause, leave, the whole song).
 */
class FeedModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as PrismApp).container
    private var released = false

    data class Card(val song: Song, val startMs: Long? = null)

    enum class Loading { LOADING, READY, EMPTY, OFFLINE }

    private val _cards = MutableStateFlow<List<Card>>(emptyList())
    val cards: StateFlow<List<Card>> = _cards
    private val _loading = MutableStateFlow(Loading.LOADING)
    val loading: StateFlow<Loading> = _loading
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing
    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failed: StateFlow<Set<String>> = _failed

    private val songs = FeedSongs(c)
    private val players = FeedPlayers(app, c.feedDataSourceFactory(), onFailed = { id -> _failed.update { it + id } }, onPlaying = { _playing.value = it })
    private var current = 0
    /** The listener's own pause (a tap on the card). */
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused
    /** Prism isn't on screen: the cards are quiet (they have no notification to be controlled from). */
    private var away = false
    private var fetching = false
    private val starting = HashSet<String>()
    private val looked = HashSet<String>()

    init { more() }

    /** The card [index] settled on screen. */
    fun show(index: Int) {
        current = index.coerceAtLeast(0)
        startsAhead()
        if (FeedPreload.wantsMore(current, _cards.value.size)) more()
        apply()
    }

    fun togglePause() {
        _paused.value = !_paused.value
        apply()
    }

    /** Prism went to the background ([on]) or came back. */
    fun away(on: Boolean) {
        away = on
        apply()
    }

    fun like(song: Song) = c.library.toggleLike(song)

    /** "Not for me": Prism's dislike, and the card goes (the next one takes its place). */
    fun notForMe(song: Song) {
        c.library.setDisliked(song, true)
        _cards.update { list -> list.filter { it.song.id != song.id } }
        show(current.coerceAtMost((_cards.value.size - 1).coerceAtLeast(0)))
    }

    /** "Play the whole song": the cards stop and Prism's player takes the song from its start. */
    fun playWhole(song: Song) {
        released = true
        players.release()
        c.player.playTappedSingle(song)
    }

    private fun more() {
        if (fetching) return
        fetching = true
        viewModelScope.launch {
            val seen = _cards.value.map { FeedPicks.key(it.song) }.toSet()
            val got = runCatching { songs.more(seen) }.getOrDefault(emptyList())
            fetching = false
            if (got.isNotEmpty()) {
                _cards.update { it + got.map { s -> Card(s) } }
                _loading.value = Loading.READY
                show(current)
            } else if (_cards.value.isEmpty()) {
                _loading.value = if (c.network.isOnline()) Loading.EMPTY else Loading.OFFLINE
            }
        }
    }

    /** Works out where the card on screen and the next two start (the heat curve and lyrics: a moment each). */
    private fun startsAhead() {
        val list = _cards.value
        if (list.isEmpty()) return
        for (i in current..minOf(current + 2, list.lastIndex)) {
            val song = list[i].song
            if (list[i].startMs != null || !starting.add(song.id)) continue
            viewModelScope.launch {
                val fallback = FeedStart.choose(song.durationSec * 1000L, null, null, null).ms
                val ms = runCatching { c.bestParts.feedStartMs(song, fetch = !c.dataSaving()) }.getOrDefault(fallback)
                _cards.update { l -> l.map { if (it.song.id == song.id) it.copy(startMs = ms) else it } }
                apply()
            }
        }
    }

    private fun apply() {
        if (!feedMayApply(released)) return
        val list = _cards.value
        if (list.isEmpty()) { players.show(emptyList(), false); return }
        val at = current.coerceIn(0, list.lastIndex)
        val window = FeedPreload.window(at, list.size, c.dataSaving())
        val failed = _failed.value
        val wanted = window.players.mapNotNull { i ->
            val card = list[i]
            card.startMs?.takeIf { card.song.id !in failed }?.let { FeedPlayers.Want(card.song, it) }
        }.let { w ->
            // The card on screen goes first; without its start yet, nothing sounds until it has one.
            if (w.firstOrNull()?.song?.id == list[at].song.id) w else emptyList()
        }
        val play = !_paused.value && !away
        // The main player stays paused while the feed plays, and after (the listener resumes it).
        if (play && wanted.isNotEmpty() && c.player.isPlaying.value) c.player.setPlaying(false)
        players.show(wanted, play)
        for (i in window.lookups) {
            val id = list[i].song.id
            if (looked.add(id)) viewModelScope.launch(Dispatchers.IO) { runCatching { c.streams.resolve(id) } }
        }
    }

    override fun onCleared() {
        released = true
        players.release()
    }
}

/** The feed's screen: no tab bar or mini player over it (MainActivity), the cards fill it. */
@Composable
fun FeedScreen() {
    val model: FeedModel = viewModel()
    val cards by model.cards.collectAsState()
    val loading by model.loading.collectAsState()
    val paused by model.paused.collectAsState()
    val failed by model.failed.collectAsState()
    val nav = LocalNavigator.current
    val c = LocalContainer.current
    val s = LocalAppSettings.current
    val liked by c.library.likedIds.collectAsState()
    // Performance mode: the plainest look, the cover on the page's own color.
    val plain = s.performancePauses(PerformancePart.BACKGROUNDS)
    var picking by remember { mutableStateOf<Song?>(null) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> model.away(true)
                Lifecycle.Event.ON_START -> model.away(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("feed")) {
        when {
            cards.isNotEmpty() -> FeedPager(cards.size, key = { cards[it].song.id }, onSettled = model::show) { page ->
                val card = cards[page]
                FeedCardView(
                    card.song, paused = paused, failed = card.song.id in failed, liked = card.song.id in liked, plain = plain,
                    onTap = model::togglePause,
                    onLike = { model.like(card.song) },
                    onAdd = { picking = card.song },
                    onNotForMe = { model.notForMe(card.song) },
                    onWhole = { model.playWhole(card.song); nav.back() },
                )
            }
            loading == FeedModel.Loading.LOADING -> LoadingState(Modifier.align(Alignment.Center))
            else -> Text(
                if (loading == FeedModel.Loading.OFFLINE) tr(R.string.you_re_offline_check_your_connection) else tr(R.string.feed_empty),
                Modifier.align(Alignment.Center).padding(32.dp),
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.back() }) { Icon(PrismIcons.ArrowBack, tr(R.string.back), tint = MaterialTheme.colorScheme.onSurface) }
            Text(tr(R.string.feed_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
    picking?.let { song -> PlaylistPicker(song) { picking = null } }
}

/**
 * The feed's pager, apart from the cards so it can be tried on its own: a full-screen vertical pager that tells
 * [onSettled] each page it comes to rest on (and the first). Nothing is composed beyond the page on screen.
 */
@Composable
fun FeedPager(count: Int, key: (Int) -> Any, onSettled: (Int) -> Unit, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    val pages by rememberUpdatedState(count)
    val state = rememberPagerState { pages }
    LaunchedEffect(state) {
        snapshotFlow { state.settledPage }.distinctUntilChanged().collect { onSettled(it) }
    }
    VerticalPager(state, modifier.fillMaxSize().testTag("feedPager"), key = key, beyondViewportPageCount = 0) { page -> content(page) }
}

@Composable
private fun FeedCardView(
    song: Song,
    paused: Boolean,
    failed: Boolean,
    liked: Boolean,
    plain: Boolean,
    onTap: () -> Unit,
    onLike: () -> Unit,
    onAdd: () -> Unit,
    onNotForMe: () -> Unit,
    onWhole: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().testTag("feedCard")) {
        // The player's own backdrop: the cover's colors, still (no Canvas loop on a card).
        if (!plain) ArtworkMeshBackdrop(rememberArtworkMesh(song.thumbnail), Modifier.fillMaxSize())
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onTap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Artwork(song.thumbnail, Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f), RoundedCornerShape(16.dp), size = 1080)
                if (paused && !failed) Box(
                    Modifier.size(64.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(PrismIcons.Play, tr(R.string.widget_play), tint = Color.White, modifier = Modifier.size(34.dp)) }
            }
            Spacer(Modifier.height(24.dp))
            Text(song.title, style = MaterialTheme.typography.headlineSmall, color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(
                song.artists.joinToString(", ") { it.name }, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
            if (failed) Text(
                tr(R.string.feed_failed), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium,
                color = scheme.error, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onLike, Modifier.testTag("feedLike")) {
                    Icon(
                        if (liked) PrismIcons.HeartFilled else PrismIcons.Heart, if (liked) tr(R.string.remove_from_liked) else tr(R.string.like),
                        tint = if (liked) scheme.primary else scheme.onSurface,
                    )
                }
                IconButton(onAdd) { Icon(PrismIcons.PlaylistAdd, tr(R.string.add_to_playlist), tint = scheme.onSurface) }
                IconButton(onNotForMe, Modifier.testTag("feedNotForMe")) { Icon(PrismIcons.ThumbDown, tr(R.string.not_for_me), tint = scheme.onSurface) }
            }
            Spacer(Modifier.height(12.dp))
            PrismButton(onWhole, Modifier.testTag("feedWhole")) {
                Icon(PrismIcons.Play, null, Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(tr(R.string.feed_play_whole))
            }
        }
    }
}
