package desktop.blend

import android.content.SharedPreferences
import com.prism.music.R
import com.prism.music.data.blend.Blend
import com.prism.music.data.blend.BlendCode
import com.prism.music.data.blend.BlendMaths
import com.prism.music.data.blend.CodeArtist
import com.prism.music.data.blend.CodeSong
import com.prism.music.data.blend.TasteCode
import com.prism.music.data.db.BlendEntity
import com.prism.music.data.db.mainArtist
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.data.DesktopDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.Base64
import kotlin.math.ln
import kotlin.math.roundToInt

/** Persistence seam for Blends so tests can run cleanly without a database file. */
interface BlendStorage {
    val all: Flow<List<BlendEntity>>
    suspend fun get(who: String): BlendEntity?
    suspend fun put(entry: BlendEntity)
    suspend fun delete(who: String)
}

class InMemoryBlendStorage(initial: List<BlendEntity> = emptyList()) : BlendStorage {
    private val map = LinkedHashMap<String, BlendEntity>().apply {
        initial.forEach { put(it.friendWho, it) }
    }
    private val _all = MutableStateFlow(sorted())
    override val all: Flow<List<BlendEntity>> = _all.asStateFlow()

    override suspend fun get(who: String): BlendEntity? = synchronized(map) { map[who] }

    override suspend fun put(entry: BlendEntity) {
        synchronized(map) {
            map[entry.friendWho] = entry
            _all.value = sorted()
        }
    }

    override suspend fun delete(who: String) {
        synchronized(map) {
            map.remove(who)
            _all.value = sorted()
        }
    }

    private fun sorted(): List<BlendEntity> = map.values.sortedByDescending { it.updatedAt }
}

class DatabaseBlendStorage(private val db: DesktopDatabase) : BlendStorage {
    override val all: Flow<List<BlendEntity>> = db.live { it.blends().allFlow() }
    override suspend fun get(who: String): BlendEntity? = withContext(Dispatchers.IO) { db.read { it.blends().get(who) } }
    override suspend fun put(entry: BlendEntity) = withContext(Dispatchers.IO) { db.write { it.blends().put(entry) } }
    override suspend fun delete(who: String) = withContext(Dispatchers.IO) { db.write { it.blends().delete(who) } }
}

/**
 * Desktop Blend controller (B42): builds this computer's taste code from its listening history and likes,
 * encodes it for a QR code or clipboard copy, imports friends' codes, and computes deterministic Blends
 * via the phone's shared [BlendCode] and [BlendMaths].
 */
