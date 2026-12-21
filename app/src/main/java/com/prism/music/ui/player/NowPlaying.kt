package com.prism.music.ui.player

import com.prism.music.tr
import com.prism.music.data.prefs.CanvasPrefs
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.data.prefs.PlayerPart
import com.prism.music.data.prefs.shows
import com.prism.music.data.prefs.showsMenuButton
import com.prism.music.data.prefs.drawsCover
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset as offsetConstraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.prism.music.R
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.model.Song
import com.prism.music.data.model.hiRes
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.player.PlayerInk.inked
import com.prism.music.ui.Routes
import com.prism.music.ui.components.keepsTouchRoom
import com.prism.music.ui.components.shareTarget
import com.prism.music.ui.components.tickWhileShown
import com.prism.music.ui.theme.LocalContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

private val THUMB_SIZE = 54.dp
private val HEADER_HEIGHT = 60.dp
private val ART_TITLE_GAP = 20.dp
private val DISMISS_STRIP = 32.dp
/** How far a swipe on the controls goes before it opens or closes the queue or the lyrics (#200), in pixels. */
private const val PANEL_SWIPE_PX = 90f
private val ART_BOX_TOP_PAD = 8.dp
/** Bottom padding of the player's cover+title box (#651: trimmed to balance the gap around the current lyric line). */
internal val ART_BOX_BOTTOM_PAD = 10.dp
internal val ART_BOX_BOTTOM_PAD_ROOMY = 8.dp
/** How far the title may drop below the cover toward the scrubber, when the screen has room to spare. */
private val TITLE_DROP_MAX = 24.dp
/** Width of one circle button beside the title, the gap between buttons, and the gap after the title. */
private val TITLE_GLYPH_SIZE = 40.dp
private val TITLE_GLYPH_GAP = 8.dp
private val TITLE_BUTTONS_LEAD = 10.dp
/** Gap between the 36 dp [VideoChip]s: 36 + 12 = 48 dp pitch so every button keeps a full 48 dp touch width (C47). */
internal val VIDEO_CHIP_GAP = 12.dp

/** Lifts the collapsed player header above the lyrics/queue/stats panel below it so scrolled items don't clip its 48 dp touch targets (C47). */
internal fun collapsedHeaderModifier(collapsed: Boolean): Modifier =
    if (collapsed) Modifier.keepsTouchRoom() else Modifier

/** Exact width taken by the header buttons shown beside the title, so a centred title balances against it. */
internal fun titleHeaderButtonsWidth(count: Int): Dp =
    if (count <= 0) 0.dp else TITLE_BUTTONS_LEAD + TITLE_GLYPH_SIZE * count + TITLE_GLYPH_GAP * (count - 1)
/** The space under each part of the deck when another follows it (as the deck was laid out before it could be arranged). */
private val DECK_GAP_AFTER = mapOf(
    com.prism.music.data.prefs.DeckPart.STRIP to 0.dp, com.prism.music.data.prefs.DeckPart.SCRUBBER to 8.dp,
    com.prism.music.data.prefs.DeckPart.TRANSPORT to 12.dp, com.prism.music.data.prefs.DeckPart.VOLUME to 6.dp,
    com.prism.music.data.prefs.DeckPart.BUTTONS to 10.dp,
)
private const val HERO_FADE = 0.42f
/** #293: "More room for the picture": the last quarter fades, not the last ~two fifths. */
private const val HERO_FADE_ROOMY = 0.24f

/** The deck's parts as they show, the gap after each one but the last, and room added under the last one. */
internal class DeckSpacing(val parts: List<com.prism.music.data.prefs.DeckPart>, val gaps: List<Dp>, val below: Dp)

/**
 * #329: the deck laid out from [shown] (its parts in the listener's order, the ones hidden from the player left out
 * already). A hidden volume bar leaves no hole of its own any more (its blank room sat between the controls and the
 * buttons row, so the gaps looked uneven): its room, kept so the controls and the cover above stay where they were
 * (1.6.5), is shared evenly between the gaps. [small]: Small over the lyrics or the queue, tight as before.
 * [tight] (#293): over a full-bleed picture that wants the room: a hidden volume bar keeps none, and the gaps are halved.
 * #361: the current lyric moved anywhere but over the progress bar sits midway between its neighbours.
 */
internal fun deckSpacing(shown: List<com.prism.music.data.prefs.DeckPart>, volumeShown: Boolean, small: Boolean, tight: Boolean = false): DeckSpacing {
    val volume = com.prism.music.data.prefs.DeckPart.VOLUME
    if (small) return DeckSpacing(shown, List((shown.size - 1).coerceAtLeast(0)) { 2.dp }, 0.dp)
    val hiddenVolume = !volumeShown && volume in shown
    val parts = if (hiddenVolume) shown - volume else shown
    if (tight) return DeckSpacing(parts, stripBalanced(parts, parts.dropLast(1).map { (DECK_GAP_AFTER[it] ?: 8.dp) / 2 }), 0.dp)
    // The room it had: the bar's own, and the gap under it when something followed.
    val spare = if (!hiddenVolume) 0.dp else VOLUME_ROW_HEIGHT + if (shown.last() != volume) DECK_GAP_AFTER.getValue(volume) else 0.dp
    val gaps = parts.dropLast(1).map { DECK_GAP_AFTER[it] ?: 8.dp }
    if (gaps.isEmpty()) return DeckSpacing(parts, gaps, spare)
    return DeckSpacing(parts, stripBalanced(parts, gaps.map { it + spare / gaps.size }), 0.dp)
}

/** Whether the current lyric at [index] of [parts] is in its first place, right over the progress bar, where it hugs the bar. */
internal fun stripOverScrubber(parts: List<com.prism.music.data.prefs.DeckPart>, index: Int): Boolean =
    parts.getOrNull(index + 1) == com.prism.music.data.prefs.DeckPart.SCRUBBER

/**
 * #361: [gaps] with the current lyric's two shared out evenly. Its own gap is none, to hug the progress bar beneath it, so
 * moved above anything else it stayed against that (1.8.1.1's shared-out room moved it further down still). The deck's
 * height stays the same, so nothing else moves.
 */
private fun stripBalanced(parts: List<com.prism.music.data.prefs.DeckPart>, gaps: List<Dp>): List<Dp> {
    val at = parts.indexOf(com.prism.music.data.prefs.DeckPart.STRIP)
    if (at !in 1 until parts.lastIndex || stripOverScrubber(parts, at)) return gaps
    val even = (gaps[at - 1] + gaps[at]) / 2
    return gaps.toMutableList().also { it[at - 1] = even; it[at] = even }
}

/**
 * Whether the full-bleed cover is up: in full-bleed mode, once there's a picture to show, this song's or (#244) the
 * last one's while this one loads, or an animated cover.
 */
/** I336 (#831): whether the loop gets the edge-to-edge banner though the cover isn't edge to edge: asked for, not Full screen, a loop at hand. */
internal fun canvasEdgeBanner(edgeCover: Boolean, fills: Boolean, hasLoop: Boolean): Boolean = edgeCover && !fills && hasLoop

internal fun heroTarget(heroMode: Boolean, picture: Boolean, canvas: Boolean): Boolean = heroMode && (picture || canvas)

/**
 * The last song's picture stays under the new one only while that one loads (#244). A song whose own picture can't be
 * had (no address, or it failed) drops it: it stayed for the whole song, another artist's cover on this one (owner,
 * 2026-11-13: The Beatles' cover on a Memphis May Fire song).
 */
internal const val COVER_RETRIES = 3
internal const val COVER_RETRY_MS = 2_000L

internal fun <T> lastPictureWhile(last: T?, newFailed: Boolean): T? = if (newFailed) null else last

/**
 * #250: the player draws the band behind the navigation buttons itself on Android 15 and later ([sdk] 35+), where a
 * window's navigation bar color is ignored for apps targeting 35+; below that the window's color is the band.
 */
internal fun drawsNavBand(sdk: Int, on: Boolean): Boolean = on && sdk >= 35

/** The band's color: dark under the player, light over its White background (as the window's color below Android 15). */
internal fun navBandColor(light: Boolean): Color = if (light) Color(0x80F2F2F4) else Color(0x801B1B1B)

/**
 * The band behind three-button navigation (#250, Android 15+): as tall as the buttons' bar, from the tappable-element
 * insets, which are zero with gesture navigation (its handle isn't tappable), so there's no band there.
 */
@Composable
private fun PlayerNavBand(light: Boolean, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val buttons = WindowInsets.tappableElement.getBottom(density)
    if (buttons <= 0) return
    Box(modifier.fillMaxWidth().height(with(density) { buttons.toDp() }).background(navBandColor(light)).testTag("playerNavBand"))
}

/**
 * The cover's size: a little smaller while paused when asked, unless the listener chose Reduce motion themselves. A
 * Full width cover ([fullWidth]) stays edge to edge (#276: it shrank away from the screen's sides).
 */
internal fun pausedCoverScale(playing: Boolean, shrinkWhenPaused: Boolean, ownReduceMotion: Boolean, fullWidth: Boolean = false): Float =
    if (playing || !shrinkWhenPaused || ownReduceMotion || fullWidth) 1f else 0.86f

/**
 * A long title and artist scroll (Settings' "Scroll long titles") only while the song plays, with the player open and
 * nothing over it: paused, the player draws nothing (1.8.8.5 check, C25: the A16's paused player drew 58 frames a second,
 * the artist line among them). A paused long name ends in "…" and scrolls again on play.
 */
internal fun playerTitleScrolls(open: Boolean, covered: Boolean, setting: Boolean, playing: Boolean): Boolean =
    open && !covered && setting && playing

/**
 * The player's cover, [width] by [height], in a box [maxWidth] by [maxHeight] (the player's side margins [extra] wide
 * each, which Large and Full width reach into). It's square as big as the box lets it be; a Full width cover ([full])
 * always meets the screen's sides (#276: on most phones the player is too short for a square that wide, so Full kept the
 * margins in the Standard layout, looking just like Large), its top and bottom then cropped a little instead.
 */
internal fun coverBox(
    maxWidth: Dp, maxHeight: Dp, extra: Dp, full: Boolean, titleRoom: Dp = ART_TITLE_GAP + HEADER_HEIGHT, least: Dp = THUMB_SIZE,
    /** I291 (#809): in a [WindowLayout.compact] window the cover is at most this tall, and left out when what's left is under [COMPACT_COVER_LEAST]. */
    compactMax: Dp? = null,
): Pair<Dp, Dp> {
    val across = maxWidth + extra * 2
    if (compactMax != null) {
        val room = minOf(across, maxHeight - titleRoom, compactMax)
        if (room < COMPACT_COVER_LEAST) return 0.dp to 0.dp
        return (if (full) maxOf(room, across) else room) to room
    }
    val side = minOf(across, maxHeight - titleRoom).coerceAtLeast(least)
    return (if (full) maxOf(side, across) else side) to side
}

/** The smallest cover worth drawing in a compact window; with less room than this the title keeps it and the cover steps aside. */
internal val COMPACT_COVER_LEAST = 56.dp
/** A compact window's cover takes at most this share of the window's height (I291). */
internal const val COMPACT_COVER_SHARE = 0.45f
private val COMPACT_DISMISS_STRIP = 24.dp
private val COMPACT_ART_TITLE_GAP = 8.dp
private val COMPACT_ART_BOX_PAD = 4.dp

/**
 * [width] by [height] (a square when they're the same); it may be wider than the slot (a Large / Full width cover
 * reaches into the side margins). Taller than the slot, both sides give up the same.
 */
private fun Modifier.measuredBox(width: () -> Dp, height: () -> Dp): Modifier = layout { measurable, constraints ->
    val wanted = height().roundToPx()
    val h = wanted.coerceAtMost(constraints.maxHeight)
    val w = (width().roundToPx() - (wanted - h)).coerceAtLeast(0)
    val p = measurable.measure(Constraints.fixed(w, h))
    layout(minOf(p.width, constraints.maxWidth), p.height) { p.placeRelative(0, 0) }
}

@Composable
fun rememberPosition(fast: Boolean, hold: Boolean = false): Long = rememberPositionState(fast, hold).value

/**
 * The playhead as state, refreshed four times a second ([fast]: about 16). Read it where it's drawn (a draw block,
 * `graphicsLayer`) and only that redraws as the song plays, rather than everything around it recomposing (1.7.4: the
 * mini player, glass and all, was rebuilt four times a second over every screen).
 */
