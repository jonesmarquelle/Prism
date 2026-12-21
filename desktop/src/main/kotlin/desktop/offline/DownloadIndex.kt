package desktop.offline

import com.prism.music.data.model.Song
import desktop.data.writeWhole
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Where a download is (the phone's Media3 download states, the four Prism shows). */
enum class DownloadState { QUEUED, DOWNLOADING, DONE, FAILED }

/**
 * What a kept file is for: one of the listener's downloads (their own, or Smart Downloads' picks), or the song cache
 * (songs loaded ahead and kept while Smart Downloads' space allows: never listed as downloads).
 */
enum class KeptKind { DOWNLOAD, CACHE }

/**
 * One kept song: what the phone's Media3 download index holds for it (its request's song, the state, the bytes), plus
 * where its file is on this computer. [file] is the finished file's path (a part file beside it while it comes down).
 */
@Serializable
data class DownloadEntry(
    val id: String,
    val song: Song,
    val state: DownloadState,
    val kind: KeptKind = KeptKind.DOWNLOAD,
    val file: String? = null,
    val mime: String? = null,
    /** The stream's itag the bytes come from: a resumed part goes on only from the same file. */
    val itag: Int = 0,
    val bitrate: Int = 0,
    /** The whole file's length in bytes, -1 until known. */
    val length: Long = -1,
    /** Bytes on disk (the whole file once it's done). */
    val bytes: Long = 0,
    val addedAt: Long = 0,
    /** Why it failed, in words ([DownloadFailureText]). */
    val failure: String? = null,
    /** Smart Downloads picked it (the songs table's `smartDownload` flag says the same). */
    val smart: Boolean = false,
    /** When it last played (the song cache keeps the most recently played). */
    val lastPlayed: Long = 0,
)

/**
 * The download list, kept in one JSON file in the data folder (not in the downloads folder, which the listener may
 * move): written whole through a temporary file and one rename ([writeWhole]), so a crash leaves the old list or the
 * new one, never half of one. A list that can't be read is set aside as `.bad` and starts empty; the part files and
 * finished files it named are then found again by [DesktopDownloads.recover]'s rules (nothing is deleted for it).
 */
class DownloadIndex(private val file: File) {
    private val entries = LinkedHashMap<String, DownloadEntry>()
    private var loaded = false

    /** The list on disk couldn't be read (set aside as `.bad`): finished files are looked for again ([DesktopDownloads.recover]). */
    var wasUnreadable = false
        @Synchronized get() { load(); return field }
        private set

    /** The thread the list was read on (a test checks it isn't the one that made it: the app's is the UI's). */
    @Volatile internal var readOn: String? = null
        private set

    /**
     * Reads the list the first time it's needed (not when it's made: the app makes it on the UI thread, and a long
     * list takes a while). Every use holds the lock, so it is read once, whole, before anything sees it.
     */
    private fun load() {
        if (loaded) return
        loaded = true
        readOn = Thread.currentThread().name
        if (file.isFile) {
            runCatching { JSON.decodeFromString(SERIALIZER, file.readText()) }
                .onSuccess { list -> list.forEach { entries[it.id] = it } }
                .onFailure {
                    System.err.println("downloads: couldn't read ${file.name}, starting a new list: $it")
                    runCatching { file.copyTo(File(file.path + ".bad"), overwrite = true) }
                    wasUnreadable = true
                }
        }
    }

    @Synchronized fun all(): List<DownloadEntry> { load(); return entries.values.toList() }
    @Synchronized operator fun get(id: String): DownloadEntry? { load(); return entries[id] }

    /** Puts [e] in (replacing its id's entry) and writes the list. */
    @Synchronized fun put(e: DownloadEntry) {
        load()
        entries[e.id] = e
        save()
    }

    @Synchronized fun putAll(list: Collection<DownloadEntry>) {
        load()
        if (list.isEmpty()) return
        list.forEach { entries[it.id] = it }
        save()
    }

    /** Changes [id]'s entry (if there is one) and writes the list; returns the new entry. */
    @Synchronized fun update(id: String, change: (DownloadEntry) -> DownloadEntry): DownloadEntry? {
        load()
        val old = entries[id] ?: return null
        val new = change(old)
        if (new != old) { entries[id] = new; save() }
        return new
    }

    @Synchronized fun remove(ids: Collection<String>): List<DownloadEntry> {
        load()
        val gone = ids.mapNotNull { entries.remove(it) }
        if (gone.isNotEmpty()) save()
        return gone
    }

    /**
     * Writes the list. A write that fails (a full disk, the folder locked) is said and leaves the list as it is in
     * memory, written whole at the next change: never an exception out of a list change, so callers' error paths
     * (and the screens they update) always finish.
     */
    private fun save() {
        try {
            writeWhole(file, JSON.encodeToString(SERIALIZER, entries.values.toList()))
        } catch (e: Exception) {
            System.err.println("downloads: couldn't write ${file.name}: $e")
        }
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val SERIALIZER = ListSerializer(DownloadEntry.serializer())
    }
}
