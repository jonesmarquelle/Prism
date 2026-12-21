package desktop.data.extras

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.data.BestPart
import com.prism.music.data.SongVersions
import com.prism.music.data.innertube.SearchRank
import com.prism.music.data.innertube.SongFacts
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * The listener's own best parts (the phone's BestParts.mine, "Your best part"): song id → ms in the song, kept in the
 * phone's file name (`best_part_mine`). They win over the chorus wherever a best part is used.
 */
class OwnBestParts(private val prefs: SharedPreferences) {
    /** Compose state, so the player's button follows a change at once. */
    private val marks = mutableStateMapOf<String, Long>().apply {
        prefs.all.forEach { (k, v) -> v?.toString()?.toLongOrNull()?.takeIf { it >= 0 }?.let { put(k, it) } }
    }

    fun mine(songId: String): Long? = marks[songId]

    /** Sets (or with null, clears) the listener's own best part for [songId]. */
    fun set(songId: String, ms: Long?) {
        if (ms == null) { marks.remove(songId); prefs.edit().remove(songId).apply() }
        else { val at = ms.coerceAtLeast(0); marks[songId] = at; prefs.edit().putLong(songId, at).apply() }
        com.prism.music.sync.SyncSignal.changed()
    }

    /** Reads the file again (sync wrote other devices' best parts into it). */
    fun reload() {
        val now = HashMap<String, Long>()
        prefs.all.forEach { (k, v) -> v?.toString()?.toLongOrNull()?.takeIf { it >= 0 }?.let { now[k] = it } }
        marks.keys.retainAll(now.keys)
        marks.putAll(now)
    }

    /**
     * Where [songId]'s best part starts: the listener's own, else the chorus in synced [lines] (pulled back to a line),
     * as the phone finds it without YouTube's replay curve. Null when it has none.
     */
    fun startMs(songId: String, lines: List<LyricLine>?, durationMs: Long): Long? {
        mine(songId)?.let { return it }
        val l = lines?.filter { it.timeMs >= 0 && !it.isGap }.orEmpty()
        return BestPart.chorusMs(lines.orEmpty(), durationMs)?.let { BestPart.snap(it, l.map { line -> line.timeMs }, null) }
    }
}

/** What the extras ask YouTube Music (credits, plays and dates, other recordings); a fake in tests. */
interface ExtrasSource {
    suspend fun credits(songId: String): List<Pair<String, List<String>>>
    suspend fun facts(songId: String): SongFacts
    /** Songs and videos found for [query] (both searches, songs first). */
    suspend fun search(query: String): List<Song>

    object None : ExtrasSource {
        override suspend fun credits(songId: String) = emptyList<Pair<String, List<String>>>()
        override suspend fun facts(songId: String) = throw java.io.IOException()
        override suspend fun search(query: String) = emptyList<Song>()
    }
}

/**
 * A song's extras on this computer (milestone 4, B12): its versions ([versions], the phone's SongVersions as it is), its
 * credits and details, the listener's own best part, own covers and artist photos. [plays] counts this computer's plays of
 * a song (what Replay counts); [replay] plays a song again from where it is, after its version changed.
 */
class SongExtras(
    val covers: OwnCovers,
    val versions: SongVersions,
    val bestParts: OwnBestParts,
    val source: ExtrasSource,
    val plays: suspend (String) -> Int = { 0 },
    private val replay: (String) -> Unit = {},
) {
    /** The phone's credits, with the same song by title and artist standing in when this upload has none. */
    suspend fun credits(song: Song): List<Pair<String, List<String>>> = source.credits(song.id).ifEmpty {
        val want = SearchRank.norm(song.title)
        val twin = runCatching { source.search("${song.title} ${song.primaryArtist}".trim()) }.getOrDefault(emptyList())
            .firstOrNull { it.id != song.id && !it.isVideo && SearchRank.norm(it.title) == want }
        twin?.let { source.credits(it.id) }.orEmpty()
    }

    /** Plays and dates of the recording that plays for [song] (its picked version's, if any). */
    suspend fun facts(song: Song): SongFacts = source.facts(versions.streamedOf(song.id) ?: song.id)

    /** The other recordings YouTube has of [song] (the phone's candidates); throws when neither search answered. */
    suspend fun otherVersions(song: Song): List<Song> {
        val all = source.search("${song.title} ${song.primaryArtist}".trim())
        if (all.isEmpty()) throw java.io.IOException()
        return SongVersions.candidates(song, all)
    }

    /** What a search for the typed [words] offers as [song]'s version (#393). */
    suspend fun searched(song: Song, words: String): List<Song> {
        val all = source.search(words)
        if (all.isEmpty()) throw java.io.IOException()
        return SongVersions.searched(song, all)
    }

    /** Covers of [song]'s other recordings, for "Change cover" (the phone's otherCovers). */
    suspend fun otherCovers(song: Song, max: Int = 8): List<String> = coroutineScope {
        val found = async { runCatching { source.search("${song.title} ${song.primaryArtist}".trim()) }.getOrDefault(emptyList()) }
        val title = SearchRank.norm(song.title)
        found.await().asSequence()
            .filter { it.id != song.id && !it.isVideo && SearchRank.norm(it.title) == title }
            .mapNotNull { it.thumbnail }.filter { it != song.thumbnail }
            .distinctBy { it.substringBefore('=') }.take(max).toList()
    }

    /** Plays [pick] in [song]'s place from now on (null: its own again); the song playing now switches at once. */
    fun pickVersion(song: Song, pick: SongVersions.Pick?) {
        if (versions.of(song.id) == pick?.id?.takeIf { it != song.id }) return
        versions.set(song.id, pick)
        replay(song.id)
    }

    companion object {
        /** What a version's row says of it: artist, album or "Video", length (the phone's versionLabel). */
        fun versionLabel(v: Song): String = listOfNotNull(
            v.artistText.takeIf { it.isNotBlank() },
            if (v.isVideo) com.prism.music.tr(com.prism.music.R.string.video) else v.album?.title?.takeIf { it.isNotBlank() },
            com.prism.music.data.model.formatDuration(v.durationSec).takeIf { it.isNotEmpty() },
        ).joinToString(" · ")
    }
}

/** The song extras, for the menus, the full player and the pages; null where there are none (most tests). */
val LocalSongExtras = staticCompositionLocalOf<SongExtras?> { null }