@Composable
fun rememberPositionState(fast: Boolean, hold: Boolean = false): androidx.compose.runtime.State<Long> {
    val pc = LocalContainer.current.player
    val pos = remember { mutableLongStateOf(pc.position) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // [hold]: hidden under a sheet, the player isn't recomposed four times a second for a clock nobody sees; nor while
    // Prism is out of sight (the screen off, another app in front).
    // Q0 (1.8.8.5): the song shown's own place, the chosen song's during a skip-blend ([PlayerConnection.shownPosition]).
    val mix = LocalContainer.current.mixState
    LaunchedEffect(fast, hold, lifecycle) {
        pos.longValue = pc.shownPosition
        if (!hold) kotlinx.coroutines.coroutineScope {
            // 1.8.8.5 check (#7): the title and length change the moment a skip-blend picks the next song, so the place
            // is read again then too, not up to 250 ms later (the old song's time showed under the new title).
            launch {
                kotlinx.coroutines.flow.combine(pc.currentSong, mix.blend) { song, blend -> shownSongKey(song?.id, blend?.toId) }
                    .distinctUntilChanged().drop(1).collect { pos.longValue = pc.shownPosition }
            }
            lifecycle.tickWhileShown(if (fast) 60 else 250) { pos.longValue = pc.shownPosition }
        }
    }
    return pos
}

/** Which song the player shows: during a skip-blend the chosen one, else the one playing. A change re-reads the place. */
internal fun shownSongKey(currentId: String?, blendToId: String?): String? = blendToId ?: currentId


/**
 * Now Playing, modelled on BitChord v1.7 (itself after Apple Music): artwork
 * that shrinks while paused, a hairline scrubber, oversized transport glyphs, a
 * volume capsule, and lyrics / Song·Video / queue along the bottom. Lyrics and
 * the queue live inside the player; the sleeve collapses into a header for them.
 */
@Composable
fun NowPlayingScreen(onCollapse: () -> Unit) {
    val c = LocalContainer.current
    val pc = c.player
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val view = LocalView.current
    val settings by c.settings.flow.collectAsState()
    val playing = pc.currentSong.collectAsState().value ?: return
    // 1.8.8 "Blend when I skip": the chosen song is shown at once (its cover, title and loop) while the one heard fades out;
    // the main player, and with it the lyrics, moves to it as the fade ends. Read through derivedStateOf: the blend's
    // progress changes every few ms and the screen isn't recomposed for that.
    val blendState = c.mixState.blend.collectAsState()
    val skippingTo by remember(playing.id) { derivedStateOf { skipShownId(playing.id, blendState.value) } }
    val song = remember(playing, skippingTo) { skippingTo?.let { id -> pc.queue.value.firstOrNull { it.song.id == id }?.song } ?: playing }
    val isPlaying by pc.isPlaying.collectAsState()
    val buffering by pc.buffering.collectAsState()
    val videoMode by pc.videoMode.collectAsState()
    val videoAvailable by pc.videoAvailable.collectAsState()
    val hasNext by pc.hasNext.collectAsState()
    val hasPrevious by pc.hasPrevious.collectAsState()
    val liked by c.library.likedIds.collectAsState()

    // #280: "Reopen on the last page". Nothing's read or written with it off.
    val pageMemory = remember(settings.behavior.playerRemembersPage) { if (settings.behavior.playerRemembersPage) PlayerPageMemory(view.context) else null }
    val opensOn = remember { pageMemory?.opensOn(playing.isEpisode) ?: PlayerPage.COVER }
    // Opened on a page, its controls start as opening that page would start them ("Full screen" hides them).
    val openPanelControls = opensOn == PlayerPage.COVER || settings.view.panelPlayer != com.prism.music.data.prefs.PanelPlayer.HIDDEN
    var lyricsOpen by rememberSaveable { mutableStateOf(opensOn == PlayerPage.LYRICS) }
    var queueOpen by rememberSaveable { mutableStateOf(opensOn == PlayerPage.QUEUE) }
    var lyricsControlsOpen by remember { mutableStateOf(openPanelControls) }
    var queueControlsOpen by remember { mutableStateOf(openPanelControls) }
    var showProviders by remember { mutableStateOf(false) }
    var statsOpen by rememberSaveable { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showTiming by remember { mutableStateOf(false) }
    var showSyncLyrics by remember { mutableStateOf(false) }
    var syncStartOnAdjust by remember { mutableStateOf(false) }
    var showShareLrclib by remember { mutableStateOf(false) }
    var showSing by remember { mutableStateOf(false) }
    // Opened from the player's own buttons (1.7.4): where the sound goes, a playlist to add to, sharing.
    var showOutputs by remember { mutableStateOf(false) }
    var showPlaylists by remember { mutableStateOf(false) }
    var showShare by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var fullscreenVideo by rememberSaveable { mutableStateOf(false) }
    var videoFill by rememberSaveable { mutableStateOf(true) }

    // A sheet over the player (⋯, lyrics source, sleep timer): what moves underneath it every frame (the animated
    // cover, the word sweep, the title marquee) holds still, since both windows draw on the same thread and dragging
    // the sheet stuttered. The timing sheet isn't counted: the lyrics are what's being lined up there.
    val covered = showActions || showProviders || showSleep || showSing || showOutputs || showPlaylists || showShare || showSpeed || showSyncLyrics || showShareLrclib
    // Where the lyrics are on show (the lyrics view, immersive mode, the source sheet): with "Lyrics on mobile data"
    // off, that's when they're looked up on mobile data (#95).
    // Settings → Player → Layout (1.7.4); a wide player (tablet, landscape) keeps its own.
    val wideNow = com.prism.music.ui.theme.LocalWindowLayout.current.let { it.twoPanePlayer || it.shortLandscape || it.tabletop }
    val layout = if (wideNow) com.prism.music.data.prefs.PlayerLayout.STANDARD else settings.player.layout
    // Q0 (1.8.8.5): the lyrics of the song shown, asked for at a skip-blend's press, so the lyric line never shows the
    // song fading out under the chosen one's cover; the time they follow is the shown song's too ([rememberPositionState]).
    val lyricsState = rememberLyricsState(song, opened = lyricsOpen || settings.immersivePlayer || (settings.lyrics.onVideos && videoMode) || showProviders || layout == com.prism.music.data.prefs.PlayerLayout.LYRICS)
    // With the lyrics in, the best part can start where a line does (or come from the chorus, without a heat curve).
    LaunchedEffect(song.id, lyricsState.lyrics) { if (lyricsState.lyrics?.synced == true) c.bestParts.refine(song) }
    // The playhead is read only where it's shown (the scrubber), so the player isn't recomposed as the song plays.
    val position = rememberPositionState(fast = false, hold = covered)
    val pastStart by remember { derivedStateOf { position.value > 3000 } }
    val volume = rememberPlayerVolume()
    val scope = rememberCoroutineScope()
    // A wide window (tablet, foldable, phone on its side) shows the cover and controls beside lyrics / the queue.
    val window = com.prism.music.ui.theme.LocalWindowLayout.current
    val wide = window.twoPanePlayer || window.shortLandscape || window.tabletop
    // I291 (#809): a small upright window (a Razr's cover screen): the same column in less room, see [WindowLayout.compact].
    val compact = window.compact && !wide
    val compactTight = compact && window.compactTight
    val dismissStrip = if (compact) COMPACT_DISMISS_STRIP else DISMISS_STRIP
    val artTitleGap = if (compact) COMPACT_ART_TITLE_GAP else ART_TITLE_GAP
    // A wide player has its own panes, always showing one of them: only a phone's page is remembered.
    LaunchedEffect(lyricsOpen, queueOpen, pageMemory, wide) { if (!wide) pageMemory?.keep(PlayerPage.of(lyricsOpen, queueOpen)) }

    // The player is always dark, so it owns light system-bar icons, and the navigation bar's scrim (three-button
    // navigation) is a dark one: in light mode a light grey strip sat under the player.
    // Player → Show on the player → "Band behind the navigation buttons" (#250, 1.7.9.1): off, the player shows through.
    val navBand = settings.player.navBand
    DisposableEffect(navBand) {
        val window = (view.context as? Activity)?.window
        val ctl = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = ctl?.isAppearanceLightStatusBars
        val previousNav = ctl?.isAppearanceLightNavigationBars
        ctl?.isAppearanceLightStatusBars = false
        ctl?.isAppearanceLightNavigationBars = false
        @Suppress("DEPRECATION")
        val previousNavColor = window?.navigationBarColor
        @Suppress("DEPRECATION")
        window?.navigationBarColor = if (navBand) android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b) else android.graphics.Color.TRANSPARENT
        // Android's own scrim behind three buttons (10+) would put a band back. On 15+ the color above isn't drawn (edge to
        // edge is enforced) and the player draws its band itself ([PlayerNavBand]), so the system's scrim stays off there.
        val previousEnforced = if (android.os.Build.VERSION.SDK_INT >= 29) window?.isNavigationBarContrastEnforced else null
        if (android.os.Build.VERSION.SDK_INT >= 29 && (!navBand || android.os.Build.VERSION.SDK_INT >= 35)) window?.isNavigationBarContrastEnforced = false
        onDispose {
            if (previous != null) ctl.isAppearanceLightStatusBars = previous
            if (previousNav != null) ctl.isAppearanceLightNavigationBars = previousNav
            @Suppress("DEPRECATION")
            if (previousNavColor != null) window.navigationBarColor = previousNavColor
            if (android.os.Build.VERSION.SDK_INT >= 29 && previousEnforced != null) window?.isNavigationBarContrastEnforced = previousEnforced
        }
    }
    // Lyrics on screen keep it awake (a wide player shows them unless its other pane is picked), and so does a music
    // video while it plays (GitHub #169: the screen went off mid-video).
    val lyricsInView = lyricsOpen || (wide && !queueOpen && !statsOpen)
    val awake = lyricsInView || (videoMode && isPlaying)
    DisposableEffect(awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }
    // #484: "Keep the screen on in the player": the window's flag, held by name while the full player is open (this
    // screen is only there while it is) and music plays.
    com.prism.music.ui.KeepScreenOnWhile(playerKeepsScreenOn(settings.behavior.playerScreenOn, playerOpen = true, playing = isPlaying), PLAYER_SCREEN_ON_HOLD)

    // Settings → Player → "Lyrics and the queue" (#193, #197): the controls hide after a moment (as before), always stay,
    // or start hidden so the lyrics and the queue get the whole screen (a tap or a swipe up brings them).
    val panelPlayer = settings.view.panelPlayer
    // Small (#230): they stay too, in less room.
    val controlsStay = panelPlayer == com.prism.music.data.prefs.PanelPlayer.ALWAYS || panelPlayer == com.prism.music.data.prefs.PanelPlayer.SMALL
    val controlsAtOpen = panelPlayer != com.prism.music.data.prefs.PanelPlayer.HIDDEN
    val openLyrics = { lyricsControlsOpen = controlsAtOpen; lyricsOpen = true; queueOpen = false; statsOpen = false }
    val closeLyrics = { lyricsControlsOpen = false; lyricsOpen = false }
    // #215: a recognized song played opens on its lyrics (taken once, by that song).
    LaunchedEffect(PlayerAsks.lyricsFor, playing.id) {
        if (PlayerAsks.lyricsFor == playing.id) { PlayerAsks.lyricsFor = null; openLyrics() }
    }
    val toggleQueue = {
        val opening = !queueOpen
        queueOpen = opening
        if (opening) { closeLyrics(); statsOpen = false; queueControlsOpen = controlsAtOpen }
    }
    val toggleStats = {
        val opening = !statsOpen
        statsOpen = opening
        if (opening) { closeLyrics(); queueOpen = false }
    }
    // Sing's controls up over the lyrics: the deck stays (it holds them), and comes back when they're opened.
    val singing by c.sing.on.collectAsState()
    // Sing's button held as a slider (1.7.8, V): the deck stays up while it's in use.
    val singControls = singing && SingUi.holding
    LaunchedEffect(singControls) { if (singControls) lyricsControlsOpen = true }
    // 1.9.0 Karaoke (preview): Sing's score is part of the deck, and the microphone only listens while it's on screen, so
    // the deck stays up while the score runs (else it went after 5 s and the scoring with it).
    // Read only with "Score my singing" on, so the score's machinery isn't made for everyone else.
    val karaokeScoring = settings.lyrics.singScore && c.karaoke.state.collectAsState().value is com.prism.music.playback.karaoke.Karaoke.State.Scoring
    LaunchedEffect(lyricsOpen, lyricsControlsOpen, volume.dragging, singControls, controlsStay, karaokeScoring) {
        if (lyricsDeckHides(lyricsOpen, lyricsControlsOpen, volume.dragging, singControls, controlsStay, karaokeScoring)) { delay(5000); lyricsControlsOpen = false }
    }
    // Cover layout: a tap on the cover brings the controls up; they go again after a few seconds of music.
    var coverDeck by remember { mutableStateOf(false) }
    // A playing music video does the same when "Controls hide over videos" is on (#166): they show as the video starts,
    // go after a few seconds, and a tap on the video brings them; they stay away from song to song.
    val videoHidesDeck = settings.view.videoControlsHide && videoMode
    val deckOnTap = layout == com.prism.music.data.prefs.PlayerLayout.COVER || videoHidesDeck
    LaunchedEffect(videoHidesDeck) { if (videoHidesDeck) coverDeck = true }
    LaunchedEffect(coverDeck, isPlaying, volume.dragging, deckOnTap) {
        if (coverDeck && isPlaying && !volume.dragging && deckOnTap) { delay(5000); coverDeck = false }
    }
    // #293: "Video buttons wait for a tap": shown by a tap on the video, gone again after a moment.
    var videoChips by remember { mutableStateOf(false) }
    LaunchedEffect(videoChips) { if (videoChips) { delay(5000); videoChips = false } }
    // Lyrics layout: each song opens on its lyrics once they're in (a song without any stays on the cover).
    val hasLyrics = lyricsState.lyrics != null
    if (com.prism.music.ui.tour.TourAnchors.running) com.prism.music.ui.tour.TourSignals.Player(lyricsOpen, lyricsState.forTour) // the coach (1.8.8)
    LaunchedEffect(playing.id, hasLyrics, layout) {
        if (layout == com.prism.music.data.prefs.PlayerLayout.LYRICS && hasLyrics && !queueOpen && !statsOpen && !lyricsOpen) openLyrics()
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Sideways, a video fills the screen; its exit (or Back) keeps it in the player instead, until the phone turns upright
    // (#245: on a Fold held sideways it went straight back to full screen, no way out but turning it). #422 (1.8.8.5): that
    // choice is no longer forgotten with each video, and "Videos go full screen when sideways" off never fills it by itself.
    LaunchedEffect(landscape) { SidewaysVideo.stayInPlayer = SidewaysVideo.keeps(SidewaysVideo.stayInPlayer, landscape) }
    val sidewaysFull = SidewaysVideo.fills(landscape, settings.behavior.sidewaysVideoFull, SidewaysVideo.stayInPlayer)
    fun leaveFullscreenVideo() {
        fullscreenVideo = false
        SidewaysVideo.stayInPlayer = SidewaysVideo.afterLeaving(SidewaysVideo.stayInPlayer, landscape)
    }
    // How far the player has been pulled down (px). Closing slides it the rest of the way, from wherever it is, the same
    // way for Back and for a swipe (#26: a swipe used to hand over to a different exit animation part-way down).
    val dismiss = remember { Animatable(0f) }
    val screenPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    var closing by remember { mutableStateOf(false) }
    fun slideClosed() {
        if (closing) return
        closing = true
        // #223: the cover flies back from where it is, and the player fades around it, instead of sliding away.
        if (CoverFlight.returnsWith(settings.view.coverFlight, settings.view.coverFlightBack, settings.reduceMotion) && CoverFlight.canReturn()) {
            onCollapse()
            // Opened again while it fades, this is the same player still: it has to be able to close again.
            scope.launch { delay(CoverFlight.FLIGHT_MS + 100L); closing = false }
            return
        }
        scope.launch {
            dismiss.animateTo(screenPx, tween(if (settings.reduceMotion) 240 else 340, easing = FastOutSlowInEasing))
            onCollapse()
        }
    }
    // Pulled down (or sliding closed), the page under the player shows again: its backgrounds move again.
    val cover = com.prism.music.ui.components.LocalPlayerCover.current
    LaunchedEffect(cover) { snapshotFlow { dismiss.value > 0f || closing }.collect { cover.pulled = it } }
    DisposableEffect(cover) { onDispose { cover.pulled = false } }
    // Opened again before it had gone, this is the same player still, pulled down or slid away: it comes back to its place,
    // and can close again. (While it leaves it stays where it is: the cover flies back from there.)
    LaunchedEffect(cover) {
        snapshotFlow { cover.leaving }.collect { leaving ->
            if (!leaving && (closing || dismiss.value != 0f)) {
                closing = false
                dismiss.animateTo(0f, spring())
            }
        }
    }
    BackHandler {
        when {
            fullscreenVideo || (videoMode && sidewaysFull) -> leaveFullscreenVideo()
            // A wide player always shows its lyrics pane: "open" (left from portrait) isn't something Back undoes there.
            // #280: with "Reopen on the last page", Back leaves the player on that page: stepping back to the cover first
            // would make the cover the last page every time.
            lyricsOpen && !wide -> if (pageMemory != null) slideClosed() else closeLyrics()
            queueOpen -> if (pageMemory != null && !wide) slideClosed() else queueOpen = false
            statsOpen -> statsOpen = false
            else -> slideClosed()
        }
    }
    // Picture-in-picture: a music video playing here floats over other apps when the listener
    // leaves Prism (or taps the PiP button); the window then shows just the video.
    val inPip = LocalPip.current
    val activity = view.context as? com.prism.music.MainActivity
    DisposableEffect(videoMode, isPlaying, activity) {
        val size = pc.player?.videoSize
        activity?.setPipEligible(
            videoMode && isPlaying,
            ((size?.width ?: 0) * (size?.pixelWidthHeightRatio ?: 1f)).toInt(), size?.height ?: 0,
        )
        onDispose { activity?.setPipEligible(false) }
    }
    if (videoMode && (fullscreenVideo || sidewaysFull || inPip)) {
        FullscreenVideo(
            playing, forceLandscape = fullscreenVideo && !inPip, pip = inPip, onExit = { leaveFullscreenVideo() },
            lyricsState = lyricsState, onOpenLyrics = { leaveFullscreenVideo(); openLyrics() },
        )
        return
    }

    // ---------------------------------------------------------------- Motion
    val collapse = animateFloatAsState(if (lyricsOpen || queueOpen || statsOpen) 1f else 0f, tween(UpNextPillMotion.SIZE_MS, easing = FastOutSlowInEasing), label = "collapse")
    val p: () -> Float = { collapse.value }
    val collapsePastHalf = collapse.value >= 0.5f
    // Settings → Player → What's on the player (1.8.0): a hidden part leaves the player; the cover, title and buttons come
    // back in the header over the lyrics and the queue, where they say which song it is.
    val inHeader = { part: PlayerPart -> settings.shows(part) || collapsePastHalf }
    val panelsSettled = collapse.value >= 1f
    val panelFade by animateFloatAsState(if (panelsSettled) 1f else 0f, tween(200, easing = FastOutSlowInEasing), label = "panelFade")
    // The listener's own Reduce motion, not Performance mode's (Reddit, 1.7.9.3: Performance mode turns Reduce motion on,
    // which took the shrink away too; it's one scale of one layer, nothing to save).
    val ownReduceMotion = c.settings.stored.collectAsState().value.reduceMotion
    val artScale by animateFloatAsState(
        pausedCoverScale(isPlaying, settings.artShrinkOnPause, ownReduceMotion, fullWidth = settings.coverSize == com.prism.music.data.prefs.CoverSize.FULL),
        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "artScale",
    )
    val swipe = remember { Animatable(0f) }
    val haptics = com.prism.music.ui.theme.rememberHaptics()
    var seekFlash by remember { mutableStateOf<SeekFlash?>(null) }
    // The label outlasts the chain window by a double tap's wait: a third tap lands that much after its press (I37).
    LaunchedEffect(seekFlash?.at) { if (seekFlash != null) { delay(SEEK_LABEL_MS); seekFlash = null } }

    // ---------------------------------------------------------------- Canvas
    val metered = remember { context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true }
    val savedCanvases by c.canvas.saved.collectAsState()
    val canvasSaved = savedCanvases.has(song.id, com.prism.music.data.canvas.CanvasRepository.albumKey(song))
    val canvasPrefs = settings.behavior.canvas
    // The song's two switches in the ⋯ menu: its animated cover off, its loop from the video off. One leaves the other.
    val coverHidden = song.id in c.canvas.hidden.collectAsState().value
    val loopHidden = song.id in c.canvas.hiddenLoops.collectAsState().value
    // 1.8.7.6, "Spotify's canvas first": Spotify's loop takes the animated cover's place. It is fetched only where Canvas's
    // loops may be ("Use mobile data" in Canvas's sheet, Data saver), and the song's "Animated cover" switch hides it too.
    val spotifyCanvas = c.canvas.spotifyAsked()
    val spotifyNet = com.prism.music.data.canvas.canvasNetworkAllowed(settings, metered)
    // The song's "Spotify canvas" switch, apart from its "Animated cover" (owner, 2026-11-16).
    val spotifyHidden = song.id in c.canvas.hiddenSpotify.collectAsState().value
    val coverWanted = com.prism.music.data.canvas.canvasCoverWanted(settings, coverHidden, spotify = spotifyCanvas, spotifyHidden = spotifyHidden)
    val cachedCanvas = if (coverWanted) c.canvas.cached(song, spotifyOk = spotifyNet && !spotifyHidden, prismOk = !coverHidden) else null
    val songCanvas = rememberSongCanvas(
        song.id, cachedCanvas, song.album?.title, settings.behavior.canvas.enabled,
        canvasPrefs.covers, canvasPrefs.useVideos, canvasPrefs.videoFirst, canvasPrefs.lighter, settings.behavior.canvas.fillsBackground,
        spotifyCanvas,
        // The song's own choices from the ⋯ menu (another part, "Use:", "Not this video"): looked at again.
        c.canvasClips.changes.collectAsState().value,
        coverHidden, loopHidden, spotifyHidden,
    ) { shown, show ->
        // 1.8.7.6: Spotify's canvas plays with Prism's own Canvas off too (its own switch alone decides it).
        if (!settings.behavior.canvas.enabled && !spotifyCanvas) { show(null); return@rememberSongCanvas }
        // Loops from music videos only while Canvas itself is on (both of Prism's switches off keeps their flags).
        val useVideos = settings.behavior.canvas.enabled && canvasPrefs.useVideos
        // 1.8.7: the wait for the loop, step by step, from here to its first frame drawn ([CanvasTimes]).
        val loopWait = if (useVideos && !loopHidden && com.prism.music.data.canvas.ClipGate.isSong(song)) c.canvasClips.times.asked(song.id) else null
        // 1.8.6: the song's music video is looked up meanwhile (no video is fetched by this), so a song without an
        // animated cover doesn't wait for that answer first: three seconds less before a new song's loop shows.
        if (useVideos && !loopHidden && com.prism.music.data.canvas.ClipGate.isSong(song)) launch {
            runCatching {
                c.canvasClips.findAhead(song, com.prism.music.data.canvas.canvasHeight(settings), allowed = {
                    com.prism.music.data.canvas.canvasNetworkAllowed(settings, context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true)
                }, run = loopWait)
            }
        }
        // Saved clips play from the phone, so mobile data doesn't matter for them.
        val coverAllowed = !(metered && (!settings.behavior.canvas.onCellular || settings.dataSaver)) || c.canvas.isSaved(song)
        val isSong = com.prism.music.data.canvas.ClipGate.isSong(song)
        val choice = if (useVideos) c.canvasClips.choice(song.id) else null
        // 1.8.7: where the video comes first anyway, its loop is asked for beside the cover's lookup, not after it.
        // 1.8.7.6: while Spotify's canvas is tried for the song, only the song's own choice puts its video first.
        val loopFirst = useVideos && com.prism.music.data.canvas.playerLoopFirst(settings, metered, choice, loopHidden, isSong, spotifyTried = spotifyCanvas && spotifyNet && !spotifyHidden)
        // The animated cover only when it may play ([canvasCoverWanted]), Spotify's canvas first in its place (1.8.7.6),
        // and Spotify's loop shown when it comes even after Prism carried on ([playerCanvas]).
        com.prism.music.data.canvas.playerCanvas(
            settings, song, c.canvas, coverHidden = coverHidden, metered = metered, coverAllowed = coverAllowed, loopFirst = loopFirst,
            // 1.8.6: a loop from the song's music video, where the song has no animated cover or the listener put the
            // video first (the setting, or "Use:" for this song). It is only asked for when it is the one that would show:
            // [canvasWant], the rule the next-song preparation, downloads and diagnostics share.
            loop = { hasCover, spotifys ->
                if (!useVideos) null else {
                    val want = com.prism.music.data.canvas.canvasWant(if (spotifys) com.prism.music.data.canvas.spotifyBeforeVideo(settings) else settings, metered, hasCover = hasCover, songChoice = choice, hidden = loopHidden, isSong = isSong)
                    if (want.video) c.canvasClips.artworkFor(song, want.height, saved = c.canvas.isSaved(song), allowed = {
                        val onData = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
                        com.prism.music.data.canvas.canvasNetworkAllowed(settings, onData)
                    }, run = loopWait)
                    else { loopWait?.endNotAsked(want.notAsked?.text); null }
                }
            },
            shown = shown,
            show = show,
            spotifyHidden = spotifyHidden,
        )
    }
    // What a song switched off from the ⋯ menu may show is decided above (its cover, its loop, each on its own).
    val canvas = songCanvas.takeIf { !videoMode }
    var canvasCover by remember(canvas) { mutableFloatStateOf(0f) }

    // ---------------------------------------------------------------- Artwork
    // The cover picked for the song or its album (#305), else its own.
    val songArt = c.covers.art(song)
    val artUrl = hiRes(songArt, 1200)
    // Decoded at full size whatever size the cover is first laid out at (#86): opened mid-animation or with lyrics
    // open it starts out small, and the picture decoded for that size was then stretched over the whole cover.
    // A cover that failed to load is asked for again a few times (it wasn't: one dropped connection left the song
    // without its picture until the next song).
    var artTry by remember(artUrl) { mutableStateOf(0) }
    var artFailed by remember(artUrl) { mutableStateOf(false) }
    val artRequest = remember(artUrl, settings.fullBleedArtwork, artTry) { playerCoverRequest(context, artUrl, settings.fullBleedArtwork) }
    var artLoaded by remember(artUrl) { mutableStateOf(false) }
    LaunchedEffect(artUrl, artFailed, artTry) {
        if (artFailed && artUrl != null && artTry < COVER_RETRIES) { delay(COVER_RETRY_MS); artFailed = false; artTry++ }
    }
    // Vinyl: the cover is a record (its own shape, no edge-to-edge banner).
    val vinyl = layout == com.prism.music.data.prefs.PlayerLayout.VINYL && !videoMode
    // Cassette (1.7.4): the cover on a tape, its reels turning.
    val cassette = layout == com.prism.music.data.prefs.PlayerLayout.CASSETTE && !videoMode
    // I336 (#831): "Canvas on the cover, edge to edge": with the cover itself not edge to edge, a loop that is up gets the banner.
    val heroMode = (settings.fullBleedArtwork || canvasEdgeBanner(settings.behavior.canvas.edgeCover, settings.behavior.canvas.fillsBackground, canvas != null)) && !videoMode && !wide && !vinyl && !cassette
    // Canvas, Full screen: the loop plays behind the whole player instead of in the cover, over the edge-to-edge
    // banner too (which stays as the cover until the loop is up).
    val canvasBehind = canvasFullScreen(settings.behavior.canvas.fillsBackground, videoMode, wide, loop = canvasFillsPlayer(canvas, settings.behavior.canvas.enabled))
    // 1.8.6 Canvas, Full screen: after a few seconds without a touch the controls fade away, leaving the title, the
    // artist and a thin progress line over the picture; a tap brings them back ([canvasControlsMayFade] says when not).
    val screenReader by rememberTouchExploration()
    val canvasFades = canvasControlsMayFade(
        fullScreen = canvasBehind, hasCanvas = canvas != null, keepControls = canvasPrefs.keepControls, playing = isPlaying,
        covered = covered, panelOpen = lyricsOpen || queueOpen || statsOpen, dragging = volume.dragging,
        screenReader = screenReader, reduceMotion = settings.reduceMotion, coachRunning = com.prism.music.ui.tour.TourAnchors.running,
    )
    // Canvas was on before 1.8.6 and music videos were never decided: asked once, here (either answer is kept).
    if (canvasAsksOnce(settings.behavior.canvas.enabled, remember(settings) { c.settings.canvasVideosAnswered }, playerOpen = !lyricsOpen && !queueOpen && !statsOpen)) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { c.settings.setCanvasUseVideos(false) },
            title = { Text(tr(R.string.canvas_ask_title)) },
            text = { Text(tr(R.string.canvas_ask_text)) },
            confirmButton = { com.prism.music.ui.components.PrismTextButton(onClick = { c.settings.setCanvasUseVideos(true) }) { Text(tr(R.string.canvas_use_videos)) } },
            dismissButton = { com.prism.music.ui.components.PrismTextButton(onClick = { c.settings.setCanvasUseVideos(false) }) { Text(tr(R.string.not_now)) } },
        )
    }
    // How much of the full-screen canvas is up (0 while it loads, or under a sheet): the album cover goes as it comes.
    var canvasBehindShown by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    if (!canvasBehind || canvas == null) canvasBehindShown = 0f
    // #562 / #667: the song's full-screen canvas is up behind the player: the next opening fades in, no cover flies.
    // Cleared when the song changes or when the full-screen canvas goes away for the same song.
    val canvasUp = canvasUp(canvas != null, canvasCover, canvasBehindShown)
    LaunchedEffect(song.id, canvasUp) { CoverFlight.canvasSong = if (canvasUp) song.id else null }
    var canvasQuiet by remember { mutableStateOf(false) }
    val canvasTouches = remember { kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    LaunchedEffect(canvasFades) {
        canvasQuiet = false
        if (canvasFades) kotlinx.coroutines.flow.merge(kotlinx.coroutines.flow.flowOf(Unit), canvasTouches).collectLatest {
            canvasQuiet = false
            delay(CANVAS_CONTROLS_MS)
            canvasQuiet = true
        }
    }
    val canvasCtlT = animateFloatAsState(if (canvasQuiet) 0f else 1f, tween(if (canvasQuiet) 700 else 200), label = "canvasControls")
    // How much of the controls shows (read where it's drawn, so the fade recomposes nothing).
    val ctl: () -> Float = { canvasCtlT.value }
    // Whether any of the controls shows (what's drawn only under them, or only without them, follows it).
    val controlsUp by remember { derivedStateOf { canvasCtlT.value >= 0.999f } }
    val controlsGone by remember { derivedStateOf { canvasCtlT.value <= 0.001f } }
    // The controls' height: the kept title rides down into their place while they're away.
    var deckHeightPx by remember { mutableStateOf(0) }
    val keptRoomPx = with(LocalDensity.current) { 30.dp.toPx() }
    val keptDrop: () -> Float = { (1f - ctl()) * (deckHeightPx - keptRoomPx).coerceAtLeast(0f) }
    // Full-bleed video (#120): the video runs edge to edge from the top of the screen and fades into the background,
    // in the full-bleed cover's place; the box it would sit in keeps only its buttons.
    val videoBehind = settings.videoFullBleed && videoMode && !wide
    // #293: "More room for the picture": over a full-bleed picture the controls close up, the picture takes what they
    // give back, and it fades later.
    val bleedRoomy = settings.view.bleedRoomy && (heroMode || videoBehind)
    val heroFade = if (bleedRoomy) HERO_FADE_ROOMY else HERO_FADE
    var heroHeight by remember { mutableStateOf(0.dp) }
    // #244 (1.7.9.3): once the full-bleed cover has shown it stays up while the next song's picture loads, over the last
    // one (it used to drop to the square cover for every new song, then grow back, a jump on each skip).
    var heroPicture by remember { mutableStateOf<coil3.request.ImageRequest?>(null) }
    LaunchedEffect(heroMode) { if (!heroMode) heroPicture = null }
    val heroT = animateFloatAsState(if (heroTarget(heroMode, artLoaded || heroPicture != null, canvasCover > 0f)) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "hero")
    val heroVisible: () -> Float = { heroT.value * (1f - p()) }
    // #232, #338, I125 (#682): only one of the two is worked out, for the background that's up.
    // I272 (#797): "Follow the phone" is Black or White by the phone's mode; everything below reads the resolved pick.
    val playerBg = settings.player.background.resolve(androidx.compose.foundation.isSystemInDarkTheme())
    val onGradient = playerBg == com.prism.music.data.prefs.PlayerBackground.GRADIENT ||
        playerBg == com.prism.music.data.prefs.PlayerBackground.ONE_COLOR
    val mesh = rememberArtworkMesh(songArt.takeUnless { onGradient })
    val coverGradient = rememberCoverGradient(songArt.takeIf { onGradient })
    val blurImage = rememberFullArtworkBlur(songArt, settings.player.blur)
    // I302 (#815): the Blurred cover background as the cover itself (made only when picked); the lyrics and queue keep the blur.
    val sharpImage = rememberFullArtworkBlur(songArt.takeIf { settings.player.coverSharp && playerBg == com.prism.music.data.prefs.PlayerBackground.BLUR }, sharp = true)
    val fullBlur by animateFloatAsState(if (lyricsOpen || queueOpen || statsOpen) 1f else 0f, tween(360, easing = FastOutSlowInEasing), label = "fullBlur")
    // #320: over the White background the type and controls are dark ([PlayerInk]); over the lyrics and the queue (their
    // dark blurred cover), a canvas or a video behind, a wide player or immersive mode they're white as ever.
    val inkLight = playerBg == com.prism.music.data.prefs.PlayerBackground.WHITE && !wide && !canvasBehind && !videoBehind &&
        fullBlur < 0.5f && !(settings.immersivePlayer && (!videoMode || settings.view.immersiveVideo))
    PlayerInk.light = inkLight
    DisposableEffect(Unit) { onDispose { PlayerInk.light = false } }
    // The status bar's and the navigation bar's icons dark over it too.
    DisposableEffect(inkLight, settings.player.navBand) {
        if (!inkLight) return@DisposableEffect onDispose {}
        val window = (view.context as? Activity)?.window
        val ctl = window?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.isAppearanceLightStatusBars = true
        ctl?.isAppearanceLightNavigationBars = true
        @Suppress("DEPRECATION")
        val previousNavColor = window?.navigationBarColor
        @Suppress("DEPRECATION")
        if (settings.player.navBand) window?.navigationBarColor = android.graphics.Color.argb(0x80, 0xf2, 0xf2, 0xf4)
        onDispose {
            ctl?.isAppearanceLightStatusBars = false
            ctl?.isAppearanceLightNavigationBars = false
            @Suppress("DEPRECATION")
            if (previousNavColor != null) window.navigationBarColor = previousNavColor
        }
    }
    val statusTop = statusBarRoom().asPaddingValues().calculateTopPadding()
    // Collapsed into the header thumbnail, the sleeve keeps gentle corners whatever the setting.
    // A Full width cover meets the screen's edges, so it has square corners until it shrinks into the header.
    val artCorners = if (settings.coverSize == com.prism.music.data.prefs.CoverSize.FULL) 0.dp else settings.player.artCorners.dp
    // Another shape picked for the player's cover (1.7.7) keeps it all the way into the header.
    val artShape = when {
        vinyl -> CircleShape
        settings.shapes.player != com.prism.music.data.prefs.CoverShape.ROUNDED && !cassette ->
            com.prism.music.ui.theme.CoverShapes.of(settings.shapes.player, artCorners)
        else -> RoundedCornerShape(lerp(artCorners, 8.dp, collapse.value))
    }
    val roomyCover = settings.coverSize != com.prism.music.data.prefs.CoverSize.STANDARD

    // ---------------------------------------------------------------- Visualizer (1.7.4, off by default)
    // Runs only while it's picked, the song plays and the player is in view (not under a sheet, not a video, not with
    // Reduce motion): otherwise nothing listens and nothing redraws.
    val vizStyle = settings.visualizer
    val viz = rememberVisualizer(
        vizStyle != com.prism.music.data.prefs.VisualizerStyle.OFF && !settings.reduceMotion && !covered && !videoMode && isPlaying,
    )
    val vizBrush: Brush = if (viz == null) androidx.compose.ui.graphics.SolidColor(Color.White) else
        scrubberFill(settings.visualizerColor, songArt)
            ?: Brush.horizontalGradient(*com.prism.music.ui.theme.PrismTokens.spectrumColors(true).toTypedArray())
    val vizColor: Color = (vizBrush as? androidx.compose.ui.graphics.SolidColor)?.value
        ?: com.prism.music.ui.theme.PrismTokens.spectrumColors(true).let { it[it.size / 2].second }

    // Only ever the song's album (tapping it opens the album); nothing for songs without one.
    val originAlbum = song.album?.takeIf { it.id != null && it.title.isNotBlank() }
    val queueSource by c.queue.source.collectAsState()
    val playlistOrigin = if (settings.player.showPlayingFromPlaylist) playingFromPlaylist(queueSource) else null

    // The bottom row's buttons that open something over the player (Settings → Player → Buttons).
    val onButton: (com.prism.music.data.prefs.PlayerButton) -> Unit = { b ->
        when (b) {
            com.prism.music.data.prefs.PlayerButton.SLEEP -> showSleep = true
            com.prism.music.data.prefs.PlayerButton.OUTPUT -> showOutputs = true
            com.prism.music.data.prefs.PlayerButton.ADD_TO_PLAYLIST -> showPlaylists = true
            com.prism.music.data.prefs.PlayerButton.SHARE -> showShare = true
            com.prism.music.data.prefs.PlayerButton.SPEED -> showSpeed = true
            // Sing on (with the lyrics opening) or off; the download sheet the first time.
            com.prism.music.data.prefs.PlayerButton.SING -> {
                if (c.sing.engineReady() && !c.sing.on.value) openLyrics()
                toggleSing(c) { showSing = true }
            }
            com.prism.music.data.prefs.PlayerButton.EQUALIZER -> { onCollapse(); nav.go(Routes.settings(com.prism.music.ui.screens.settings.SettingsPageId.SOUND_QUALITY.key, com.prism.music.tr(com.prism.music.R.string.sound))) }
            else -> {}
        }
    }

    // The sheets that open over the player (in immersive mode too).
    val playerSheets = @Composable {
        if (showProviders) LyricsProviderSheet(lyricsState) { showProviders = false }
        if (showActions) PlayerOptionsSheet(
            song,
            // Something shows now; the menu itself adds the song's two switches, each kept after it was switched off
            // (owner, 2026-11-13: with only a video loop the row went with the loop, and there was no way back).
            hasCanvas = songCanvas != null,
            shownClip = canvas?.clip,
            statsShown = statsOpen,
            hasNext = hasNext,
            // What the player's hidden parts did (1.8.0): open the lyrics or the queue, the music video, the buttons.
            onOpenLyrics = { openLyrics() },
            onOpenQueue = { if (!queueOpen) toggleQueue() },
            videoMode = videoMode,
            videoAvailable = videoAvailable,
            onVideoMode = { pc.setVideoMode(it) },
            onButton = { onButton(it) },
            onLyricsSource = { showProviders = true },
            onLyricsTiming = { showTiming = true },
            onRedownloadLyrics = { lyricsState.redownload() },
            canSyncLyrics = lyricsState.lines.any { !it.isGap && it.text.isNotBlank() },
            onSyncLyrics = { syncStartOnAdjust = false; showSyncLyrics = true },
            canShareLrclib = lyricsState.source == com.prism.music.data.prefs.LyricsSource.USER &&
                c.userLyrics.get(song.id) != null,
            onShareLrclib = { showShareLrclib = true },
            onReportWrongLyrics = { syncStartOnAdjust = true; showSyncLyrics = true },
            onToggleStats = { toggleStats() },
            onSleepTimer = { showSleep = true },
            onSpeedPitch = { showSpeed = true },
            onCollapse = onCollapse,
            romanizable = hasForeignScript(lyricsState),
            // Sing from the menu: the lyrics open with Sing on and its controls up (the download sheet the first time).
            // ⋯ → Sing: its sheet (Sing on or off, the voice, the key; the one-time download first).
            onSing = { showSing = true },
            translateFailed = lyricsState.translateFailed,
            onRetryTranslate = { lyricsState.retryTranslation() },
        ) { showActions = false }
        if (showSleep) SleepTimerDialog { showSleep = false }
        if (showTiming) LyricsTimingSheet { showTiming = false }
        if (showSyncLyrics) LyricsSyncDialog(song, lyricsState, startOnAdjust = syncStartOnAdjust) { showSyncLyrics = false }
        if (showShareLrclib) {
            val lrc = c.userLyrics.get(song.id)
            if (lrc != null) {
                val durSec = (pc.duration.takeIf { it > 0L }?.div(1000L))?.toInt()
                ShareToLrclibDialog(song, lrc, durationSecOverride = durSec) { showShareLrclib = false }
            } else {
                showShareLrclib = false
            }
        }
        if (showSing) SingSheet(song) { showSing = false }
        // Held Best part button, or ⋯ → Your best part.
        if (BestPartEditor.open) BestPartSheet { BestPartEditor.open = false }
        if (showOutputs) {
            val profile by c.account.profile.collectAsState()
            val name = (profile?.name ?: settings.accountName).trim().split(" ").firstOrNull()?.takeIf { it.isNotBlank() }?.let { tr(R.string.s_phone, it) } ?: tr(R.string.this_phone)
            OutputPickerSheet(name) { showOutputs = false }
        }
        if (showPlaylists) com.prism.music.ui.components.PlaylistPicker(song) { showPlaylists = false }
        if (showShare) com.prism.music.ui.components.ShareSheet(song.shareTarget()) { showShare = false }
        if (showSpeed) SpeedPitchSheet(song) { showSpeed = false }
    }

    // ------------------------------------------------ Immersive mode (⋯ menu): the cover fills the screen, lyrics over it
    // #596 (1.8.8.5): its "Canvas source". Nothing is looked up unless Immersive is on with a choice of its own that the
    // player's canvas isn't, and only a kind whose own switch is on ([immersiveKindOn]); else the player's.
    val immersiveChoice = canvasPrefs.immersiveSource
    val immersiveLooks = settings.immersivePlayer && !videoMode && com.prism.music.data.canvas.immersiveLooksUp(immersiveChoice, canvas) &&
        com.prism.music.data.canvas.immersiveKindOn(immersiveChoice, settings, spotifyCanvas)
    // Looked up only while the player is on screen, like the player's own ([rememberSongCanvas]).
    val immersiveOwn = rememberSongCanvas(song.id, null, immersiveChoice, immersiveLooks, spotifyHidden, coverHidden, loopHidden, spotifyNet, metered) { _, show ->
        if (!immersiveLooks) return@rememberSongCanvas
        val found = runCatching {
            when (immersiveChoice) {
                com.prism.music.data.prefs.ImmersiveCanvasSource.SPOTIFY ->
                    if (spotifyNet && !spotifyHidden) c.canvas.canvasFor(song, spotifyOk = true, prismOk = false)?.takeIf { it.spotify } else null
                com.prism.music.data.prefs.ImmersiveCanvasSource.COVER -> {
                    val coverAllowed = !(metered && (!settings.behavior.canvas.onCellular || settings.dataSaver)) || c.canvas.isSaved(song)
                    if (coverAllowed && !coverHidden) c.canvas.prismCoverFor(song) else null
                }
                com.prism.music.data.prefs.ImmersiveCanvasSource.VIDEO ->
                    if (!loopHidden && com.prism.music.data.canvas.ClipGate.isSong(song)) c.canvasClips.artworkFor(
                        song, com.prism.music.data.canvas.canvasHeight(settings), saved = c.canvas.isSaved(song),
                        allowed = { com.prism.music.data.canvas.canvasNetworkAllowed(settings, context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true) },
                    ) else null
                com.prism.music.data.prefs.ImmersiveCanvasSource.SAME -> null
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
        show(found)
    }
    val immersiveCanvas = com.prism.music.data.canvas.immersiveCanvas(immersiveChoice, canvas, immersiveOwn)
    // A music video playing leaves it for the normal player, unless immersive's "Show the video" is on (#170).
    if (settings.immersivePlayer && (!videoMode || settings.view.immersiveVideo)) {
        // Back leaves immersive mode for the normal player, as it leaves a full-screen video; Back again closes it.
        BackHandler { c.settings.setImmersivePlayer(false) }
        ImmersivePlayer(
            song, immersiveCanvas, canvasSaved, isPlaying, lyricsState, covered, video = videoMode,
            onExit = { c.settings.setImmersivePlayer(false) },
            onLyricsTiming = { showTiming = true },
            onLyricsSource = { showProviders = true },
            onSyncLyrics = { syncStartOnAdjust = false; showSyncLyrics = true },
            onShareLrclib = { showShareLrclib = true },
            onReportWrongLyrics = { syncStartOnAdjust = true; showSyncLyrics = true },
            onSongOptions = { showActions = true },
            onCollapse = onCollapse,
        )
        playerSheets()
        return
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalVisualizer provides viz) {
    Box(
        Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dismiss.value.roundToInt()) }
            .graphicsLayer {
                val f = (dismiss.value / 1800f).coerceIn(0f, 1f)
                scaleX = 1f - f * 0.06f; scaleY = 1f - f * 0.06f
                shape = RoundedCornerShape((f * 140).dp); clip = f > 0f
            }
            .background(PlayerFallbackBackdrop)
            // A touch or a key anywhere keeps the controls up over a full-screen canvas (seen on its way down, taken from nobody).
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (!canvasQuiet) canvasTouches.tryEmit(Unit)
                }
            }
            .onPreviewKeyEvent { canvasTouches.tryEmit(Unit); false },
    ) {
        // ------------------------------------------------ Backdrop
        when (playerBg) {
            com.prism.music.data.prefs.PlayerBackground.MESH -> {
                if (fullBlur < 1f) ArtworkMeshBackdrop(
                    mesh, Modifier.graphicsLayer { alpha = 1f - fullBlur }, seam = if (heroMode) heroHeight else 0.dp,
                    // Held still under a sheet, like everything else that moves here: where it is, not back at rest (#547).
                    speed = settings.meshSpeed, held = covered, intensity = settings.meshIntensity, blur = settings.player.blur,
                )
                if (fullBlur > 0f) FullArtworkBlurBackdrop(blurImage, Modifier.graphicsLayer { alpha = fullBlur })
            }
            // "Show background" lifts the darkening: about as before at its default, down to a light veil at full.
            com.prism.music.data.prefs.PlayerBackground.BLUR -> {
                FullArtworkBlurBackdrop(sharpImage ?: blurImage, scrim = 1.3f - 0.95f * settings.player.backdropShow.coerceAtLeast(0f))
                // #309: below 0 the slider darkens on, to black at its start.
                backdropBlackout(settings.player.backdropShow).takeIf { it > 0f }?.let { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = it))) }
            }
            com.prism.music.data.prefs.PlayerBackground.APPEARANCE -> {
                AppearanceBackdrop(settings.player.backdropShow.coerceAtLeast(0f))
                backdropBlackout(settings.player.backdropShow).takeIf { it > 0f }?.let { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = it))) }
                if (fullBlur > 0f) FullArtworkBlurBackdrop(blurImage, Modifier.graphicsLayer { alpha = fullBlur })
            }
            com.prism.music.data.prefs.PlayerBackground.THEME -> ThemeBackdrop()
            com.prism.music.data.prefs.PlayerBackground.BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
            // #320: white, the type dark ([PlayerInk]); the lyrics and the queue fade to the dark blurred cover as the
            // mesh does. A wide player keeps the mesh (its two panes are drawn for a dark ground).
            com.prism.music.data.prefs.PlayerBackground.WHITE -> if (wide) ArtworkMeshBackdrop(mesh, speed = 0f, intensity = settings.meshIntensity, blur = settings.player.blur) else {
                Box(Modifier.fillMaxSize().background(PlayerWhiteBackdrop))
                if (fullBlur > 0f) FullArtworkBlurBackdrop(blurImage, Modifier.graphicsLayer { alpha = fullBlur })
            }
            // #232 ("not blurry at all"): the lyrics and the queue stay on the gradient, a little darker under their lines.
            com.prism.music.data.prefs.PlayerBackground.GRADIENT -> {
                CoverGradientBackdrop(coverGradient, settings.view.gradientDepth)
                if (fullBlur > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f * fullBlur)))
            }
            // I125 (#682): the cover's main color in lighter and darker shades, nothing blurred.
            com.prism.music.data.prefs.PlayerBackground.ONE_COLOR -> {
                CoverGradientBackdrop(coverGradient?.oneColor(), settings.view.gradientDepth)
                if (fullBlur > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f * fullBlur)))
            }
            com.prism.music.data.prefs.PlayerBackground.FOLLOW_PHONE -> {} // resolved to Black or White above
        }
        // Settings → Lyrics → Background (1.7.5): while the lyrics are open, their own background over the player's.
        val lyricsGround = settings.lyricsPageBackground()
        val lyricsGroundT by animateFloatAsState(
            if (lyricsOpen && lyricsGround != com.prism.music.data.prefs.LyricsBackground.PLAYER) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "lyricsGround",
        )
        if (lyricsGroundT > 0f) LyricsBackdrop(
            lyricsGround, settings, songArt, blurImage, canvas, canvasSaved, isPlaying,
            Modifier.fillMaxSize().graphicsLayer { alpha = lyricsGroundT }, hold = covered,
        )
        // The visualizer's Glow behind everything, and its Bars along the bottom, under the controls.
        if (viz != null) when (vizStyle) {
            com.prism.music.data.prefs.VisualizerStyle.GLOW -> VisualizerGlow(viz, vizColor, Modifier.fillMaxSize())
            com.prism.music.data.prefs.VisualizerStyle.BARS -> VisualizerBars(
                viz, vizBrush,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.2f).padding(horizontal = 12.dp).navigationBarsPadding().inked(),
            )
            else -> {}
        }
        // Settings → Player → Background → "Animated cover fills the player" (1.7.4): the clip plays behind everything,
        // darkened under the type, and the cover itself shows the still picture (one clip playing, not two).
        if (canvasBehind) canvas?.takeIf { !collapsePastHalf }?.let { clip ->
            CanvasPlayer(
                clip, canvasSaved, isPlaying, Modifier.fillMaxSize(), hold = covered,
                // 1.8.8 (plan-mix §2.4): with a blend under way, the loop comes and goes with the sound.
                presentationAlpha = { (1f - 2f * p()).coerceIn(0f, 1f) * canvasBlendAlpha(blendState.value, song.id) },
                onCoverChanged = { canvasBehindShown = it },
            )
            // Darkened under the type: lighter while the controls are away, stronger under the lyrics and the queue.
            val video = clip.clip != null || clip.spotify
            Box(Modifier.fillMaxSize().testTag("canvasScrim").drawBehind {
                val s = canvasScrim(ctl(), fullBlur, video, settings.behavior.canvas.brightness)
                drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = s[0]), 0.5f to Color.Black.copy(alpha = s[1]), 1f to Color.Black.copy(alpha = s[2])))
            })
        }
        if (videoBehind && heroHeight > 0.dp && !collapsePastHalf) {
            MusicVideoSurface(
                Modifier.fillMaxWidth().height(heroHeight), fill = true, bottomFade = heroFade,
                alpha = { (1f - 2f * p()).coerceIn(0f, 1f) },
            )
        }

        // ------------------------------------------------ Full-bleed banner (+ canvas)
        if (heroMode && heroHeight > 0.dp && !(collapsePastHalf && heroVisible() < 0.001f)) {
            // "Whole cover" (#175): the square cover isn't cropped to the banner's shape; it sits whole on a blurred,
            // cropped copy of itself that fills the rest.
            val fit = settings.view.bleedFit == com.prism.music.data.prefs.BleedFit.FIT
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(heroHeight)
                    .graphicsLayer {
                        alpha = heroVisible() * (1f - canvasCover) * coverOverCanvas(canvasBehind, canvasBehindShown, p())
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height * (1f - heroFade), endY = size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    },
            ) {
                // Prism's own software frost of the cover, so it's soft below Android 12 too.
                val frost = if (fit) com.prism.music.ui.components.rememberFrost(artUrl) else null
                if (frost != null) androidx.compose.foundation.Image(
                    frost.image, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize().graphicsLayer { alpha = 0.8f },
                )
                // The last song's picture under the new one until it's in (#244).
                heroPicture?.takeIf { it != artRequest }?.let { last ->
                    AsyncImage(last, null, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.matchParentSize())
                }
                AsyncImage(
                    artRequest, null, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                    onState = {
                        if (it is AsyncImagePainter.State.Success) { artLoaded = true; heroPicture = artRequest }
                        else if (it is AsyncImagePainter.State.Error) { artFailed = true; heroPicture = lastPictureWhile(heroPicture, newFailed = true) }
                    },
                    modifier = Modifier.matchParentSize(),
                )
            }
            if (!canvasBehind) canvas?.takeIf { !collapsePastHalf }?.let { clip ->
                CanvasPlayer(
                    clip, canvasSaved, isPlaying,
                    Modifier.fillMaxWidth().height(heroHeight),
                    bottomFade = heroFade,
                    presentationAlpha = { heroT.value * (1f - 2f * p()).coerceIn(0f, 1f) * canvasBlendAlpha(blendState.value, song.id) },
                    onCoverChanged = { canvasCover = it },
                )
            }
        }
        // Status-bar scrim (none on the White background, whose status bar has dark icons)
        if (!inkLight) Box(Modifier.fillMaxWidth().height(statusTop + DISMISS_STRIP).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.32f), Color.Transparent))))

        val dismissGesture = Modifier.pointerInput(Unit) {
            detectVerticalDragGestures(
                onDragEnd = { if (dismiss.value > 220f) slideClosed() else scope.launch { dismiss.animateTo(0f, spring()) } },
                onDragCancel = { if (!closing) scope.launch { dismiss.animateTo(0f) } },
            ) { change, amount ->
                change.consume()
                if (!closing) scope.launch { dismiss.snapTo((dismiss.value + amount).coerceAtLeast(0f)) }
            }
        }
        // Settings → Player → Gestures (1.7.4): what a swipe, double tap or long press on the cover does. Read from the
        // settings as each gesture happens (the gesture handlers live as long as the player).
        fun runGesture(g: com.prism.music.data.prefs.PlayerGesture) {
            when (g) {
                com.prism.music.data.prefs.PlayerGesture.NEXT -> pc.next()
                com.prism.music.data.prefs.PlayerGesture.PREVIOUS -> pc.previous()
                com.prism.music.data.prefs.PlayerGesture.SEEK_BACK, com.prism.music.data.prefs.PlayerGesture.SEEK_AHEAD -> {
                    val ahead = g == com.prism.music.data.prefs.PlayerGesture.SEEK_AHEAD
                    pc.seekBy(if (ahead) 10_000L else -10_000L)
                    seekFlash = SeekFlash(ahead, if (seekFlash?.ahead == ahead) seekFlash!!.steps + 1 else 1, System.nanoTime(), 10)
                }
                com.prism.music.data.prefs.PlayerGesture.PLAY_PAUSE -> pc.togglePlay()
                com.prism.music.data.prefs.PlayerGesture.LIKE -> c.library.toggleLike(song)
                com.prism.music.data.prefs.PlayerGesture.QUEUE -> toggleQueue()
                com.prism.music.data.prefs.PlayerGesture.LYRICS -> if (lyricsOpen) closeLyrics() else openLyrics()
                // Full bleed only shows in layouts that read it (not Vinyl, Cassette or the wide player): elsewhere it'd flip a setting that shows nothing.
                com.prism.music.data.prefs.PlayerGesture.FULL_BLEED -> if (fullBleedShowsIn(layout, wide)) c.settings.setFullBleedArtwork(!c.settings.current.fullBleedArtwork)
                com.prism.music.data.prefs.PlayerGesture.IMMERSIVE -> c.settings.setImmersivePlayer(!c.settings.current.immersivePlayer)
                com.prism.music.data.prefs.PlayerGesture.SLEEP -> showSleep = true
                com.prism.music.data.prefs.PlayerGesture.VIDEO -> if (videoAvailable || videoMode) pc.setVideoMode(!videoMode)
                com.prism.music.data.prefs.PlayerGesture.SING -> onButton(com.prism.music.data.prefs.PlayerButton.SING)
                com.prism.music.data.prefs.PlayerGesture.MENU -> showActions = true
                com.prism.music.data.prefs.PlayerGesture.STOP -> { pc.stop(); slideClosed() }
                // OPEN is the mini player's; the player is open already.
                com.prism.music.data.prefs.PlayerGesture.SEEK_SIDES, com.prism.music.data.prefs.PlayerGesture.OPEN,
                com.prism.music.data.prefs.PlayerGesture.NONE -> {}
            }
        }
        // Drag on the sleeve: down closes the player, up does what's set (the queue comes in, by default).
        fun sleeveDrag(lyrics: Boolean, queue: Boolean, stats: Boolean) = Modifier.pointerInput(lyrics, queue, stats) {
            if (lyrics || stats) return@pointerInput
            var total = 0f
            // With the queue open, pulling the header down closes the queue (#149), as swiping up brought it.
            if (queue) {
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total > 90f) { haptics.gestureEnd(); toggleQueue() } },
                ) { change, amount -> change.consume(); total += amount }
                return@pointerInput
            }
            detectVerticalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = {
                    if (dismiss.value > 220f) slideClosed()
                    else scope.launch {
                        val up = c.settings.current.gestures.coverSwipeUp
                        if (total < -90f && up != com.prism.music.data.prefs.PlayerGesture.NONE) { dismiss.snapTo(0f); haptics.gestureEnd(); runGesture(up) }
                        else dismiss.animateTo(0f, spring())
                    }
                },
                // An interrupted drag (a system gesture, a sheet opening) used to leave the player part-way down.
                onDragCancel = { if (!closing) scope.launch { dismiss.animateTo(0f, spring()) } },
            ) { change, amount ->
                change.consume()
                total += amount
                // Back above where it started: follow the finger back to the top rather than stopping short of it.
                if (!closing) scope.launch { dismiss.snapTo(total.coerceAtLeast(0f)) }
            }
        }
        val sleeveGesture = sleeveDrag(lyricsOpen, queueOpen, statsOpen)
        // Double-tap the cover: by default its left or right half seeks back or ahead (#79, as on YouTube Music); long
        // press: nothing unless one's set. A double tap set to nothing leaves single taps instant.
        val seekStep = settings.doubleTapSeekSeconds
        val coverTap = settings.gestures.coverTap
        val doubleTap = settings.gestures.coverDoubleTap.takeUnless { it == com.prism.music.data.prefs.PlayerGesture.SEEK_SIDES && seekStep <= 0 }
            ?: com.prism.music.data.prefs.PlayerGesture.NONE
        val longPress = settings.gestures.coverLongPress
        val tapForDeck = deckOnTap
        fun tapsAndHolds(panelOpen: Boolean, tapShowsDeck: Boolean, onCover: Boolean = false) = Modifier.coverTapsAndHolds(
            panelOpen = panelOpen,
            tapShowsDeck = tapShowsDeck,
            // The single-tap choice is for the cover only; the controls deck (Gestures work: anywhere) and the space under the lyrics don't run it.
            coverTap = if (onCover) coverTap else com.prism.music.data.prefs.PlayerGesture.NONE,
            doubleTap = doubleTap,
            longPress = longPress,
            seekStep = seekStep,
            onToggleDeck = { coverDeck = !coverDeck },
            onTapGesture = { g -> haptics.click(); runGesture(g) },
            onSeekSide = { ahead ->
                haptics.gestureEnd()
                pc.seekBy(if (ahead) seekStep * 1000L else -seekStep * 1000L)
                // Taps in a row add up on the label, as YouTube's does.
                seekFlash = SeekFlash(ahead, if (seekFlash?.ahead == ahead) seekFlash!!.steps + 1 else 1, System.nanoTime(), seekStep)
            },
            onDoubleTapGesture = { g -> haptics.gestureEnd(); runGesture(g) },
            onLongPressGesture = { g -> haptics.click(); runGesture(g) },
        )
        val doubleTapSeek = tapsAndHolds(lyricsOpen || queueOpen || statsOpen, tapForDeck, onCover = true)
        val deckTapsAndHolds = tapsAndHolds(lyricsOpen || queueOpen || statsOpen, tapForDeck)
        fun sideSwipe(panelOpen: Boolean) = Modifier.sideSwipeGesture(
            enabled = !panelOpen,
            gesture = { toLeft -> c.settings.current.gestures.let { if (toLeft) it.coverSwipeLeft else it.coverSwipeRight } },
            onFollow = { x -> scope.launch { swipe.snapTo(x * 0.35f) } },
            onThreshold = { haptics.threshold() },
            onRelease = { ended -> scope.launch { if (ended) swipe.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) else swipe.animateTo(0f) } },
        ) { g -> haptics.gestureEnd(); runGesture(g) }
        val skipGesture = sideSwipe(lyricsOpen || queueOpen || statsOpen)
        // #551: over the lyrics, the song's title row (with the small cover) takes the cover's sideways swipe, so
        // next and previous are a swipe away there too. The lyrics' own list is below it and keeps its scrolling.
        val titleSwipe = sideSwipe(panelOpen = !(lyricsOpen && !queueOpen && !statsOpen))

        if (wide) WidePlayerContent(
            song, isPlaying, buffering, position, hasNext, hasPrevious, videoMode, videoAvailable, lyricsState, covered,
            canvas, canvasSaved, artRequest, volume,
            pane = when { queueOpen -> PlayerPane.QUEUE; statsOpen -> PlayerPane.STATS; else -> PlayerPane.LYRICS },
            onPane = { p ->
                // The lyrics are the wide player's resting pane; the flags only say when another one is picked.
                lyricsOpen = false
                queueOpen = p == PlayerPane.QUEUE
                statsOpen = p == PlayerPane.STATS
            },
            dismissGesture = dismissGesture,
            onMore = { showActions = true },
            onLyricsSource = { showProviders = true },
            onCollapse = onCollapse,
            onSing = { showSing = true },
            onSingNeedsDownload = { showSing = true },
            onButton = onButton,
        ) else
        Column(Modifier.fillMaxSize().windowInsetsPadding(statusBarRoom()).navigationBarsPadding().then(skipGesture), horizontalAlignment = Alignment.CenterHorizontally) {
            // ------------------------------------------------ Handle + caption
            Box(Modifier.fillMaxWidth().height(dismissStrip).then(dismissGesture).graphicsLayer { alpha = ctl() }.inked()) {
                // Settings → Player → Show on the player → Handle at the top (Reddit, 1.7.9.1): off, the strip still
                // takes the swipe down.
                if (settings.player.handle) Box(
                    Modifier.align(Alignment.TopCenter).testTag("playerHandle")
                        .offset { IntOffset(0, lerp(6.dp, (dismissStrip - 5.dp) / 2, p()).roundToPx()) }
                        .size(36.dp, 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.6f)),
                )
                if (collapse.value < 0.999f) {
                    if (playlistOrigin != null) PlaybackOriginCaption(
                        tr(R.string.tv_playing_from, playlistOrigin.title),
                        Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = 1f - p() }.testTag("playerPlayingFromPlaylist"),
                    ) {
                        onCollapse(); nav.go(playlistOrigin.route)
                    } else if (settings.showPlayingFrom && originAlbum != null) PlaybackOriginCaption(
                        // The song's own album, which needn't be what's playing (a playlist, a radio): not "Playing from".
                        tr(R.string.from_the_album_2, originAlbum.title),
                        Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = 1f - p() },
                    ) {
                        onCollapse(); nav.go(Routes.album(originAlbum.id!!))
                    }
                }
            }

            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = PLAYER_GUTTER), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth()
                        // #276: a swipe down anywhere round the cover closes the player, not only on the cover and the strip
                        // at the top (the Cover and Minimal layouts leave room above the cover that took nothing). What's
                        // on it (the cover, the title's buttons) takes its own drags first.
                        .then(if (lyricsOpen || queueOpen || statsOpen) Modifier else dismissGesture)
                        .testTag("playerArtBox")
                        .padding(top = if (compact) COMPACT_ART_BOX_PAD else ART_BOX_TOP_PAD, bottom = if (compact) COMPACT_ART_BOX_PAD else if (roomyCover) ART_BOX_BOTTOM_PAD_ROOMY else ART_BOX_BOTTOM_PAD),
                ) {
                    // Settings → Player → Cover size: Large and Full width reach into the side margins (still square).
                    // The Cover layout's cover is at least Large (its controls are out of the way).
                    val extra = if (layout == com.prism.music.data.prefs.PlayerLayout.COVER) maxOf(settings.coverSize.extra, com.prism.music.data.prefs.CoverSize.LARGE.extra) else settings.coverSize.extra
                    // Full width meets the screen's sides whatever the player's height (#276); a record, a tape and a
                    // shaped cover stay whole.
                    val fullWidth = settings.coverSize == com.prism.music.data.prefs.CoverSize.FULL && !vinyl && !cassette && settings.shapes.player == com.prism.music.data.prefs.CoverShape.ROUNDED
                    // The title and the artist under the cover, and the room they take (#464: more than HEADER_HEIGHT
                    // in a tall font or a large text size, so the artist line isn't squeezed and cut off).
                    val shownSong = com.prism.music.data.SongVersions.shownOf(song)
                    val titleStyle = playerTitleStyle(MaterialTheme.typography, settings)
                    val artistStyle = playerArtistStyle(MaterialTheme.typography, settings)
                    val headerHeight = playerHeaderHeight(shownSong.title, titleStyle, shownSong.artistText, artistStyle)
                    val (artWidth, fullArt) = coverBox(
                        maxWidth, maxHeight, extra.dp, fullWidth, titleRoom = artTitleGap + headerHeight,
                        compactMax = if (compact) (window.heightDp * COMPACT_COVER_SHARE).dp else null,
                    )
                    // I291: too little room for a cover worth drawing: the title keeps its place, the cover steps aside.
                    val roomHidden = compact && fullArt == 0.dp && !collapsePastHalf
                    // Room the cover can't use (a tall screen) is shared above and below it, as before 1.6.4 (all of it
                    // above pushed the whole player down). The title drops into part of the room below, so no blank
                    // band opens up between the artist and the scrubber (issue #9).
                    val slack = (maxHeight - fullArt - artTitleGap - headerHeight).coerceAtLeast(0.dp)
                    val groupTop = slack / 2
                    // #293: the title sits right above the controls, and the picture runs down to it.
                    val titleDrop = if (bleedRoomy) slack - groupTop else if (compact) 0.dp else minOf(slack / 2, TITLE_DROP_MAX)
                    val bannerBottom = statusTop + dismissStrip + (if (compact) COMPACT_ART_BOX_PAD else ART_BOX_TOP_PAD) + groupTop + fullArt + artTitleGap / 2 +
                        if (bleedRoomy) titleDrop + artTitleGap / 2 else 0.dp
                    if (!lyricsOpen && !queueOpen && !statsOpen && bannerBottom != heroHeight) SideEffect { heroHeight = bannerBottom }
                    val sleeveMaxWidth = maxWidth
                    fun artSize(): Dp = lerp(fullArt, THUMB_SIZE, p())
                    fun artWidthNow(): Dp = lerp(artWidth, THUMB_SIZE, p())
                    fun artTop(): Dp = lerp(groupTop, 0.dp, p())
                    fun artStart(): Dp = lerp((maxWidth - artWidth) / 2, 0.dp, p())
                    fun titleTop(): Dp = lerp(groupTop + fullArt + artTitleGap + titleDrop, 0.dp, p())
                    fun titleStart(): Dp = lerp(0.dp, THUMB_SIZE + 12.dp, p())

                    // ---- Music video: spans the full screen width, filling the artwork slot.
                    if (videoMode && !collapsePastHalf) {
                        Box(
                            Modifier
                                // requiredWidth wider than the column overflows equally on
                                // both sides, so this already reaches both screen edges.
                                .offset { IntOffset(0, artTop().roundToPx()) }
                                .requiredWidth(sleeveMaxWidth + PLAYER_GUTTER * 2)
                                .height(fullArt + artTitleGap / 2)
                                .graphicsLayer { alpha = 1f - 2f * p() }
                                .then(sleeveGesture)
                                // Controls hidden over the video (#166): a tap on it brings them, another sends them away.
                                // #293: the video's own buttons wait for a tap too; with the controls hiding as well, they go together.
                                .then(
                                    if (videoHidesDeck || settings.view.videoButtonsHide) Modifier.pointerInput(videoHidesDeck) {
                                        detectTapGestures(onTap = { if (videoHidesDeck) coverDeck = !coverDeck else videoChips = !videoChips })
                                    } else Modifier
                                ),
                        ) {
                            // One video view at a time: full-bleed, it's drawn behind the player (see videoBehind).
                            if (!videoBehind) MusicVideoSurface(Modifier.fillMaxSize(), fill = videoFill, edgeFade = VIDEO_EDGE_FADE)
                            val chipsShown = !settings.view.videoButtonsHide || (if (videoHidesDeck) coverDeck else videoChips)
                            val chipsAlpha by animateFloatAsState(if (chipsShown) 1f else 0f, tween(180), label = "videoChips")
                            // 1.8.9.5 (L1, I193): "Lyrics on music videos": the sung line along the video's foot, above the buttons
                            // while they show; a tap opens the lyrics.
                            VideoCaption(lyricsState, isPlaying && !covered, controlsShown = chipsShown || chipsAlpha > 0f, onOpenLyrics = { openLyrics() }, modifier = Modifier.align(Alignment.BottomCenter))
                            if (chipsShown || chipsAlpha > 0f) Row(Modifier.align(Alignment.BottomEnd).graphicsLayer { alpha = chipsAlpha }.padding(10.dp).testTag("videoChips"), horizontalArrangement = Arrangement.spacedBy(VIDEO_CHIP_GAP)) {
                                if (!videoBehind) VideoChip(PrismIcons.AspectRatio, if (videoFill) tr(R.string.fit_video) else tr(R.string.fill)) { videoFill = !videoFill }
                                if (!wide) VideoChip(PrismIcons.FillIn, if (videoBehind) tr(R.string.video_in_a_box) else tr(R.string.full_bleed_video)) {
                                    c.settings.setVideoFullBleed(!settings.videoFullBleed)
                                }
                                if (activity != null) VideoChip(PrismIcons.PictureInPicture, tr(R.string.picture_in_picture)) {
                                    if (!activity.enterPip()) android.widget.Toast.makeText(
                                        context, tr(R.string.picture_in_picture_is_off_for), android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                                VideoChip(PrismIcons.Fullscreen, tr(R.string.full_screen)) { fullscreenVideo = true }
                            }
                        }
                    }

                    // ---- The sleeve (collapses to a header thumbnail)
                    // #464: a play / pause tapped on the small cover over the lyrics shows its sign on it for a moment.
                    var playFlash by remember { mutableStateOf<PlayFlash?>(null) }
                    Box(
                        Modifier
                            .then(collapsedHeaderModifier(collapsePastHalf))
                            .offset { IntOffset(artStart().roundToPx(), artTop().roundToPx()) }
                            .measuredBox(::artWidthNow, ::artSize)
                            .testTag("playerCover")
                            .then(if (!videoMode) sleeveGesture.then(doubleTapSeek) else Modifier)
                            .graphicsLayer {
                                val idle = artScale + (1f - artScale) * p()
                                scaleX = idle; scaleY = idle
                                translationX = swipe.value * (1f - p())
                                // Over a full-screen canvas the cover isn't seen: the picture has its place.
                                alpha = ctl() * coverOverCanvas(canvasBehind, canvasBehindShown, p())
                            }
                            .smallCoverTaps(
                                lyricsOpen, queueOpen || statsOpen, settings.behavior.lyricsCoverPlays, isPlaying,
                                onPlayPause = { playFlash = playFlashAfterTap(isPlaying); pc.togglePlay() },
                                onClose = { queueOpen = false; statsOpen = false; closeLyrics() },
                                name = song.title,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        // A hidden cover (What's on the player, 1.8.0) isn't drawn at all until it shrinks into the header:
                        // no animated cover decoding, no record or tape turning, no blend or ring around nothing.
                        val coverAway = !settings.drawsCover(collapsePastHalf) || roomHidden
                        // The visualizer's Ring, behind the cover (it reaches out past the edge).
                        if (viz != null && vizStyle == com.prism.music.data.prefs.VisualizerStyle.RING && !collapsePastHalf && !heroMode && !coverAway) {
                            // A tape is wider than tall, with its own corners (Cassette.kt).
                            val cornerPx = with(LocalDensity.current) { if (cassette) 0f else artCorners.toPx() }
                            VisualizerRing(
                                viz, vizBrush, round = vinyl, cornerPx = cornerPx, modifier = Modifier.matchParentSize(),
                                aspect = if (cassette) CASSETTE_ASPECT else 1f,
                            )
                        }
                        // The cover flying in from the mini player lands here (#199): where it is, and unseen until then.
                        // #562: nor over a canvas that is up (it is what shows there), unless the cover is already on its way.
                        val flightTarget = !vinyl && !cassette && !heroMode && !videoMode && !(canvasUp && !CoverFlight.flying)
                        // #223: nothing to fly back from when it isn't this cover that's showing.
                        LaunchedEffect(flightTarget) { if (!flightTarget) CoverFlight.player = null }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .then(if (flightTarget) with(CoverFlight) { Modifier.playerCover() } else Modifier)
                                .graphicsLayer {
                                    alpha = when {
                                        CoverFlight.flying -> 0f
                                        videoMode -> (2f * p() - 1f).coerceIn(0f, 1f)
                                        heroMode && (artLoaded || heroPicture != null) -> 1f - heroVisible()
                                        // Hidden (1.8.0): it shows only as it shrinks into the header.
                                        !settings.shows(PlayerPart.COVER) -> p()
                                        else -> 1f
                                    }
                                }
                                // A record keeps its own round shadow and clip (the tonearm reaches past its edge); a
                                // tape draws its own shell.
                                .then(if (vinyl || cassette) Modifier else Modifier.shadow(if (artLoaded) 10.dp else 0.dp, com.prism.music.ui.theme.CoverShapes.shadowOf(artShape)).clip(artShape).background(Color.Black.copy(alpha = 0.18f))),
                            contentAlignment = Alignment.Center,
                        ) {
                            // Vinyl: the cover as a record's label, turning while it plays (the animated cover isn't used).
                            if (roomHidden) Unit else if (vinyl) VinylRecord(
                                artRequest, isPlaying, settings.vinylTonearm, Modifier.fillMaxSize(), hold = covered || coverAway,
                                collapsed = p, onArtLoaded = { artLoaded = true },
                                turntable = settings.player.tonearm == com.prism.music.data.prefs.TonearmStyle.TURNTABLE,
                            ) else if (cassette) CassetteTape(
                                artRequest, isPlaying, Modifier.fillMaxSize(), hold = covered || coverAway,
                                collapsed = p, onArtLoaded = { artLoaded = true },
                            ) else {
                            // A file on the phone with no artwork gets a cover of its own rather than a bare note.
                            if (!artLoaded) {
                                if (song.isLocal) com.prism.music.ui.components.LocalCoverFill(song)
                                else Icon(PrismIcons.Song, null, tint = Color.White.copy(alpha = 0.35f), modifier = Modifier.size(40.dp))
                            }
                            PlayerCoverImage(artUrl, artRequest, onLoaded = { artLoaded = true }, modifier = Modifier.fillMaxSize())
                            if (!videoMode && !coverAway) BlendingCover(song.id, Modifier.fillMaxSize())
                            }
                            if (!heroMode && !videoMode && !canvasBehind && !vinyl && !cassette && !coverAway) canvas?.takeIf { !collapsePastHalf }?.let { clip ->
                                CanvasPlayer(clip, canvasSaved, isPlaying, Modifier.fillMaxSize(), presentationAlpha = { canvasBlendAlpha(blendState.value, song.id) }, onCoverChanged = { canvasCover = it })
                            }
                        }
                        seekFlash?.takeIf { !collapsePastHalf }?.let { f ->
                            SeekLabel(f, Modifier.align(if (f.ahead) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 18.dp))
                        }
                        playFlash?.let { flash ->
                            LaunchedEffect(flash) { delay(700); playFlash = null }
                            PlayFlashSign(flash, artShape, Modifier.matchParentSize())
                        }
                    }

                    // The visualizer's Wave, behind the title.
                    if (viz != null && vizStyle == com.prism.music.data.prefs.VisualizerStyle.WAVE && !collapsePastHalf) VisualizerWave(
                        viz, vizBrush,
                        Modifier.fillMaxWidth().height(headerHeight).offset { IntOffset(0, titleTop().roundToPx()) }.graphicsLayer { alpha = 1f - 2f * p() }.inked(),
                    )
                    // ---- Credits: title, artist, like, menu
                    Row(
                        Modifier
                            .then(collapsedHeaderModifier(collapsePastHalf))
                            .fillMaxWidth()
                            .offset { IntOffset(0, (titleTop() - lerp(0.dp, (headerHeight - THUMB_SIZE) / 2, p())).roundToPx()) }
                            .layout { measurable, constraints ->
                                val start = titleStart().roundToPx()
                                val placeable = measurable.measure(constraints.offsetConstraints(horizontal = -start))
                                layout(constraints.constrainWidth(placeable.width + start), constraints.constrainHeight(placeable.height)) {
                                    placeable.placeRelative(start, 0)
                                }
                            }
                            .height(headerHeight)
                            .graphicsLayer { translationY = keptDrop() }
                            .then(sleeveGesture)
                            .then(titleSwipe)
                            .testTag("playerTitleRow")
                            // #320: dark over the White background.
                            .inked(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Settings → Player → Title (1.7.4): centred titles sit in the middle of the screen (a space as wide
                        // as the buttons on the right balances them), until the cover shrinks into the header.
                        val centred = settings.player.titleAlign == com.prism.music.data.prefs.PlayerTitleAlign.CENTER && !collapsePastHalf
                        // Like picked for the buttons row: one heart is enough while that row is on screen (the
                        // header keeps its own over the lyrics and the queue, and with Cover / Minimal, which hide the row).
                        val heartBelow = com.prism.music.data.prefs.PlayerButton.LIKE in settings.player.buttons &&
                            settings.shows(PlayerPart.BUTTONS) &&
                            layout != com.prism.music.data.prefs.PlayerLayout.MINIMAL && layout != com.prism.music.data.prefs.PlayerLayout.COVER &&
                            !lyricsOpen && !queueOpen && !statsOpen
                        val smartPicks by c.queue.smartPicks.collectAsState()
                        val showSmartPick = song.id in smartPicks
                        val showHeaderLike = !heartBelow && inHeader(PlayerPart.LIKE) && !song.isRss
                        val showHeaderMenu = settings.showsMenuButton() || collapsePastHalf
                        val headerButtonCount = (if (showSmartPick) 1 else 0) + (if (showHeaderLike) 1 else 0) + (if (showHeaderMenu) 1 else 0)
                        val balanceWidth = titleHeaderButtonsWidth(headerButtonCount)
                        if (centred && balanceWidth > 0.dp) Spacer(Modifier.width(balanceWidth))
                        val scrolls = playerTitleScrolls(collapse.value < 0.01f, covered, settings.player.titleScroll, isPlaying)
                        // "Cover and title blend too" (1.8.8): the song before's title and artist fade out over the new ones.
                        val titleFrom = blendingFrom(song.id)
                        TitleBlend(
                            titleFrom?.second, centred,
                            Modifier.weight(1f).graphicsLayer {
                                val s = 1f - 0.2f * p()
                                scaleX = s; scaleY = s
                                transformOrigin = TransformOrigin(if (centred) 0.5f else 0f, 0.5f)
                            },
                            old = {
                                val before = com.prism.music.data.SongVersions.shownOf(titleFrom!!.first)
                                if (inHeader(PlayerPart.TITLE)) PlayerMarquee(before.title, titleStyle, Color.White, false)
                                if (inHeader(PlayerPart.ARTIST)) PlayerMarquee(before.artistText, artistStyle, Color.White.copy(alpha = 0.6f), false)
                            },
                        ) {
                            // With the ⋯ button hidden (1.8.0), a long press on the title or the artist opens the menu.
                            val menuHeld: (() -> Unit)? = if (settings.shows(PlayerPart.MENU)) null else ({ showActions = true })
                            // #328: the title, artists and album of the version picked to play in its place, if any.
                            @Suppress("NAME_SHADOWING") val song = com.prism.music.data.SongVersions.shownOf(song)
                            if (inHeader(PlayerPart.TITLE)) PlayerMarquee(
                                // The title leads, the artist under it a size smaller (#41). Spectrum: large and light.
                                song.title, titleStyle, Color.White, scrolls,
                                Modifier.testTag("playerTitle").combinedClickable(enabled = song.album?.id != null || menuHeld != null, onLongClick = menuHeld) {
                                    song.album?.id?.let { onCollapse(); nav.go(Routes.album(it)) }
                                },
                            )
                            // With more than one artist, the name asks which one to open (#42).
                            // Artists YouTube names without a link open by name (#78).
                            val linked = com.prism.music.ui.components.openableArtists(song)
                            var pickArtist by remember(song.id) { mutableStateOf(false) }
                            if (inHeader(PlayerPart.ARTIST)) Box {
                                // #289 (1.8.1): each name its own link, if asked for; a tap between them still asks.
                                val artistLine = artistLinkText(song.artistText, linked, settings.view.artistLinks) { a -> onCollapse(); nav.go(Routes.artist(a)) }
                                PlayerMarquee(
                                    artistLine, artistStyle, Color.White.copy(alpha = 0.6f), scrolls,
                                    Modifier.testTag("playerArtist").combinedClickable(enabled = linked.isNotEmpty() || menuHeld != null, onLongClick = menuHeld) {
                                        if (linked.size > 1) pickArtist = true else linked.firstOrNull()?.let { onCollapse(); nav.go(Routes.artist(it)) }
                                    },
                                    delayMs = 5500,
                                )
                                androidx.compose.material3.DropdownMenu(pickArtist, { pickArtist = false }) {
                                    linked.forEach { a ->
                                        androidx.compose.material3.DropdownMenuItem(
                                            { Text(a.name) }, { pickArtist = false; onCollapse(); nav.go(Routes.artist(a)) },
                                            leadingIcon = { androidx.compose.material3.Icon(PrismIcons.Person, null) },
                                        )
                                    }
                                }
                            }
                        }
                        // The title's buttons go with the controls over a full-screen canvas; the title and the artist stay.
                        if (headerButtonCount > 0) Row(Modifier.graphicsLayer { alpha = ctl() }, verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.width(TITLE_BUTTONS_LEAD))
                        // A Smart Shuffle pick: keep it in the playlist, or turn it down.
                        if (showSmartPick) {
                            SmartPickButton(song)
                            if (showHeaderLike || showHeaderMenu) Spacer(Modifier.width(TITLE_GLYPH_GAP))
                        }
                        val isLiked = song.id in liked
                        if (showHeaderLike) {
                            CircleGlyph(if (isLiked) PrismIcons.HeartFilled else PrismIcons.Heart, if (isLiked) tr(R.string.remove_from_liked) else tr(R.string.widget_like), isLiked, com.prism.music.ui.tour.TourAnchor.PLAYER_LIKE.mark) {
                                c.library.toggleLike(song)
                            }
                            if (showHeaderMenu) Spacer(Modifier.width(TITLE_GLYPH_GAP))
                        }
                        if (showHeaderMenu) CircleGlyph(PrismIcons.More, tr(R.string.song_options)) { showActions = true }
                        }
                    }
                    // The thin progress line kept under the title while the controls are away.
                    if (canvasFades) Box(
                        Modifier.fillMaxWidth().height(2.dp).testTag("canvasProgress")
                            .offset { IntOffset(0, (titleTop() + headerHeight + 8.dp).roundToPx()) }
                            .graphicsLayer { translationY = keptDrop(); alpha = 1f - ctl() }
                            .drawBehind {
                                val total = pc.shownDuration
                                val done = if (total > 0) (position.value.toFloat() / total).coerceIn(0f, 1f) else 0f
                                val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                                drawRoundRect(Color.White.copy(alpha = 0.28f), cornerRadius = r)
                                drawRoundRect(Color.White.copy(alpha = 0.92f), size = androidx.compose.ui.geometry.Size(size.width * done, size.height), cornerRadius = r)
                            },
                    )
                    // 1.8.7 (owner, 2026-11-14), Canvas's "Keep lyrics showing": the line being sung stays over the picture
                    // while the controls are away, above the kept title, and goes as they come back. Not put together
                    // at all while the controls are up.
                    if (canvasLyricShown(canvasFades, canvasPrefs.lyrics, controlsUp)) CanvasLyricLine(
                        lyricsState, isPlaying && !covered,
                        Modifier.fillMaxWidth().testTag("canvasLyric")
                            .offset { IntOffset(0, titleTop().roundToPx()) }
                            .graphicsLayer {
                                translationY = keptDrop() - size.height - CANVAS_LYRIC_GAP.toPx()
                                alpha = 1f - ctl()
                            },
                    )

                    // ---- Lyrics and queue panels, under the collapsed header
                    if (lyricsOpen && panelsSettled) {
                        LyricsPanel(
                            lyricsState, isPlaying && !covered, lyricsControlsOpen,
                            onRevealControls = { lyricsControlsOpen = true },
                            onHideControls = { if (!controlsStay) lyricsControlsOpen = false },
                            modifier = Modifier.fillMaxSize().padding(top = HEADER_HEIGHT).graphicsLayer { alpha = panelFade },
                            onChangeSource = { showProviders = true },
                        )
                    }
                    if (statsOpen && panelsSettled) {
                        NerdStatsPanel(
                            Modifier.fillMaxSize().padding(top = HEADER_HEIGHT + 8.dp).graphicsLayer {
                                alpha = panelFade
                                translationY = (1f - panelFade) * 26.dp.toPx()
                            },
                        )
                    }
                    if (queueOpen && panelsSettled) {
                        InlineQueue(
                            onRevealPlayer = { queueControlsOpen = true },
                            onHidePlayer = { if (!controlsStay) queueControlsOpen = false },
                            onClose = { haptics.gestureEnd(); toggleQueue() },
                            onCollapse = onCollapse,
                            modifier = Modifier.fillMaxSize().padding(top = HEADER_HEIGHT + 8.dp).graphicsLayer {
                                alpha = panelFade
                                translationY = (1f - panelFade) * 26.dp.toPx()
                            },
                        )
                    }
                }

                // ------------------------------------------------ The deck
                // Cover layout: the deck stays away until the cover's tapped (the lyrics and queue bring it as before).
                val deckShown = (!lyricsOpen || lyricsControlsOpen || controlsStay) && (!queueOpen || queueControlsOpen || controlsStay) &&
                    (!deckOnTap || coverDeck || lyricsOpen || queueOpen || statsOpen || (videoHidesDeck && !isPlaying))
                AnimatedVisibility(
                    deckShown,
                    enter = expandVertically(tween(420, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) + fadeIn(tween(420)),
                    exit = shrinkVertically(tween(420, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) + fadeOut(tween(300)),
                ) {
                    // Settings → Controls & gestures → "Swipe up for the queue" (#200, #197): up on the controls opens the
                    // queue (from their right half) or the lyrics (left half); down closes whichever is open. One-handed,
                    // instead of reaching for the buttons or the top of the screen.
                    val swipes = if (!settings.behavior.panelSwipes) Modifier else Modifier.pointerInput(panelPlayer) {
                        var total = 0f
                        var fromRight = true
                        detectVerticalDragGestures(
                            onDragStart = { at -> total = 0f; fromRight = at.x > size.width / 2 },
                            onDragEnd = {
                                when {
                                    total < -PANEL_SWIPE_PX && !lyricsOpen && !queueOpen -> { haptics.gestureEnd(); if (fromRight) toggleQueue() else openLyrics() }
                                    total > PANEL_SWIPE_PX && queueOpen -> { haptics.gestureEnd(); toggleQueue() }
                                    total > PANEL_SWIPE_PX && lyricsOpen -> { haptics.gestureEnd(); closeLyrics() }
                                }
                            },
                        ) { change, amount -> change.consume(); total += amount }
                    }
                    // #259 (1.7.9.2): "Gestures anywhere on the player": the cover's swipes, double tap and long press work
                    // around the controls too (the buttons and bars keep their own taps and drags).
                    val coverGestures = when {
                        settings.behavior.panelSwipes -> Modifier
                        // #282: below the lyrics, the deck takes the cover's gestures. The lyrics are their own list above it,
                        // so scrolling them never reaches this.
                        lyricsOpen && !queueOpen && !statsOpen && settings.behavior.gesturesUnderLyrics ->
                            sleeveDrag(lyrics = false, queue = false, stats = false)
                                .then(tapsAndHolds(panelOpen = false, tapShowsDeck = false))
                                .then(sideSwipe(panelOpen = false))
                        !settings.behavior.gesturesEverywhere || lyricsOpen || queueOpen || statsOpen -> Modifier
                        else -> sleeveGesture.then(deckTapsAndHolds)
                    }
                    Column(
                        swipes.then(coverGestures).testTag("playerDeck").onSizeChanged { deckHeightPx = it.height }.graphicsLayer { alpha = ctl() }.inked(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // #293: closer together over a full-bleed picture ("More room for the picture").
                        val tightDeck = bleedRoomy && !lyricsOpen && !queueOpen && !statsOpen
                        val deckGap = if (compact) 6.dp else if (tightDeck) 8.dp else if (roomyCover) 12.dp else 18.dp
                        // With the lyrics open: Sing's one button at their lower right (1.7.8, V; their source is a line
                        // at their end), and the source as a button at the lower left when asked for (1.7.9).
                        // 1.9.0 Karaoke (preview): Sing's score, with "Score my singing" on.
                        if (lyricsOpen && !compactTight) KaraokePanel(song, Modifier.padding(bottom = 6.dp))
                        if (lyricsOpen && !compactTight) LyricsButtonsRow(song, lyricsState, onChangeSource = { showProviders = true }, onNeedsDownload = { showSing = true }, modifier = Modifier.padding(bottom = 6.dp))
                        // Minimal: play, and gestures for the rest (the lyrics and queue still have the whole deck).
                        if (layout == com.prism.music.data.prefs.PlayerLayout.MINIMAL && !lyricsOpen && !queueOpen && !statsOpen) {
                            MinimalPlay(isPlaying, buffering)
                            Spacer(Modifier.height(deckGap))
                        } else {
                            // The parts in the listener's order (Settings → Player → Arrange, 1.7.4); what's switched off
                            // elsewhere stays off.
                            // Small (#230): over the lyrics or the queue, only the progress, a smaller transport and the
                            // buttons (they switch between lyrics and queue), so the list keeps most of the screen.
                            // I291: in a compact window a panel open gets the room: the progress and the transport stay, the rest goes.
                            val compactPanel = compact && (lyricsOpen || queueOpen || statsOpen)
                            val small = ((lyricsOpen || queueOpen) && panelPlayer == com.prism.music.data.prefs.PanelPlayer.SMALL) || compactPanel
                            val parts = settings.player.deck.filter { it != com.prism.music.data.prefs.DeckPart.STRIP || (!lyricsOpen && settings.lyrics.onPlayer) }
                                .filter { !small || it == com.prism.music.data.prefs.DeckPart.SCRUBBER || it == com.prism.music.data.prefs.DeckPart.TRANSPORT || it == com.prism.music.data.prefs.DeckPart.BUTTONS }
                                // What's on the player (1.8.0): the progress bar and the buttons row can go too.
                                .filter { it != com.prism.music.data.prefs.DeckPart.SCRUBBER || settings.shows(PlayerPart.PROGRESS) }
                                .filter { it != com.prism.music.data.prefs.DeckPart.BUTTONS || settings.shows(PlayerPart.BUTTONS) }
                                // I291 (#809), a compact window: the volume bar and, with a panel up, the buttons row go; the
                                // current lyric stays one line, and in the very shortest windows goes too. What the listener hid stays hidden.
                                .filter { !compact || it != com.prism.music.data.prefs.DeckPart.VOLUME }
                                .filter { !compactTight || it != com.prism.music.data.prefs.DeckPart.STRIP }
                                .filter { !compactPanel || it != com.prism.music.data.prefs.DeckPart.BUTTONS }
                            // #329: what's hidden leaves no hole; the hidden volume bar's room is shared between the gaps.
                            val spacing = deckSpacing(parts, settings.shows(PlayerPart.VOLUME), small, tight = tightDeck || compact)
                            spacing.parts.forEachIndexed { i, part ->
                                when (part) {
                                    com.prism.music.data.prefs.DeckPart.STRIP -> CurrentLyricStrip(lyricsState, isPlaying && !covered && !controlsGone, overScrubber = stripOverScrubber(spacing.parts, i), singleLine = compact, onClick = openLyrics)
                                    com.prism.music.data.prefs.DeckPart.SCRUBBER -> PlayheadScrubber(position, pc.shownDuration) {
                                        // Settings → Player → "Stream quality" hides it (the full stats stay in the ⋯ menu).
                                        // In a song's opening seconds the middle offers its best part instead, while it's still ahead.
                                        // Q0 (1.8.8.5): nothing during a skip-blend; until the hand-over the stream is still the old song's.
                                        if (!SingWord() && !BestPartChip() && settings.showQuality && skippingTo == null) QualityLabel(Modifier.align(Alignment.Center), selected = statsOpen) { toggleStats() }
                                    }
                                    com.prism.music.data.prefs.DeckPart.TRANSPORT ->
                                        TransportRow(
                                            isPlaying, buffering, previousEnabled = hasPrevious || pastStart, nextEnabled = hasNext, compact = small || tightDeck || compact, snug = compact, episode = song.isEpisode,
                                            skips = settings.shows(PlayerPart.PREV_NEXT),
                                        )
                                    com.prism.music.data.prefs.DeckPart.VOLUME -> VolumeRow(volume)
                                    com.prism.music.data.prefs.DeckPart.BUTTONS -> PlayerActionRow(
                                        lyricsOpen, queueOpen, videoMode, videoAvailable,
                                        onToggleLyrics = { if (lyricsOpen) closeLyrics() else openLyrics() },
                                        onToggleQueue = toggleQueue,
                                        onVideoMode = { pc.setVideoMode(it) },
                                        episode = song.isEpisode,
                                        onButton = onButton,
                                    )
                                }
                                // The gaps the deck always had after each part (none after the last); Small keeps them tight.
                                spacing.gaps.getOrNull(i)?.let { Spacer(Modifier.height(it)) }
                            }
                            Spacer(Modifier.height((if (small) 6.dp else deckGap) + spacing.below))
                        }
                        val smallDeck = (lyricsOpen || queueOpen) && panelPlayer == com.prism.music.data.prefs.PanelPlayer.SMALL
                        // The device line, with the sleep timer beside it while one is set (on its own when the line is hidden).
                        if (smallDeck || compact) SleepBadge()
                        else if (settings.showOutputDevice) Row(verticalAlignment = Alignment.CenterVertically) {
                            OutputCaption()
                            SleepBadge(Modifier.padding(start = 8.dp))
                        } else {
                            SleepBadge()
                            if (!roomyCover && !tightDeck) Spacer(Modifier.height(14.dp))
                        }
                        Spacer(Modifier.height(if (smallDeck) 6.dp else deckGap))
                    }
                }
                // The controls away over the lyrics or the queue: a swipe up from the bottom edge brings them back (a tap
                // on the lyrics or the queue does too).
                if (!deckShown && (lyricsOpen || queueOpen)) Box(
                    Modifier.fillMaxWidth().height(40.dp).pointerInput(Unit) {
                        var total = 0f
                        detectVerticalDragGestures(
                            onDragStart = { total = 0f },
                            onDragEnd = { if (total < -40f) { lyricsControlsOpen = true; queueControlsOpen = true } },
                        ) { change, amount -> change.consume(); total += amount }
                    },
                )
            }
        }
        // The controls away over a full-screen canvas: a tap anywhere brings them back (and presses nothing under it);
        // the swipes still skip and close.
        if (canvasQuiet && !wide) Box(
            Modifier.fillMaxSize().testTag("canvasWake").then(skipGesture).then(dismissGesture)
                .pointerInput(Unit) { detectTapGestures(onTap = { canvasTouches.tryEmit(Unit) }) },
        )
        // #250 on Android 15 and later, where a window's navigation bar color isn't drawn: the band is the player's own.
        if (drawsNavBand(android.os.Build.VERSION.SDK_INT, navBand)) PlayerNavBand(inkLight, Modifier.align(Alignment.BottomCenter))
    }
    }

    playerSheets()
}

/** The "Theme" player background: a deep wash of the accent color, lighter at the top. */
@Composable
internal fun ThemeBackdrop() {
    val scheme = MaterialTheme.colorScheme
    fun Color.deep(f: Float) = Color(red * f, green * f, blue * f, 1f)
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(scheme.primary.deep(0.55f), scheme.tertiary.deep(0.28f), Color.Black.copy(alpha = 0.92f).compositeOver(scheme.primary.deep(0.1f))))
        ),
    )
}

