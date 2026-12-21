package desktop.spotify

import com.prism.music.data.model.Song
import com.prism.music.data.spotify.SpotifyPlaylists
import desktop.data.writeWhole
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** One Spotify playlist as Library shows it on this computer: its name, and its songs' YouTube Music matches in order. */
@Serializable
data class ShelfPlaylist(val id: String, val title: String, val description: String = "", val songs: List<Song> = emptyList())

/**
 * Where the shared playlists' mirror ([SpotifyPlaylists]) keeps the playlists it makes. On the phone they are Prism
 * playlists; the desktop has no Prism playlists of its own yet, so they live here, in one small file
 * (`spotify\shelf.json`), and Library lists them beside the account's. Every id starts with [PREFIX], so a page knows one
 * from a YouTube Music playlist.
 */
class SpotifyShelf(private val file: File) : SpotifyPlaylists.Hands {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ShelfPlaylist.serializer())
    private val _lists = MutableStateFlow(load())

    /** The playlists, in the order they were made. */
    val lists: StateFlow<List<ShelfPlaylist>> = _lists.asStateFlow()

    private fun load(): List<ShelfPlaylist> = runCatching {
        if (file.isFile) json.decodeFromString(serializer, file.readText()) else emptyList()
    }.getOrElse {
        System.err.println("spotify: couldn't read ${file.name}, starting empty: ${it.javaClass.simpleName}")
        emptyList()
    }

    @Synchronized
    private fun change(block: (List<ShelfPlaylist>) -> List<ShelfPlaylist>) {
        val next = block(_lists.value)
        if (next == _lists.value) return
        runCatching {
            if (next.isEmpty()) file.delete() else { file.parentFile?.mkdirs(); writeWhole(file, json.encodeToString(serializer, next)) }
        }.onFailure { System.err.println("spotify: couldn't save ${file.name}: ${it.javaClass.simpleName}") }
        _lists.value = next
    }

    fun get(id: String): ShelfPlaylist? = _lists.value.firstOrNull { it.id == id }

    override fun create(name: String, songs: List<Song>, description: String): String {
        val id = PREFIX + UUID.randomUUID().toString().replace("-", "")
        change { it + ShelfPlaylist(id, name, description, songs) }
        return id
    }

    override fun replace(id: String, songs: List<Song>) = change { l -> l.map { if (it.id == id) it.copy(songs = songs) else it } }

    override fun rename(id: String, name: String, description: String) =
        change { l -> l.map { if (it.id == id) it.copy(title = name, description = description) else it } }

    override fun exists(id: String): Boolean = _lists.value.any { it.id == id }

    override fun songIds(id: String): List<String> = get(id)?.songs?.map { it.id }.orEmpty()

    override fun delete(id: String) = change { l -> l.filterNot { it.id == id } }

    /**
     * Adds [songs] not in it yet to the end of list [id], made (named [name]) if there is none (desktop/spotify-web: a data
     * download's Liked Songs and playlists, filled as their songs are matched).
     */
    fun append(id: String, name: String, songs: List<Song>) = change { l ->
        val old = l.firstOrNull { it.id == id }
        if (old == null) l + ShelfPlaylist(id, name, "", songs.distinctBy { it.id })
        else {
            val have = old.songs.mapTo(HashSet()) { it.id }
            l.map { if (it.id == id) it.copy(songs = it.songs + songs.filter { s -> have.add(s.id) }) else it }
        }
    }

    companion object {
        /** The start of every shelf playlist's id (never a YouTube Music id: those are letters, digits, - and _). */
        const val PREFIX = "spotify:shelf:"

        fun isShelf(id: String) = id.startsWith(PREFIX)
    }
}
