package desktop.ui.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.RomanizeMode
import com.prism.music.ui.player.LyricsPanel
import com.prism.music.ui.player.LyricsProviderSheet
import com.prism.music.ui.player.LyricsState
import com.prism.music.ui.player.romanizeMode
import com.prism.music.ui.theme.LocalContainer
import desktop.ui.theme.PrismDesktopTheme
import com.prism.music.ui.theme.PrismIcons
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.data.prefs.LyricsBackground
import com.prism.music.ui.player.LyricsBackdrop
import com.prism.music.ui.player.lyricsPageBackground
import com.prism.music.ui.player.rememberFullArtworkBlur
import com.prism.music.ui.theme.LocalUi

internal sealed interface LyricsUiState {
    data object Loading : LyricsUiState
    data object Empty : LyricsUiState
    data class Ready(val lyrics: Lyrics) : LyricsUiState
}

/**
 * The playing song's lyrics, loaded once for the whole full player: the lyrics pane, the current line under the cover
 * and the full window view all read this one ([state] is the phone's LyricsState once they're found).
 */
class PlayerLyrics internal constructor(val song: Song?) {
    internal var ui by mutableStateOf<LyricsUiState>(if (song == null) LyricsUiState.Empty else LyricsUiState.Loading)
    /** The phone's lyrics state (null while loading or when there are none). */
    var state by mutableStateOf<LyricsState?>(null)
        internal set
    val lyrics: Lyrics? get() = (ui as? LyricsUiState.Ready)?.lyrics
}

/** Loads [song]'s lyrics through [lyricsLoader] off the UI thread (cancelled when the song changes). */
@Composable
fun rememberPlayerLyrics(song: Song?, lyricsLoader: LyricsLoader): PlayerLyrics {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val holder = remember(song?.id) { PlayerLyrics(song) }
    LaunchedEffect(song?.id, lyricsLoader) {
        if (song == null) { holder.ui = LyricsUiState.Empty; return@LaunchedEffect }
        holder.ui = LyricsUiState.Loading
        val loaded = lyricsLoader.load(song)
        if (loaded == null || loaded.lines.none { !it.isGap && it.text.isNotBlank() }) { holder.ui = LyricsUiState.Empty; return@LaunchedEffect }
        holder.state = LyricsState(container.lyrics, song, scope).apply { lyrics = loaded; source = loaded.source; loading = false }
        holder.ui = LyricsUiState.Ready(loaded)
    }
    return holder
}

/**
 * The lyrics in the full player: looked up off the UI thread through [lyricsLoader] (cancelled when the song changes),
 * then drawn by the phone's own renderer (the shared ui/player/PlayerLyrics.kt `LyricsPanel`, with LyricStyles.kt), so
 * Settings → Lyrics & Sing (style, colors, weight, size, spacing, focus blur, alignment, lines ahead, translation,
 * romanizing) draws here exactly as on the phone. Word-synced lines sweep word by word on the phone's lyric clock, which
 * only the sung line reads, so the other lines never redraw as the song plays; a click on a line seeks to it (through
 * the container's player, desktop.ui.shared.SharedDrawing). Needs [LocalContainer] (SharedDrawing provides it).
 *
 * Settings → Lyrics & Sing → Background: "As now" leaves the lyrics on the player's own background (as on a phone's wide
 * player); any other choice (plain dark, the blurred cover, the cover's color, your one or two colors, Bold card's color)
 * is drawn behind the lyrics column, in a card of the theme's corners, through the phone's own LyricsBackdrop, and Bold
 * card then draws its card look. "Lyrics source button" puts the phone's source button under the lines.
 */