/**
 * The background picked for Home in Appearance → Backgrounds. The player is always dark (white text and
 * controls), so the background is drawn in its dark version whatever the app's theme, under a veil whose
 * strength [show] sets, heavier toward the controls at the bottom.
 */
@Composable
internal fun AppearanceBackdrop(show: Float) {
    val s = com.prism.music.ui.theme.LocalAppSettings.current
    // The player's own pick (1.7.4), else Home's.
    val (style, photo) = com.prism.music.ui.theme.Backdrop.parse(
        s.backdrops[com.prism.music.ui.theme.PLAYER_BACKDROP] ?: s.backdrops[com.prism.music.ui.theme.BackdropScreen.HOME.name],
    )
    val primary = MaterialTheme.colorScheme.primary
    val darkScheme = remember(primary) { com.prism.music.ui.theme.schemeFromSeed(primary, dark = true, pureBlack = false) }
    val veil = 1f - show
    MaterialTheme(colorScheme = darkScheme) {
        androidx.compose.runtime.CompositionLocalProvider(com.prism.music.ui.theme.LocalIsDark provides true) {
            Box(Modifier.fillMaxSize().background(darkScheme.background)) {
                com.prism.music.ui.theme.BackdropLayer(
                    style, photo, dim = 0.7f * veil, motion = s.backdropMotion && !s.reduceMotion, modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.10f * veil), 0.55f to Color.Black.copy(alpha = 0.18f * veil + 0.04f),
                            1f to Color.Black.copy(alpha = 0.45f * veil + 0.18f)),
                    ),
                )
            }
        }
    }
}

