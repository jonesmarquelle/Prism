package desktop.foryou

import android.content.FilePrefsContext
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.foryou.Discovery
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Related
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * A listener made up for the mixing tests: a data folder of its own under the test run's (-Dprism.data), a database,
 * and prefs files there; plays written as the desktop writes them. Nothing reaches the network.
 */
class ForYouTestKit : AutoCloseable {
    val dir: File = File(DesktopPaths.dataDir, "foryou-${UUID.randomUUID()}").apply { mkdirs() }
    val db: DesktopDatabase = DesktopDatabase.open(File(dir, "prism.db"))
    val zone: ZoneId = ZoneId.of("UTC")

    /** Monday 7 Dec 2026, 19:00 (evening). */
    var now: Long = ZonedDateTime.of(2026, 12, 7, 19, 0, 0, 0, zone).toInstant().toEpochMilli()

    fun context() = FilePrefsContext(File(dir, "prefs"))

    fun song(id: String, artist: String, artistId: String = "UC-$artist", durationSec: Int = 200) =
        Song(id, "Made-up $id", listOf(ArtistRef(artist, artistId)), durationSec = durationSec)

    fun putSongs(songs: List<Song>) = db.write { d -> d.songs().upsertAll(songs.map { it.toEntity() }) }

    fun play(song: Song, at: Long, playedMs: Long = 180_000) =
        db.write { d -> d.plays().insert(PlayEventEntity(songId = song.id, timestamp = at, playedMs = playedMs)) }

    /**
     * A week of listening: each day, an evening sitting through two groups of artists (A/B, then C/D), every song once
     * or twice. Returns the songs, by artist.
     */
    fun weekOfPlays(artists: List<String> = listOf("Band A", "Band B", "Band C", "Band D"), perArtist: Int = 14): Map<String, List<Song>> {
        val byArtist = artists.associateWith { a -> (1..perArtist).map { song("${a.last()}$it", a) } }
        putSongs(byArtist.values.flatten())
        val day = 86_400_000L
        for (d in 1..7) {
            var at = now - d * day - 2 * 3_600_000L // 17:00, the evening
            for (group in artists.chunked(2)) {
                for (i in 0 until perArtist) for (a in group) {
                    if ((i + d) % 3 == 0) continue
                    play(byArtist.getValue(a)[i], at)
                    at += 200_000
                }
            }
        }
        return byArtist
    }

    override fun close() {
        runCatching { db.close() }
        dir.deleteRecursively()
    }
}

/** YouTube made up: each seed's radio and Related tab are new songs by new artists; it counts what it was asked. */
class FakeSources(private val newArtists: Int = 8) : Discovery.Sources {
    val asked = AtomicInteger()
    /** Songs it may answer with besides new ones (for the tests that check refusals). */
    var extra: List<Song> = emptyList()

    private fun fresh(seed: Song, kind: String) = (1..12).map { i ->
        val a = "New ${kind}${(seed.id.hashCode() + i).mod(newArtists)}"
        Song("$kind-${seed.id}-$i", "Made-up new $i", listOf(ArtistRef(a, "UC-$a")), durationSec = 210)
    }

    override suspend fun radio(seed: Song): List<Song> { asked.incrementAndGet(); return listOf(seed) + extra + fresh(seed, "r") }
    override suspend fun related(seed: Song): Related { asked.incrementAndGet(); return Related(fresh(seed, "x"), emptyList()) }
    override suspend fun artistTop(artist: ArtistItem): List<Song> { asked.incrementAndGet(); return emptyList() }
    override suspend fun catalog(artist: Discovery.LovedArtist): Discovery.Catalog? = null
    override suspend fun album(item: AlbumItem) = CollectionPage(item.id, CollectionKind.ALBUM, "", "", thumbnail = null, songs = emptyList())
}

fun <T> blocking(block: suspend () -> T): T = runBlocking { block() }

fun feedback(kit: ForYouTestKit) = kit.context().let { RecFeedback(it) to Exclusions(it) }
