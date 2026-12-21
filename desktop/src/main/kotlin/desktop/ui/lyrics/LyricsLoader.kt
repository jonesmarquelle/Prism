package desktop.ui.lyrics

import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LyricsSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads lyrics for the playing song off the UI thread.
 * Kept behind a small interface so UI tests can supply a fake without touching the network.
 */
fun interface LyricsLoader {
    suspend fun load(song: Song): Lyrics?

    companion object {
        val None: LyricsLoader = LyricsLoader { null }
    }
}

/**
 * Real desktop lyrics loader backed by Prism's shared [LyricsRepository].
 * Respects `AppSettings.lyricsSources` order and caches through `LyricsDao`.
 */
class RepositoryLyricsLoader(private val repository: LyricsRepository) : LyricsLoader {
    override suspend fun load(song: Song): Lyrics? = withContext(Dispatchers.IO) {
        try {
            repository.auto(song)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

/** Short, plain user-facing label for a lyrics source. */
fun LyricsSource.displayLabel(): String = when (this) {
    LyricsSource.APPLE -> "Better Lyrics"
    LyricsSource.LYRICSPLUS -> "LyricsPlus"
    LyricsSource.BINI -> "Bini"
    LyricsSource.QQ -> "QQ Music"
    LyricsSource.LRCLIB -> "LRCLIB"
    LyricsSource.NETEASE -> "NetEase"
    LyricsSource.KUGOU -> "KuGou"
    LyricsSource.UNISON -> "Unison"
    LyricsSource.YTMUSIC -> "YouTube Music"
    LyricsSource.GENIUS -> "Genius"
    LyricsSource.EMBEDDED -> com.prism.music.tr(com.prism.music.R.string.d_lyrics_embedded)
    LyricsSource.USER -> com.prism.music.tr(com.prism.music.R.string.d_lyrics_synced_by_you)
}

/** Footer summary shown small at the bottom of the lyrics pane. */
fun lyricsFooterLabel(lyrics: Lyrics): String {
    val kind = when {
        lyrics.wordSynced -> com.prism.music.tr(com.prism.music.R.string.d_lyrics_word_synced)
        lyrics.synced -> com.prism.music.tr(com.prism.music.R.string.d_lyrics_synced)
        else -> com.prism.music.tr(com.prism.music.R.string.d_lyrics_plain)
    }
    return "$kind · ${lyrics.source.displayLabel()}"
}
