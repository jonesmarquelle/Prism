package desktop.data.extras

import android.content.FilePrefs
import androidx.compose.runtime.mutableStateMapOf
import com.prism.music.data.SongVersions
import com.prism.music.data.model.Song
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Pictures the listener picked (the phone's PlaylistCovers, #305 and 1.7.6): a song's or an album's own cover, an artist's
 * own photo, a playlist's cover. Kept on this computer by the phone's keys (`song:<id>`, `album:<id>`, `artist:<id>`, a
 * playlist's id), in [dir] (`<data>\covers`, in backups with the library): either a web address (another version's
 * cover) or a photo picked with Windows' file dialog, kept there as a square JPEG at most [MAX_PX] (the original is never
 * touched). Compose state, so every cover on screen follows a change at once.
 */
class OwnCovers(val dir: File) {
    private val prefs = FilePrefs(File(dir, INDEX))
    private val covers = mutableStateMapOf<String, String>().apply {
        prefs.all.forEach { (k, v) -> (v as? String)?.let { put(k, it) } }
    }

    /** What is kept for [key], as it shows (a photo of ours as a `file:` address), or null. */
    fun custom(key: String): String? = covers[key]?.let(::shown)

    /** [song]'s picture as Prism shows it: the one picked for it, else for its album, else its picked version's, else its own. */
    fun art(song: Song): String? = picked(song) ?: SongVersions.shared?.coverOf(song.id) ?: song.thumbnail

    /** The picture picked for [song] (or its album), if any. */
    fun picked(song: Song): String? =
        if (covers.isEmpty()) null else (covers[songKey(song.id)] ?: song.album?.id?.let { covers[albumKey(it)] })?.let(::shown)

    fun albumArt(id: String, fallback: String?): String? = covers[albumKey(id)]?.let(::shown) ?: fallback
    fun artistArt(id: String, fallback: String?): String? = covers[artistKey(id)]?.let(::shown) ?: fallback
    fun playlistArt(id: String, fallback: String?): String? = covers[id]?.let(::shown) ?: fallback

    /** Another version's cover (a web address) for [key]. */
    fun useImage(key: String, url: String) = put(key, url)