class DesktopBlends(
    private val storage: BlendStorage,
    private val prefs: SharedPreferences,
    private val defaultDisplayName: () -> String = { "" },
    private val tasteLoader: suspend () -> TasteSnapshot = { TasteSnapshot() },
) {
    data class TasteSnapshot(
        val artists: List<CodeArtist> = emptyList(),
        val songs: List<CodeSong> = emptyList(),
        val genres: Map<String, Int> = emptyMap(),
    )

    sealed interface ImportResult {
        data class Added(val who: String, val name: String, val updated: Boolean) : ImportResult
        data object NotACode : ImportResult
        data object Yours : ImportResult
    }

    /** Random per-computer Blend id: identifies updates from this computer and reveals nothing else. */
    val myWho: String
        get() = prefs.getString(KEY_WHO, null) ?: ByteArray(9)
            .also { SecureRandom().nextBytes(it) }
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            .also { prefs.edit().putString(KEY_WHO, it).apply() }

    /** Name friends see in Blends (defaults to signed-in account's first name). */
    var myName: String
        get() = prefs.getString(KEY_NAME, null)
            ?: defaultDisplayName().trim().substringBefore(' ').take(30)
        set(value) {
            prefs.edit().putString(KEY_NAME, value.trim().take(30)).apply()
        }

    val blends: Flow<List<BlendEntity>> = storage.all

    suspend fun myCode(): TasteCode {
        val snap = tasteLoader()
        val label = myName.ifBlank { tr(R.string.a_prism_listener) }
        return TasteCode(
            who = myWho,
            name = label,
            artists = snap.artists,
            songs = snap.songs,
            genres = snap.genres,
        )
    }

    suspend fun encodeMyCode(): String = BlendCode.encode(myCode())

    suspend fun importCode(text: String, mineEncoded: String? = null): ImportResult {
        val code = BlendCode.findIn(text) ?: return ImportResult.NotACode
        val friend = BlendCode.decode(code) ?: return ImportResult.NotACode
        if (friend.who == myWho) return ImportResult.Yours
        val old = storage.get(friend.who)
        val now = System.currentTimeMillis()
        val mine = mineEncoded?.let(BlendCode::findIn)?.takeIf { BlendCode.decode(it)?.who == myWho }
            ?: encodeMyCode()
        storage.put(
            BlendEntity(
                friendWho = friend.who,
                friendName = friend.name,
                friendCode = code,
                myCode = mine,
                createdAt = old?.createdAt ?: now,
                updatedAt = now,
            ),
        )
        return ImportResult.Added(friend.who, friend.name, updated = old != null)
    }

    suspend fun get(who: String): BlendEntity? = storage.get(who)

    suspend fun remove(who: String) = storage.delete(who)

    fun blendOf(entity: BlendEntity): Blend? {
        val friend = BlendCode.decode(entity.friendCode) ?: return null
        val mine = BlendCode.decode(entity.myCode) ?: return null
        return BlendMaths.blend(mine, friend)
    }

    fun songOf(s: CodeSong): Song = Song(
        id = s.id,
        title = s.title,
        artists = listOf(ArtistRef(s.artist, s.artistId)),
        thumbnail = "https://i.ytimg.com/vi/${s.id}/hqdefault.jpg",
    )

    companion object {
        const val PREFS = "blend"
        private const val KEY_WHO = "who"
        private const val KEY_NAME = "name"

        /** 1–99 on a log scale against the most played, matching the phone's Blends.kt. */
        internal fun weight(n: Double, max: Double): Int =
            (99 * ln(1 + n) / ln(1 + max.coerceAtLeast(1.0))).roundToInt().coerceIn(1, 99)

        fun create(
            database: DesktopDatabase?,
            prefs: SharedPreferences,
            defaultDisplayName: () -> String = { "" },
        ): DesktopBlends {
            val storage: BlendStorage = if (database != null) DatabaseBlendStorage(database) else InMemoryBlendStorage()
            return DesktopBlends(
                storage = storage,
                prefs = prefs,
                defaultDisplayName = defaultDisplayName,
                tasteLoader = { loadTasteFromDatabase(database) },
            )
        }

        private suspend fun loadTasteFromDatabase(database: DesktopDatabase?): TasteSnapshot {
            if (database == null) return TasteSnapshot()
            return withContext(Dispatchers.IO) {
                database.read { db ->
                    val now = System.currentTimeMillis()
                    val since = now - 180L * 86_400_000L
                    val plays = db.plays()

                    val artists = plays.tasteTopArtists(since, now, 60)
                        .filter { it.artistName.isNotBlank() }
                        .distinctBy { it.artistName.lowercase() }
                        .take(30)
                    val maxArtist = artists.maxOfOrNull { it.plays }?.toDouble() ?: 1.0
                    val codeArtists = artists.map { CodeArtist(it.artistId, it.artistName, weight(it.plays.toDouble(), maxArtist)) }

                    val top = plays.tasteTopSongs(since, now, 120)
                    val songs = ArrayList<CodeSong>()
                    val maxSong = top.maxOfOrNull { it.plays }?.toDouble() ?: 1.0
                    for (s in top) {
                        if (s.songId.length != 11) continue
                        val artist = s.mainArtist
                        if (artist.isBlank()) continue
                        songs += CodeSong(s.songId, s.title, artist, s.artistId, weight(s.plays.toDouble(), maxSong))
                        if (songs.size >= 50) break
                    }
                    if (songs.size < 50) {
                        for (l in db.songs().liked()) {
                            if (songs.size >= 50) break
                            if (l.id.length != 11 || songs.any { it.id == l.id }) continue
                            val artist = l.toSong().primaryArtist
                            if (artist.isBlank()) continue
                            songs += CodeSong(l.id, l.title, artist, l.artistId, 5)
                        }
                    }
                    TasteSnapshot(artists = codeArtists, songs = songs)
                }
            }
        }
    }
}
