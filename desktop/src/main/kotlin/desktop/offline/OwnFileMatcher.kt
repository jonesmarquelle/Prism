package desktop.offline

import com.prism.music.data.local.LocalLossless
import com.prism.music.data.local.OwnFiles
import com.prism.music.data.local.PlaySourceRule
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings

/**
 * Your own files in place of the stream (B25, the phone's #314): with "Use your own song files" (lossy ones) or "Play
 * matching lossless files" on, a song whose file is in your folders plays from it. Matching and choosing are the
 * phone's own (OwnFiles.sameSong, PlaySourceRule: lossless, then a lossy file that beats the stream, then the stream).
 */
class OwnFileMatcher(private val tracks: () -> List<LocalTrack>, private val settings: () -> AppSettings?) {
    @Volatile private var indexed: List<LocalTrack>? = null
    @Volatile private var byTitle: Map<String, List<LocalTrack>> = emptyMap()

    private fun index(list: List<LocalTrack>): Map<String, List<LocalTrack>> {
        if (indexed !== list) {
            byTitle = list.groupBy { LocalLossless.norm(OwnFiles.clean(it.title, it.artist).title) }
            indexed = list
        }
        return byTitle
    }

    /** The file [song] plays from instead of its stream, or null. */
    fun fileFor(song: Song): LocalTrack? {
        if (song.isLocal) return null
        val s = settings() ?: return null
        val lossless = s.losslessLocal
        val lossy = s.sound.ownLossyFiles
        if (!lossless && !lossy) return null
        val candidates = index(tracks())[LocalLossless.norm(song.title)].orEmpty()
            .filter { if (it.forMatching.lossy) lossy else lossless }
            .filter { OwnFiles.sameSong(it.title, it.artist, it.durationMs, song) }
        if (candidates.isEmpty()) return null
        val pick = PlaySourceRule.choose(candidates.map { it.forMatching }) ?: return null
        return candidates.firstOrNull { it.path == pick.uri }
    }
}