@Composable
internal fun VideoChip(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = Color.White, modifier = Modifier.size(20.dp)) }
}

/**
 * The main player's video, drawn on a TextureView so it composes with the layout. [bottomFade]: the share of its
 * height, from the bottom, over which it dissolves into what's behind (the full-bleed video, #120).
 */
@OptIn(UnstableApi::class)
@Composable
fun MusicVideoSurface(modifier: Modifier, fill: Boolean, bottomFade: Float = 0f, alpha: () -> Float = { 1f }, edgeFade: Float = 0f) {
    val pc = LocalContainer.current.player
    AndroidView(
        factory = { ctx ->
            FadingFrame(ctx).apply {
                refit = { (tag as? VideoEdgeFader)?.apply() }
                tag = VideoEdgeFader(this)
                addView((LayoutInflater.from(ctx).inflate(R.layout.texture_player, this, false) as PlayerView).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    setKeepContentOnPlayerReset(true)
                    player = pc.player
                })
                // The fade's gradient is as tall as the view: laid out again, it's made again.
                addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    if (bottom - top != oldBottom - oldTop || right - left != oldRight - oldLeft) (v as FadingFrame).refit?.invoke()
                }
            }
        },
        update = { frame ->
            val view = frame.getChildAt(0) as PlayerView
            view.resizeMode = resizeModeFor(fill)
            if (view.player !== pc.player) view.player = pc.player
            frame.alpha = alpha()
            (frame.tag as VideoEdgeFader).set(pc.player, fill, bottomFade, edgeFade)
        },
        onRelease = { (it.tag as VideoEdgeFader).set(null, false, 0f, 0f); (it.getChildAt(0) as PlayerView).player = null },
        modifier = modifier,
    )
}

