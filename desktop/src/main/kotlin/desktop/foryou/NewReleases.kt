package desktop.foryou

import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Home's "New from your artists" on this computer: the phone's Release Radar, by its rules (data/foryou/ReleaseRadar.kt).
 * Every three days it looks at the listener's artists' pages, about one a second, and compares each with what was there
 * before. The first look at an artist is a quiet baseline: their back catalogue is never shown as new. What's new since
 * shows for 30 days from the day it was first seen. Kept in one file in the data folder.
 *
 * Not yet as on the phone (follow-ups): the exact release dates the phone asks Deezer for (so a first look can still
 * count something out this month), the New releases page with its filters, the Release Radar playlist, and
 * notifications for starred artists.
 */
class NewReleases(
    private val file: File,
    /** An artist's page (YouTube Music's). */
    private val artistPage: suspend (String) -> ArtistPage,
    private val pageGapMs: Long = PAGE_GAP_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Serializable
    data class Release(
        val id: String, val artistId: String, val artistName: String, val title: String, val kind: String, val year: Int,
        val thumbnail: String? = null, val playlistId: String? = null, val firstSeenAt: Long, val baseline: Boolean,
    ) {
        /** As a card: "Single · Artist", opening the album. */
        fun asItem() = AlbumItem(id, title, "$kind · $artistName", thumbnail, playlistId)
    }

    @Serializable
    data class Kept(val releases: List<Release> = emptyList(), val checked: Set<String> = emptySet(), val lastRun: Long = 0)

    data class Artist(val id: String, val name: String)

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var kept: Kept = load()
    private val _fresh = MutableStateFlow(freshOf(kept))
    /** What Home shows: new releases from the last 30 days, newest first. */
    val fresh: StateFlow<List<Release>> = _fresh.asStateFlow()

    private fun load(): Kept = runCatching { json.decodeFromString(Kept.serializer(), file.readText()) }.getOrElse { Kept() }

    private fun save(k: Kept) {
        kept = k
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(json.encodeToString(Kept.serializer(), k))
            java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
        _fresh.value = freshOf(k)
    }

    private fun freshOf(k: Kept, today: LocalDate = LocalDate.now()): List<Release> =
        k.releases.filter { !it.baseline && it.year >= today.year - 1 && isRecent(it, today, DAYS_SHOWN) }.sortedByDescending { it.firstSeenAt }

    /** It's been three days or more since the last look round (or there's never been one). */
    fun due(): Boolean = now() - kept.lastRun > 3 * 86_400_000L

    /** Looks round [artists] when [due] (or [force]d); the number of new releases found. */
    suspend fun refresh(artists: List<Artist>, force: Boolean = false): Int = lock.withLock {
        if (!force && !due()) return@withLock 0
        val at = now()
        var k = kept
        var found = 0
        val checked = k.checked.toMutableSet()
        val releases = k.releases.toMutableList()
        for ((i, a) in artists.distinctBy { it.id }.take(MAX_ARTISTS).withIndex()) {
            if (i > 0 && pageGapMs > 0) delay(pageGapMs)
            val page = runCatching { withContext(Dispatchers.IO) { artistPage(a.id) } }.getOrNull() ?: continue
            val known = releases.filter { it.artistId == a.id }.map { it.id }.toSet()
            val first = a.id !in checked
            discography(page).filter { it.id !in known }.forEach { r ->
                releases += Release(r.id, a.id, page.name.ifBlank { a.name }, r.title, r.kind, r.year, r.thumbnail, r.playlistId, at, baseline = first)
                if (!first) found++
            }
            checked += a.id
        }
        k = Kept(releases, checked, at)
        save(k)
        found
    }

    /** One release seen on a page. */
    data class Seen(val id: String, val title: String, val kind: String, val year: Int, val thumbnail: String?, val playlistId: String?)

    companion object {
        const val DAYS_SHOWN = 30
        const val MAX_ARTISTS = 60
        private const val PAGE_GAP_MS = 1_000L

        /** Who to look at: the 30 most played lately, then the library's artists (the phone's watchList, without starring). */
        fun watchList(played: List<Artist>, library: List<Artist>): List<Artist> =
            (played.take(30) + library).distinctBy { it.id }.take(MAX_ARTISTS)

        /** The releases on an artist's page: its shelves of albums (Albums, Singles & EPs, in any language). The phone's. */
        fun discography(page: ArtistPage): List<Seen> = page.shelves
            .filter { s -> s.items.isNotEmpty() && s.items.all { it is AlbumItem } }
            .flatMap { s -> s.items.filterIsInstance<AlbumItem>() }
            .distinctBy { it.id }
            .map { a -> val (kind, year) = kindAndYear(a.subtitle); Seen(a.id, a.title, kind, year, a.thumbnail, a.playlistId) }

        /** "Single • 2026" -> (Single, 2026); "2024" (an album) -> (Album, 2024); "EP • 2025" -> (EP, 2025). The phone's. */
        fun kindAndYear(subtitle: String): Pair<String, Int> {
            val parts = subtitle.split('•', '·').map { it.trim() }.filter { it.isNotEmpty() }
            val year = parts.lastOrNull { it.length == 4 && it.all(Char::isDigit) }?.toInt() ?: 0
            val kind = when (parts.firstOrNull()?.lowercase()) { "single" -> "Single"; "ep" -> "EP"; else -> "Album" }
            return kind to year
        }

        /** Seen within the last [days] (a week ahead allowed, as the phone). */
        fun isRecent(r: Release, today: LocalDate, days: Int): Boolean {
            val date = Instant.ofEpochMilli(r.firstSeenAt).atZone(ZoneId.systemDefault()).toLocalDate()
            return ChronoUnit.DAYS.between(date, today) in -7..days
        }
    }
}