    /**
     * Reads [photo], cuts it to a centered square JPEG, and writes it atomically into [dir]. Safe to call on
     * `Dispatchers.IO`; follow with [commitPhoto] on the UI thread to update Compose state. Null when [photo] isn't a
     * usable picture (missing, too large, invalid format, or I/O error).
     */
    fun preparePhoto(key: String, photo: File): String? {
        if (!photo.isFile) return null
        val len = runCatching { photo.length() }.getOrDefault(0L)
        if (len !in 1L..MAX_INPUT_BYTES) return null
        val bytes = runCatching { photo.readBytes() }.getOrNull() ?: return null
        val jpeg = Pictures.squareJpeg(bytes, MAX_PX) ?: return null
        dir.mkdirs()
        // A fresh name each time, so the new picture isn't served from the image cache.
        val name = "${safe(key)}-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.jpg"
        val target = File(dir, name)
        val tmp = File(dir, ".$name.tmp")
        val moved = runCatching {
            tmp.writeBytes(jpeg)
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
        if (moved.isFailure) {
            runCatching { tmp.delete() }
            return null
        }
        return OWN + name
    }

    /** Commits a photo prepared by [preparePhoto] into Compose state and prefs (call on the UI thread). */
    fun commitPhoto(key: String, value: String) = put(key, value)

    /** Keeps [photo] (a picture file) for [key], cut to a centered square; false when it isn't a picture. */
    fun usePhoto(key: String, photo: File): Boolean {
        val value = preparePhoto(key, photo) ?: return false
        commitPhoto(key, value)
        return true
    }

    /** Back to its own picture. */
    fun reset(key: String) {
        val old = covers.remove(key) ?: return
        prefs.edit().remove(key).apply()
        deleteIfOurs(old)
        com.prism.music.sync.SyncSignal.changed()
    }

    private fun put(key: String, value: String) {
        val old = covers[key]
        covers[key] = value
        prefs.edit().putString(key, value).apply()
        if (old != null && old != value) deleteIfOurs(old)
        com.prism.music.sync.SyncSignal.changed()
    }

    // ---------------------------------------------------------------- Sync (com.prism.music.sync.PrefsKinds.Covers)

    /** Every key with what's kept for it, as kept (a web address, or `own:` for a photo of this computer's). */
    fun kept(): Map<String, String> = HashMap(covers)

    /** Other devices' covers: key → a web address, or null: back to its own picture. */
    fun applySynced(changed: Map<String, String?>) {
        for ((k, v) in changed) {
            // A photo picked on this computer is never replaced or deleted by sync (its file would go with it).
            val here = covers[k]
            if (here != null && !here.startsWith("https://")) continue
            if (v == null) reset(k) else if (here != v) put(k, v)
        }
    }

    /** A kept value as it's drawn: our own photos are kept by file name (a restore on another computer finds them). */
    private fun shown(value: String): String? {
        if (!value.startsWith(OWN)) return value
        val f = ownFileInsideDir(value) ?: return null
        return "file:" + f.absolutePath
    }

    private fun ownFileInsideDir(value: String): File? = runCatching {
        val rel = value.removePrefix(OWN)
        if (rel.isBlank()) return@runCatching null
        val f = File(dir, rel).canonicalFile
        val base = dir.canonicalFile
        if (f.parentFile == base) f else null
    }.getOrNull()

    private fun deleteIfOurs(value: String) {
        if (!value.startsWith(OWN)) return
        runCatching { ownFileInsideDir(value)?.delete() }
    }

    init { shared = this }

    companion object {
        const val MAX_PX = 1200
        const val MAX_INPUT_BYTES = 25L * 1024L * 1024L
        private const val INDEX = "covers.json"
        private const val OWN = "own:"

        fun songKey(id: String) = "song:$id"
        fun albumKey(id: String) = "album:$id"
        fun artistKey(id: String) = "artist:$id"

        private fun safe(key: String) = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)

        /** This computer's covers, for what draws a song without them at hand (a row, the player bar). */
        @Volatile var shared: OwnCovers? = null
            internal set

        /** Any item's picture: a playlist's, album's or song's picked cover, or an artist's own photo, in place of YouTube's. */
        fun itemArt(item: com.prism.music.data.model.BrowseItem): String? {
            val c = shared
            return when (item) {
                is com.prism.music.data.model.SongItem -> artOf(item.song)
                is com.prism.music.data.model.PlaylistItem -> c?.playlistArt(item.id, item.thumbnail) ?: item.thumbnail
                is com.prism.music.data.model.AlbumItem -> c?.albumArt(item.id, item.thumbnail) ?: item.thumbnail
                is com.prism.music.data.model.ArtistItem -> c?.artistArt(item.id, item.thumbnail) ?: item.thumbnail
                else -> item.thumbnail
            }
        }

        /** [art] for [song], or its own picture with no covers kept. */
        fun artOf(song: Song): String? = shared?.art(song) ?: SongVersions.shared?.coverOf(song.id) ?: song.thumbnail
    }
}

/** A song's picture as Prism shows it (the phone's `Song.art`): the picked cover, its album's, its version's, or its own. */
val Song.art: String? get() = OwnCovers.artOf(this)

/** Pictures picked on this computer, made ready to keep (the phone's Pictures, without Android's Bitmap). */
object Pictures {
    /** [bytes] (a JPEG, PNG, WebP, BMP or GIF) cut to a centered square at most [max] px, as a JPEG; null when it isn't a picture. */
    fun squareJpeg(bytes: ByteArray, max: Int): ByteArray? = runCatching {
        org.jetbrains.skia.Image.makeFromEncoded(bytes).use { image ->
            val side = minOf(image.width, image.height)
            if (side <= 0) return null
            val out = minOf(side, max)
            org.jetbrains.skia.Surface.makeRasterN32Premul(out, out).use { surface ->
                val left = (image.width - side) / 2f
                val top = (image.height - side) / 2f
                surface.canvas.drawImageRect(
                    image, org.jetbrains.skia.Rect.makeXYWH(left, top, side.toFloat(), side.toFloat()), org.jetbrains.skia.Rect.makeWH(out.toFloat(), out.toFloat()),
                    org.jetbrains.skia.SamplingMode.MITCHELL, null, true,
                )
                surface.makeImageSnapshot().use { snapshot ->
                    snapshot.encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 90)?.use { data -> data.bytes }
                }
            }
        }
    }.getOrNull()
}