/** The share of the video's own height, from its bottom, that dissolves into the player's background (I267). */
internal const val VIDEO_EDGE_FADE = 0.15f

/** [videoEdgeFade]'s answer: the fade's [share] of the area's height, ending [inset] (a share of the height) above its bottom. */
internal data class EdgeFade(val share: Float, val inset: Float)

/**
 * I267: no hard line where the music video's bottom edge meets the player's gradient. A video that reaches the bottom of
 * its area (cropped to fill it, or as wide as the area is tall) fades over its last [fade] of the area. One that is
 * shorter (fitted, with the player's background above and below it) fades over its own last [fade], ending at its
 * own bottom, which is [EdgeFade.inset] above the area's. [videoAspect] 0 = not known yet: taken as filling.
 */
internal fun videoEdgeFade(fill: Boolean, videoAspect: Float, areaW: Float, areaH: Float, fade: Float = VIDEO_EDGE_FADE): EdgeFade {
    if (fade <= 0f || areaH <= 0f) return EdgeFade(0f, 0f)
    val videoH = if (fill || videoAspect <= 0f || areaW <= 0f) areaH else minOf(areaH, areaW / videoAspect)
    if (videoH >= areaH - 0.5f) return EdgeFade(fade, 0f)
    return EdgeFade(fade * videoH / areaH, (areaH - videoH) / 2f / areaH)
}

