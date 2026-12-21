package desktop.data.extras

import android.content.FilePrefsContext
import com.prism.music.data.SongVersions
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.SongItem
import com.prism.music.data.stream.StreamResolver
import desktop.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File

/** YouTube Music's answers for the song extras (the phone's calls, as they are). */
class YouTubeExtrasSource(private val ytm: YouTubeMusic) : ExtrasSource {
    override suspend fun credits(songId: String) = withContext(Dispatchers.IO) { ytm.credits(songId) }
    override suspend fun facts(songId: String) = withContext(Dispatchers.IO) { ytm.songFacts(songId) }
    override suspend fun search(query: String) = withContext(Dispatchers.IO) {
        coroutineScope {
            val songs = async { runCatching { ytm.search(query, SearchFilter.SONGS).items }.getOrDefault(emptyList()) }
            val videos = async { runCatching { ytm.search(query, SearchFilter.VIDEOS).items }.getOrDefault(emptyList()) }
            (songs.await() + videos.await()).filterIsInstance<SongItem>().map { it.song }
        }
    }
}

object SongExtrasSetup {
    /**
     * The song extras for this run: own covers in `<data>\covers`, version picks and own best parts in the phone's prefs
     * files (`<data>\prefs\song_versions.json`, `best_part_mine.json`). A version picked plays through [resolver]'s
     * hook (the phone's own), and the song playing now starts again as it, where it was.
     */
    fun create(dataDir: File, ytm: YouTubeMusic, player: PlayerController, resolver: StreamResolver?, plays: suspend (String) -> Int): SongExtras {
        val prefs = FilePrefsContext.shared(File(dataDir, "prefs"))
        val versions = SongVersions(prefs.getSharedPreferences(VERSIONS, 0))
        resolver?.versionOf = { versions.streamedOf(it) }
        return SongExtras(
            covers = OwnCovers(File(dataDir, COVERS)),
            versions = versions,
            bestParts = OwnBestParts(prefs.getSharedPreferences(BEST_PARTS, 0)),
            source = YouTubeExtrasSource(ytm),
            plays = plays,
            replay = { id -> replayIfCurrent(player, id) },
        )
    }

    /** The song [id] plays again from where it is (its version changed), if it's the one playing. */
    fun replayIfCurrent(player: PlayerController, id: String) {
        if (player.state.value.current?.id == id) player.reloadCurrent(id)
    }

    const val COVERS = "covers"
    const val VERSIONS = "song_versions"
    const val BEST_PARTS = "best_part_mine"
}