@Composable
fun FullPlayerLyricsPane(
    song: Song?,
    playing: Boolean,
    lyricsLoader: LyricsLoader,
    modifier: Modifier = Modifier,
    /** Lyrics already being loaded for the player ([rememberPlayerLyrics]); null loads them here. */
    loaded: PlayerLyrics? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val container = LocalContainer.current

    val holder = loaded ?: rememberPlayerLyrics(song, lyricsLoader)
    val uiState = holder.ui

    val settings = PrismDesktopTheme.settings
    // Settings → Lyrics & Sing → Background (Bold card brings the cover's color when it is left as it is).
    val ground = settings.lyricsPageBackground()
    val grounded = ground != LyricsBackground.PLAYER
    Box(modifier = modifier.fillMaxSize()) {
        if (grounded && song != null) {
            val art = song.thumbnail
            val blurred = rememberFullArtworkBlur(art.takeIf { ground == LyricsBackground.BLUR || ground == LyricsBackground.CANVAS }, settings.player.blur)
            // desktop/picture: no canvas behind the lyrics while the song's video shows (it would decode unseen).
            val videoOn = desktop.video.LocalMusicVideos.current?.mode?.collectAsState()?.value == true
            LyricsBackdrop(
                ground, settings, art, blurred, canvas = desktop.canvas.LocalDesktopCanvas.current?.let { c ->
                    c.shown.collectAsState().value?.takeIf { c.following?.id == song.id && !videoOn }
                }, canvasSaved = false, isPlaying = playing,
                modifier = Modifier.matchParentSize().clip(shapes.card).testTag("lyrics_ground_${ground.name.lowercase()}"),
            )
        }
        Box(Modifier.fillMaxSize().then(if (grounded) Modifier.padding(horizontal = 18.dp, vertical = 14.dp) else Modifier)) {
        when (val current = uiState) {
            LyricsUiState.Loading -> Column(
                modifier = Modifier.align(Alignment.Center).testTag("lyrics_loading"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(color = colors.fullPlayerMuted, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                Text(text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_loading), style = MaterialTheme.typography.bodyMedium, color = colors.fullPlayerMuted)
            }

            LyricsUiState.Empty -> Box(modifier = Modifier.align(Alignment.Center).testTag("lyrics_empty"), contentAlignment = Alignment.Center) {
                Text(text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_none), style = MaterialTheme.typography.titleMedium, color = colors.fullPlayerMuted)
            }

            is LyricsUiState.Ready -> {
                val lyrics = current.lyrics
                val playingSong = song ?: return@Box
                val state = holder.state ?: return@Box
                var sourceSheet by remember(playingSong.id) { mutableStateOf(false) }
                val canRomanize = remember(lyrics) { DesktopRomanizer.canRomanize(lyrics.lines) }
                val mode = romanizeMode(playingSong.id)
                val overrides by container.romanizer.overrides.collectAsState()

                Column(Modifier.fillMaxSize()) {
                    LyricsPanel(
                        state = state,
                        isPlaying = playing,
                        controlsOpen = true,
                        onRevealControls = {},
                        onHideControls = {},
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag(if (lyrics.synced) "lyrics_synced" else "lyrics_plain"),
                        // With a background of their own behind them, the lines draw as on the phone's lyrics page (Bold card's card).
                        lyricsGround = grounded,
                        onChangeSource = { sourceSheet = true },
                    )
                    val sourceButton = settings.lyrics.sourceButton
                    if (canRomanize || sourceButton) Spacer(Modifier.height(10.dp))
                    if (canRomanize || sourceButton) Box(Modifier.fillMaxWidth()) {
                        // Settings → Lyrics & Sing → "Lyrics source button": the source at the lower left, as on the phone.
                        if (sourceButton) LyricsSourceButton(state, { sourceSheet = true }, Modifier.align(Alignment.CenterStart))
                        if (canRomanize) {
                        // The phone's per-song pick (its ⋯ menu): romanize this song or not, over Settings → Lyrics.
                        val on = mode != RomanizeMode.OFF
                        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.Center) {
                            Box(
                                modifier = Modifier
                                    .clip(shapes.pill)
                                    .then(
                                        if (on) Modifier.background(colors.fullPlayerButtonBg)
                                        else Modifier.border(1.dp, colors.fullPlayerOnBg.copy(alpha = 0.25f), shapes.pill),
                                    )
                                    .clickable { container.romanizer.overrides.value = overrides + (playingSong.id to !on) }
                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                                    .testTag("lyrics_romanize_toggle"),
                            ) {
                                Text(
                                    text = com.prism.music.tr(com.prism.music.R.string.d_lyrics_romanize),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (on) colors.fullPlayerButtonIcon else colors.fullPlayerOnBg.copy(alpha = 0.78f),
                                )
                            }
                        }
                        }
                    }
                }
                if (sourceSheet) LyricsProviderSheet(state) { sourceSheet = false }
                // A lyric card saved or copied (B33): said for a moment at the foot of the lyrics.
                val shared by com.prism.music.ui.player.LyricShare.done.collectAsState()
                LaunchedEffect(shared) { if (shared != null) { kotlinx.coroutines.delay(3_000); com.prism.music.ui.player.LyricShare.done.value = null } }
                shared?.let {
                    Text(
                        it, style = MaterialTheme.typography.labelMedium, color = colors.fullPlayerOnBg,
                        modifier = Modifier.align(Alignment.BottomCenter).clip(shapes.pill).background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 12.dp, vertical = 6.dp).testTag("lyric_share_done"),
                    )
                }
            }
        }
        }
    }
}

/**
 * The phone's lyrics source button (SingControls.kt `LyricsSourceButton`, 1.7.9): where the lyrics come from (and
 * "Karaoke" when the words are timed) as a glass button in the theme's button shape; a click opens the source sheet.
 */
@Composable
internal fun LyricsSourceButton(state: LyricsState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = LocalUi.current.button
    val lyrics = state.lyrics
    Row(
        modifier.height(36.dp).clip(shape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            .clickable(onClickLabel = tr(R.string.change_lyrics_source), onClick = onClick)
            .testTag("lyrics_source_button")
            .padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PrismIcons.Lyrics, null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                state.loading -> tr(R.string.looking_for_lyrics)
                lyrics == null -> tr(R.string.no_lyrics_found)
                else -> lyrics.source.displayLabel()
            },
            style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.85f),
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        if (lyrics?.wordSynced == true && !state.loading) Text(
            tr(R.string.karaoke).trimStart(), style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.55f),
            maxLines = 1, modifier = Modifier.padding(start = 5.dp),
        )
        Icon(PrismIcons.ChevronDown, null, Modifier.padding(start = 4.dp).size(14.dp), tint = Color.White.copy(alpha = 0.5f))
    }
}