/** Works the video surface's bottom fade out as the video, the area and the settings change (and applies it). */
private class VideoEdgeFader(private val frame: FadingFrame) : androidx.media3.common.Player.Listener {
    private var player: androidx.media3.common.Player? = null
    private var aspect = 0f
    private var fill = false
    private var bottomFade = 0f
    private var edgeFade = 0f

    fun set(player: androidx.media3.common.Player?, fill: Boolean, bottomFade: Float, edgeFade: Float) {
        if (player !== this.player) {
            this.player?.removeListener(this)
            this.player = player
            player?.addListener(this)
            aspect = player?.videoSize?.let(::aspectOf) ?: 0f
        }
        this.fill = fill; this.bottomFade = bottomFade; this.edgeFade = edgeFade
        apply()
    }

    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) { aspect = aspectOf(videoSize); apply() }

    private fun aspectOf(v: androidx.media3.common.VideoSize): Float = if (v.height > 0) v.width * v.pixelWidthHeightRatio / v.height else 0f

    fun apply() {
        val e = if (bottomFade > 0f) EdgeFade(bottomFade, 0f)
        else videoEdgeFade(fill, aspect, frame.width.toFloat(), frame.height.toFloat(), edgeFade)
        frame.wanted = e.share; frame.wantedInset = e.inset
        if (android.os.Build.VERSION.SDK_INT >= 31) frame.bottomFade(e.share, e.inset) else { frame.inset = e.inset; frame.fade = e.share }
    }
}

