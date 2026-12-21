package desktop.ui.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.AppContainer
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.lyrics.LyricsTranslator
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalWindowLayout
import com.prism.music.ui.theme.rememberWindowLayout
import desktop.player.PlayerState
import desktop.ui.components.LocalDesktopImageLoader

/**
 * The real parts the desktop hands the phone's shared drawing: its lyric services and the lyrics' translation, on the
 * computer's own connection. Provided by desktop.app.Main; tests and previews leave them out (nothing then reaches the
 * network: see com.prism.music.AppContainer).
 */
class SharedParts(
    val lyrics: (() -> LyricsRepository)? = null,
    val translator: (() -> LyricsTranslator)? = null,
    /** The lyric tools (sync it yourself, LRCLIB, share cards); null hides them (tests and previews). */
    val lyricTools: desktop.lyrics.LyricTools? = null,
)

val LocalSharedParts = staticCompositionLocalOf { SharedParts() }

/**
 * Feeds the phone's shared drawing (the lyrics renderer, the player's and the pages' backgrounds, the ambient frost) what
 * it reads from the app on the phone: the container ([LocalContainer]) with the settings, the playing song and its exact
 * place, a lyric line's seek; the window's shape ([LocalWindowLayout]); and the desktop's picture loader for its covers.
 * [content] is drawn inside it. One container for the window: the lyric clock and the backgrounds' caches live on.
 */
@Composable
fun SharedDrawing(
    state: PlayerState,
    positionNow: () -> Long,
    onSeek: (Long) -> Unit,
    /** The song played last, for the Ambient frost when nothing plays (the phone's library.recent). */
    lastPlayed: com.prism.music.data.model.Song? = null,
    content: @Composable () -> Unit,
) {
    val parts = LocalSharedParts.current
    val container = remember(parts) { AppContainer(lyrics = parts.lyrics, translator = parts.translator) }
    val settings = LocalAppSettings.current
    val seek by rememberUpdatedState(onSeek)
    val now by rememberUpdatedState(positionNow)
    // Kept in step every time this composes; the clock reads the place itself, every frame, through positionNow.
    container.settings.set(settings)
    container.player.update(state.current, state.playing)
    container.library.recent.value = listOfNotNull(lastPlayed)
    container.player.positionNow = { now() }
    container.player.onSeek = { seek(it) }
    // Settings → Lyrics & Sing → timing: the lyrics run this far ahead of (or behind) the song, every song.
    container.player.setLyricShift(settings.behavior.lyricsOffsetMs.toLong())
    // The lyric clock runs at the song's speed (Settings → Playback's default speed).
    container.player.speed = state.speed
    // A place that changes while paused is a seek: the lyric clock, standing still, moves with it (the phone's jumps).
    // Playing, the clock catches a jump by itself (more than a quarter second off is taken at once).
    LaunchedEffect(state.positionMs, state.current?.id) {
        if (!state.playing) container.player.jumped()
    }
    val loader = LocalDesktopImageLoader.current
    val squareVideo = settings.squareVideoCovers
    SideEffect { coil3.DesktopImages.load = loader?.let { l -> { url: String -> l.load(url, squareVideo) } } }
    CompositionLocalProvider(
        LocalContainer provides container,
        LocalWindowLayout provides rememberWindowLayout(),
        content = content,
    )
}