/** How a video is laid in its view: [fill] crops it to cover the view (zoom), else the whole picture fits (#805). */
@OptIn(UnstableApi::class)
internal fun resizeModeFor(fill: Boolean): Int =
    if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT

/** True while Prism is a picture-in-picture window (provided by MainActivity). */
val LocalPip = androidx.compose.runtime.compositionLocalOf { false }

/**
 * Edge-to-edge landscape video with tap-to-show controls. In picture-in-picture ([pip]) it's the
 * video alone: Android draws the window's own controls (from the media session) over it.
 */
@Composable
private fun FullscreenVideo(song: Song, forceLandscape: Boolean, pip: Boolean = false, onExit: () -> Unit, lyricsState: LyricsState? = null, onOpenLyrics: () -> Unit = {}) {
    val pc = LocalContainer.current.player
    val view = LocalView.current
    val activity = view.context as? Activity
    val isPlaying by pc.isPlaying.collectAsState()
    var controls by remember { mutableStateOf(true) }
    val position = rememberPositionState(fast = false)
    val prefs = LocalContainer.current.settings
    val fillSetting = com.prism.music.ui.theme.LocalAppSettings.current.player.videoFillFullscreen
    DisposableEffect(forceLandscape) {
        val window = activity?.window
        val ctl = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousOrientation = activity?.requestedOrientation
        if (forceLandscape) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            // Back to the bars as the settings have them (#115: the status bar may stay hidden).
            com.prism.music.ui.components.SystemBars.apply(ctl, com.prism.music.ui.components.SystemBars.hidden(prefs.current))
            if (forceLandscape) activity?.requestedOrientation = previousOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    LaunchedEffect(controls, isPlaying) { if (controls && isPlaying) { delay(3500); controls = false } }
    // #422: a swipe down leaves full screen, as its exit button does (not in picture-in-picture, which has no gestures).
    val leaveAfter = with(androidx.compose.ui.platform.LocalDensity.current) { SidewaysVideo.SWIPE_DOWN_DP.dp.toPx() }
    val exit by androidx.compose.runtime.rememberUpdatedState(onExit)
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onTap = { controls = !controls }, onDoubleTap = { pc.togglePlay() }) }
            .then(if (pip) Modifier else Modifier.pointerInput(leaveAfter) {
                var pulled = 0f
                detectVerticalDragGestures(
                    onDragStart = { pulled = 0f },
                    onDragEnd = { if (SidewaysVideo.swipeLeaves(pulled, leaveAfter)) exit() },
                ) { change, dy -> pulled += dy; change.consume() }
            }),
    ) {
        MusicVideoSurface(Modifier.fillMaxSize(), fill = fillSetting)
        // 1.8.9.5 (L1): the captions, above the scrubber while the controls show; none in picture-in-picture (too small).
        if (lyricsState != null && !pip) VideoCaption(lyricsState, isPlaying, controlsShown = controls, onOpenLyrics, Modifier.align(Alignment.BottomCenter))
        AnimatedVisibility(controls && !pip, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))) {
                Column(Modifier.align(Alignment.TopStart).padding(24.dp)) {
                    Text(song.title, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    Text(song.artistText, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                }
                Box(
                    Modifier.align(Alignment.TopEnd).padding(16.dp).size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)).clickable(onClick = onExit),
                    contentAlignment = Alignment.Center,
                ) { Icon(PrismIcons.FullscreenExit, tr(R.string.exit_full_screen), tint = Color.White) }
                // #805: Fill / Fit, the same choice as the setting (Settings, Player, Screen).
                Box(Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 72.dp).testTag("fullscreenFill")) {
                    VideoChip(PrismIcons.AspectRatio, if (fillSetting) tr(R.string.fit_video) else tr(R.string.fill)) { prefs.setVideoFillFullscreen(!fillSetting) }
                }
                Box(
                    Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f))
                        .clickable(remember { MutableInteractionSource() }, indication = null) { pc.togglePlay() },
                    contentAlignment = Alignment.Center,
                ) { Icon(if (isPlaying) PrismIcons.Pause else PrismIcons.Play, tr(R.string.play_pause), tint = Color.White, modifier = Modifier.size(44.dp)) }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 32.dp, vertical = 16.dp)) {
                    PlayheadScrubber(position, pc.shownDuration)
                }
            }
        }
    }
}

/** The last double-tap seek on the cover (#79): which way, how many taps in a row, and when (to time the label out). */
/** A seek shown over the cover: [steps] in a row of [step] seconds each, back or [ahead]. */
internal data class SeekFlash(val ahead: Boolean, val steps: Int, val at: Long, val step: Int = 10)

/** "−10 s" / "+10 s" over the cover's side while double-taps seek. */
@Composable
internal fun SeekLabel(f: SeekFlash, modifier: Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!f.ahead) Icon(PrismIcons.Previous, null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(
            (if (f.ahead) "+" else "−") + "${f.steps * f.step} s",
            color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 6.dp),
        )
        if (f.ahead) Icon(PrismIcons.Next, null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

/**
 * "Covers blend too" (1.7.8, A6, after Apple Music): while a crossfade plays into [songId], the ending song's cover lies
 * over it and fades away over the blend, so the cover changes with the sound instead of at the blend's start. With
 * Reduce motion it simply switches halfway. Nothing is drawn otherwise.
 */
@Composable
private fun BlendingCover(songId: String, modifier: Modifier) {
    // 1.8.8: on skip-blends too ([blendingFrom]); its alpha read in the layer, not on every step of the blend.
    val (from, over) = blendingFrom(songId) ?: return
    BlendOver(over, modifier) {
        coil3.compose.AsyncImage(hiRes(from.thumbnail, 1200), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

/**
 * The status bar's room at the top, also while it's hidden (Hide status bar): the player keeps its place and only the bar
 * goes (the owner, 1.8.0: it moved the whole player up).
 */
@kotlin.OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun statusBarRoom(): WindowInsets = WindowInsets.statusBarsIgnoringVisibility

/**
 * The player's title under the cover: a size under headlineMedium (#41; a tenth under, so longer titles fit before they
 * scroll), at Settings → Player → Title's size and weight.
 */
internal fun playerTitleStyle(type: androidx.compose.material3.Typography, settings: com.prism.music.data.prefs.AppSettings): androidx.compose.ui.text.TextStyle {
    val titleScale = settings.player.titleSize.scale
    return type.headlineMedium.let { it.copy(fontSize = it.fontSize * 0.9f * titleScale, lineHeight = it.lineHeight * 0.9f * titleScale, fontWeight = settings.type.playerTitleWeight.title ?: it.fontWeight) }
}

/**
 * What a tap does on the small cover beside the title while a panel is open. Over the queue or the stats, and over the
 * lyrics with [tapPlays] off (Settings → Gestures & buttons, "Tap the small cover to play or pause", off by default), a
 * tap closes the panels ([onClose]), as always. Over the lyrics with it on (#464, 1.8.5), [lyricsCoverTaps]. With no
 * panel open, nothing (the big cover's own gestures are set elsewhere).
 */
@Composable
internal fun Modifier.smallCoverTaps(
    lyricsOpen: Boolean, otherPanelOpen: Boolean, tapPlays: Boolean, isPlaying: Boolean,
    onPlayPause: () -> Unit, onClose: () -> Unit,
    /** The song's title, which a screen reader reads for the cover (1.8.9.5, C47: it was a tap target with no name). */
    name: String? = null,
): Modifier = when {
    lyricsOpen && !otherPanelOpen && tapPlays -> lyricsCoverTaps(isPlaying, onPlayPause, onClose).named(name)
    lyricsOpen || otherPanelOpen -> clickable { onClose() }.named(name)
    else -> this
}

private fun Modifier.named(name: String?): Modifier = if (name == null) this else semantics { contentDescription = name }

/**
 * Single tap, double tap and long press on the player's cover (1.8.9.5, I37 #624):
 * - When [tapShowsDeck] is true (Cover layout or full-screen video hiding the deck), a single tap still shows/hides
 *   the controls so they remain reachable.
 * - Otherwise, a single tap runs [coverTap] (when not [PlayerGesture.NONE]).
 * - Double tap and long press behave as before.
 */
internal fun Modifier.coverTapsAndHolds(
    panelOpen: Boolean,
    tapShowsDeck: Boolean,
    coverTap: com.prism.music.data.prefs.PlayerGesture,
    doubleTap: com.prism.music.data.prefs.PlayerGesture,
    longPress: com.prism.music.data.prefs.PlayerGesture,
    seekStep: Int,
    onToggleDeck: () -> Unit,
    onTapGesture: (com.prism.music.data.prefs.PlayerGesture) -> Unit,
    onSeekSide: (ahead: Boolean) -> Unit,
    onDoubleTapGesture: (com.prism.music.data.prefs.PlayerGesture) -> Unit,
    onLongPressGesture: (com.prism.music.data.prefs.PlayerGesture) -> Unit,
    nowMs: () -> Long = { android.os.SystemClock.uptimeMillis() },
): Modifier = pointerInput(panelOpen, seekStep, coverTap, doubleTap, longPress, tapShowsDeck) {
    if (panelOpen) return@pointerInput
    val none = com.prism.music.data.prefs.PlayerGesture.NONE
    val seekSides = doubleTap == com.prism.music.data.prefs.PlayerGesture.SEEK_SIDES
    val tapActive = tapShowsDeck || coverTap != none
    if (!tapActive && doubleTap == none && longPress == none) return@pointerInput
    // A quick third tap after a seeking double tap seeks again in its own half (as YouTube's does), not the cover tap.
    var lastSeekAt = Long.MIN_VALUE
    var pressedAt = 0L
    fun chained() = seekSides && lastSeekAt != Long.MIN_VALUE && pressedAt - lastSeekAt <= SEEK_CHAIN_MS
    detectTapGestures(
        onPress = { pressedAt = nowMs() },
        // Taps in a row seek too, so a tap that follows the chain is wanted even with the cover tap off.
        onTap = if (!tapActive && !seekSides) null else { at ->
            if (chained()) {
                lastSeekAt = nowMs()
                onSeekSide(at.x > size.width / 2)
            } else if (tapShowsDeck) onToggleDeck()
            else if (coverTap != none) onTapGesture(coverTap)
        },
        onDoubleTap = if (doubleTap == none) null else { at ->
            if (seekSides) {
                lastSeekAt = nowMs()
                onSeekSide(at.x > size.width / 2)
            } else onDoubleTapGesture(doubleTap)
        },
        onLongPress = if (longPress == none) null else { _ -> onLongPressGesture(longPress) },
    )
}

/** How long after a seeking double tap another single tap still seeks (the seek label's window). */
internal const val SEEK_CHAIN_MS = 750L

/** How long the seek label stays: the chain window plus a double tap's wait, so a third tap adds to it (I37, A16 check). */
internal const val SEEK_LABEL_MS = SEEK_CHAIN_MS + 400L

/** Full bleed artwork is drawn only in layouts that read it: not Vinyl, not Cassette, not the wide player. */
internal fun fullBleedShowsIn(layout: com.prism.music.data.prefs.PlayerLayout, wide: Boolean): Boolean =
    !wide && layout != com.prism.music.data.prefs.PlayerLayout.VINYL && layout != com.prism.music.data.prefs.PlayerLayout.CASSETTE

/**
 * #464 (1.8.5): the small cover beside the title while the lyrics are open, with "Tap the small cover to play or pause"
 * on. A tap plays or pauses (the lyrics stay up); a long press closes the lyrics, as a tap on it does with the switch
 * off. Nothing else is set on it there (the cover's own double tap, long press and swipes are for the big cover, and
 * wait while a panel is open).
 */
@Composable
internal fun Modifier.lyricsCoverTaps(isPlaying: Boolean, onPlayPause: () -> Unit, onClose: () -> Unit): Modifier {
    val haptics = com.prism.music.ui.theme.rememberHaptics()
    return combinedClickable(
        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
        indication = null,
        onClickLabel = if (isPlaying) tr(R.string.widget_pause) else tr(R.string.widget_play),
        onLongClickLabel = tr(R.string.close_lyrics),
        onLongClick = { haptics.click(); onClose() },
    ) { haptics.click(); onPlayPause() }
}

/**
 * The sign on the small cover after a tap plays or pauses over the lyrics (#464). [pausing]: the tap paused, so it
 * shows the pause sign. Taken from the state at the tap, not from the player's, which changes a moment later: drawn
 * from the player's, it showed the play sign first and then the pause sign (#551).
 */
internal data class PlayFlash(val at: Long, val pausing: Boolean)

/** The [PlayFlash] for a tap made while [wasPlaying]. */
internal fun playFlashAfterTap(wasPlaying: Boolean, at: Long = System.nanoTime()) = PlayFlash(at, pausing = wasPlaying)

@Composable
internal fun PlayFlashSign(flash: PlayFlash, shape: androidx.compose.ui.graphics.Shape, modifier: Modifier = Modifier) {
    Box(modifier.clip(shape).background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
        Icon(
            if (flash.pausing) PrismIcons.Pause else PrismIcons.Play, null, tint = Color.White,
            modifier = Modifier.size(22.dp).testTag(if (flash.pausing) "playFlashPause" else "playFlashPlay"),
        )
    }
}

/**
 * The cover's sideways swipe (Settings → Gestures & buttons): a drag past 72 dp to the left runs [gesture] (true),
 * to the right [gesture] (false), through [onGesture]. [onFollow] has the distance dragged (0 toward a swipe set to
 * Nothing, #222), [onThreshold] fires as the drag crosses the line either way (not toward Nothing), [onRelease] when
 * the finger lifts (true) or the drag is cancelled (false). The player's cover, its deck under the lyrics (#282) and
 * the title row over the lyrics (#551) share it.
 */
internal fun Modifier.sideSwipeGesture(
    enabled: Boolean,
    gesture: (toLeft: Boolean) -> com.prism.music.data.prefs.PlayerGesture,
    onFollow: (Float) -> Unit = {},
    onThreshold: () -> Unit = {},
    onRelease: (ended: Boolean) -> Unit = {},
    onGesture: (com.prism.music.data.prefs.PlayerGesture) -> Unit,
): Modifier = pointerInput(enabled) {
    if (!enabled) return@pointerInput
    val none = com.prism.music.data.prefs.PlayerGesture.NONE
    var total = 0f
    val threshold = 72.dp.toPx()
    detectHorizontalDragGestures(
        onDragStart = { total = 0f },
        onDragCancel = { onRelease(false) },
        onDragEnd = {
            val g = when {
                total <= -threshold -> gesture(true)
                total >= threshold -> gesture(false)
                else -> none
            }
            if (g != none) onGesture(g)
            onRelease(true)
        },
    ) { _, d ->
        val off = gesture(total + d < 0f) == none
        if (!off && (kotlin.math.abs(total) < threshold) != (kotlin.math.abs(total + d) < threshold)) onThreshold()
        total += d
        onFollow(if (off) 0f else total)
    }
}

/** The artists' line under the player's title, a size smaller than it (#41). */
internal fun playerArtistStyle(type: androidx.compose.material3.Typography, settings: com.prism.music.data.prefs.AppSettings): androidx.compose.ui.text.TextStyle =
    type.bodyLarge.let { it.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = settings.type.playerTitleWeight.artist ?: it.fontWeight) }

/**
 * How tall the title and artist block under the cover (and in the header over the lyrics and the queue) is: 60 dp, or
 * as much as its two lines need when that's more. #464 (1.8.4.1): in a tall font (Nothing's NDot as the app's and the
 * titles' font) or a larger text size, the title took its height and the artist line got what was left of a fixed 60 dp,
 * so it was cut off at the bottom. Both lines are counted even when one is hidden (the header over the lyrics shows
 * both), so the cover doesn't change size as the player closes into it.
 */
@Composable
internal fun playerHeaderHeight(
    title: String,
    titleStyle: androidx.compose.ui.text.TextStyle,
    artist: String,
    artistStyle: androidx.compose.ui.text.TextStyle,
): Dp {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 4)
    val density = LocalDensity.current
    val needed = remember(title, titleStyle, artist, artistStyle, density, measurer) {
        fun line(text: String, style: androidx.compose.ui.text.TextStyle) =
            measurer.measure(text, style, maxLines = 1, softWrap = false).size.height
        with(density) { (line(title, titleStyle) + line(artist, artistStyle)).toDp() }
    }
    return maxOf(HEADER_HEIGHT, needed)
}

/**
 * I89: resets the Canvas artwork to the new song's cached canvas (or null) the moment [songId] changes, so the
 * previous song's loop or animated cover never lingers under the new title while async lookup runs.
 *
 * [load] runs only while Prism is on screen. Compose goes on recomposing with the activity stopped (another app in front,
 * the screen off), so each skip from the notification looked up, downloaded and decoded a loop nobody saw (1.8.9, most
 * of Prism's battery on mobile data). Off screen a new song gets no canvas, not even a cached one (the player would start
 * a decoder for it); the song already up keeps its own, paused. Back on screen the song is looked up as usual, unless
 * that was already done for it, so a loop that was up stays up.
 */
@Composable
internal fun rememberSongCanvas(
    songId: String,
    cached: CanvasArtwork?,
    vararg keys: Any?,
    load: suspend kotlinx.coroutines.CoroutineScope.(shown: () -> CanvasArtwork?, show: (CanvasArtwork?) -> Unit) -> Unit,
): CanvasArtwork? {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val onScreen by remember(lifecycle) { derivedStateOf { lifecycle.value.isAtLeast(Lifecycle.State.STARTED) } }
    val asked = listOf(songId, *keys)
    // What the last finished [load] was for.
    val loaded = remember { arrayOfNulls<List<Any?>>(1) }
    val produced by produceState(songId to cached.takeIf { onScreen }, songId, *keys, onScreen) {
        if (!onScreen) {
            if (value.first != songId) { value = songId to null; loaded[0] = null }
            return@produceState
        }
        if (loaded[0] == asked) return@produceState
        value = songId to cached
        load({ value.second }, { value = songId to it })
        // Cut off by leaving the screen: not done, so it's asked again on the way back.
        ensureActive()
        loaded[0] = asked
    }
    return if (produced.first == songId) produced.second else cached.takeIf { onScreen }
}

/**
 * C13: keys the player's cover [AsyncImage] on [artUrl] so a song change to a different cover immediately drops the
 * previous song's loaded painter instead of showing the old cover under the new title until Coil transitions to
 * Loading. Consecutive songs sharing the same [artUrl] (same album) keep the same [AsyncImage] with no flicker.
 */
@Composable
internal fun PlayerCoverImage(
    artUrl: String?,
    artRequest: coil3.request.ImageRequest,
    onLoaded: () -> Unit,
    modifier: Modifier = Modifier,
    imageLoader: coil3.ImageLoader = coil3.SingletonImageLoader.get(coil3.compose.LocalPlatformContext.current),
) {
    androidx.compose.runtime.key(artUrl) {
        AsyncImage(
            model = artRequest,
            contentDescription = null,
            imageLoader = imageLoader,
            contentScale = ContentScale.Crop,
            onState = { if (it is AsyncImagePainter.State.Success) onLoaded() },
            modifier = modifier,
        )
    }
}

/**
 * Whether the deck over the lyrics goes by itself after a few seconds: not while the volume or Sing's slider is held, the
 * controls are set to stay, or Sing's score is running (1.9.0 Karaoke: the score is in the deck, and the microphone only
 * listens while it's on screen).
 */
internal fun lyricsDeckHides(
    lyricsOpen: Boolean, controlsOpen: Boolean, volumeDragging: Boolean, singControls: Boolean, controlsStay: Boolean, karaokeScoring: Boolean,
): Boolean = lyricsOpen && controlsOpen && !volumeDragging && !singControls && !controlsStay && !karaokeScoring
