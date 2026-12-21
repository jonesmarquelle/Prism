package com.prism.music.data.lyrics

import com.prism.music.data.innertube.InnerTube
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.io.IOException
import java.util.Locale

/** One line in a lyrics syncing session; [timeMs] is null until stamped. */
data class SyncLine(
    val text: String,
    val timeMs: Long? = null,
)

/**
 * Pure, immutable state for line-by-line lyrics syncing (1.8.9, S1).
 *
 * The listener taps as each line starts ([tap]), can undo the last tap ([undo]), shift all stamped
 * lines earlier or later ([nudgeAll]), adjust or re-stamp any individual line ([setLineTime],
 * [nudgeLine]), and export valid LRC ([toLrc]).
 */
data class LyricsSyncSession(
    val lines: List<SyncLine>,
    val cursor: Int = 0,
) {
    val total: Int get() = lines.size
    val stampedCount: Int get() = lines.count { it.timeMs != null }
    val untimedCount: Int get() = lines.count { it.timeMs == null }
    val allTimed: Boolean get() = lines.isNotEmpty() && lines.all { it.timeMs != null }
    val isComplete: Boolean get() = lines.isNotEmpty() && cursor >= lines.size
    val canUndo: Boolean get() = cursor > 0
    val canSave: Boolean get() = lines.any { it.timeMs != null }
    val currentLine: SyncLine? get() = lines.getOrNull(cursor)

    /** Stamps [positionMs] (clamped >= 0) onto the line at [cursor] and advances [cursor]. */
    fun tap(positionMs: Long): LyricsSyncSession {
        if (cursor !in lines.indices) return this
        val clamped = positionMs.coerceAtLeast(0L)
        val updated = lines.toMutableList()
        updated[cursor] = updated[cursor].copy(timeMs = clamped)
        return copy(lines = updated, cursor = cursor + 1)
    }

    /** Reverts the last stamped line's timestamp back to null and steps [cursor] back by one. */
    fun undo(): LyricsSyncSession {
        if (cursor <= 0) return this
        val prev = cursor - 1
        val updated = lines.toMutableList()
        updated[prev] = updated[prev].copy(timeMs = null)
        return copy(lines = updated, cursor = prev)
    }

    /** Shifts every stamped line's timestamp by [deltaMs] (negative = earlier, positive = later), clamped >= 0. */
    fun nudgeAll(deltaMs: Long): LyricsSyncSession {
        if (deltaMs == 0L) return this
        return copy(
            lines = lines.map { line ->
                line.timeMs?.let { t -> line.copy(timeMs = (t + deltaMs).coerceAtLeast(0L)) } ?: line
            },
        )
    }

    /** Sets a single line's timestamp to [timeMs] (clamped >= 0), leaving every other line unchanged. */
    fun setLineTime(index: Int, timeMs: Long): LyricsSyncSession {
        if (index !in lines.indices) return this
        val updated = lines.toMutableList()
        updated[index] = updated[index].copy(timeMs = timeMs.coerceAtLeast(0L))
        return copy(lines = updated)
    }

    /** Shifts a single line's timestamp by [deltaMs] (clamped >= 0), leaving every other line unchanged. */
    fun nudgeLine(index: Int, deltaMs: Long): LyricsSyncSession {
        if (index !in lines.indices) return this
        val current = lines[index].timeMs ?: 0L
        return setLineTime(index, (current + deltaMs).coerceAtLeast(0L))
    }

    /** Clears all timestamps and returns the cursor to the first line. */
    fun reset(): LyricsSyncSession = copy(lines = lines.map { it.copy(timeMs = null) }, cursor = 0)

    /**
     * Renders every line as standard LRC (`[mm:ss.xx]line`) with Western digits regardless of device
     * locale. Untimed lines are kept in place by interpolating between their timed neighbors. Lines
     * before the first timed line and after the last one carry on at the tapped lines' own pace (one
     * line every [DEFAULT_LINE_MS] when only one line was tapped), earlier ones clamped at 0: before
     * 1.8.9.5 they all took that line's time, so a save with one tap stamped the whole song at one
     * moment and nothing could follow it. Returns empty if no line has been timed.
     */
    fun toLrc(): String {
        val timedIndices = lines.indices.filter { lines[it].timeMs != null }
        if (timedIndices.isEmpty()) return ""
        val firstIdx = timedIndices.first(); val lastIdx = timedIndices.last()
        val pace = if (lastIdx > firstIdx) {
            ((lines[lastIdx].timeMs!! - lines[firstIdx].timeMs!!) / (lastIdx - firstIdx)).coerceIn(MIN_LINE_MS, MAX_LINE_MS)
        } else DEFAULT_LINE_MS
        var nextPos = 0
        val resolved = lines.indices.map { i ->
            val explicit = lines[i].timeMs
            val timeMs = if (explicit != null) {
                while (nextPos < timedIndices.size && timedIndices[nextPos] <= i) nextPos++
                explicit
            } else {
                val prevIdx = if (nextPos > 0) timedIndices[nextPos - 1] else -1
                val nextIdx = if (nextPos < timedIndices.size) timedIndices[nextPos] else -1
                when {
                    prevIdx == -1 -> (lines[nextIdx].timeMs!! - pace * (nextIdx - i)).coerceAtLeast(0L)
                    nextIdx == -1 -> lines[prevIdx].timeMs!! + pace * (i - prevIdx)
                    else -> {
                        val tPrev = lines[prevIdx].timeMs!!
                        val tNext = lines[nextIdx].timeMs!!
                        val span = nextIdx - prevIdx
                        tPrev + ((tNext - tPrev) * (i - prevIdx)) / span
                    }
                }
            }
            timeMs to lines[i].text
        }
        return resolved
            .sortedBy { it.first }
            .joinToString("\n") { (timeMs, text) -> "[${formatLrcTimestamp(timeMs)}]$text" }
    }

    companion object {
        /** The pace given to untapped lines past the ends when only one line was tapped: a typical sung line. */
        const val DEFAULT_LINE_MS = 4_000L
        /** The least pace taken from the taps, so lines past the ends never pile onto one moment. */
        const val MIN_LINE_MS = 500L
        /**
         * The most: two taps across a long instrumental would otherwise send the lines past the last one far beyond the
         * song (and past LRC's 999 minutes, which a parse then drops).
         */
        const val MAX_LINE_MS = 10_000L

        /** Section headers in plain lyrics (e.g. Genius's `[Verse 1]`, `[Chorus]`), skipped when syncing. */
        private val SECTION_HEADER = Regex("^\\[[^\\]]+]$")

        /** Formats [ms] as standard LRC `mm:ss.xx` (rounded to nearest 10 ms, Western digits). */
        fun formatLrcTimestamp(ms: Long): String {
            val cs = (ms.coerceAtLeast(0L) + 5L) / 10L
            return "%02d:%02d.%02d".format(Locale.ROOT, cs / 6000L, (cs / 100L) % 60L, cs % 100L)
        }

        /** Formats [ms] for display in the sync UI (`m:ss.xx`, Western digits). */
        fun formatDisplayTime(ms: Long): String {
            val cs = (ms.coerceAtLeast(0L) + 5L) / 10L
            return "%d:%02d.%02d".format(Locale.ROOT, cs / 6000L, (cs / 100L) % 60L, cs % 100L)
        }

        /**
         * Builds a session from existing [LyricLine]s (plain or synced). Drops instrumental gaps, blank lines,
         * and section headers (unless every line is bracketed). When [keepTimings] is true and a line already
         * has a non-negative timestamp, it is kept and [cursor] starts at the end so the listener can adjust directly.
         */
        fun fromLines(sourceLines: List<LyricLine>, keepTimings: Boolean = false): LyricsSyncSession {
            val nonBlank = sourceLines.filter { !it.isGap && it.text.isNotBlank() }
            val filtered = nonBlank.filterNot { SECTION_HEADER.matches(it.text.trim()) }.ifEmpty { nonBlank }
            val syncLines = filtered.map { line ->
                val t = if (keepTimings && line.timeMs >= 0L) line.timeMs else null
                SyncLine(text = line.text.trim(), timeMs = t)
            }
            val startCursor = if (keepTimings && syncLines.isNotEmpty() && syncLines.all { it.timeMs != null }) syncLines.size else 0
            return LyricsSyncSession(syncLines, cursor = startCursor)
        }

        /** Builds a session from plain multi-line text. */
        fun fromPlainText(text: String): LyricsSyncSession = fromLines(Lrc.plainLines(text), keepTimings = false)
    }
}

/**
 * Per-song user-synced LRC lyrics kept on this phone (1.8.9, S1).
 *
 * Stored as a JSON map (`songId -> lrc`) in `files/user_lyrics/synced.json` so it works with any song ID
 * (including `local:...`), requires no Room schema migration, and travels with Backups (`BackupPart.HISTORY`).
 */
class UserLyricsStore(private val dir: File) {
    private val file = File(dir, FILE_NAME)
    private val lock = Any()
    private var cache: MutableMap<String, String>? = null

    private fun loadLocked(): MutableMap<String, String> {
        cache?.let { return it }
        val map = if (file.isFile) {
            runCatching {
                InnerTube.json.decodeFromString(MAP_SERIALIZER, file.readText(Charsets.UTF_8)).toMutableMap()
            }.getOrElse {
                quarantineCorruptFileLocked()
                mutableMapOf()
            }
        } else mutableMapOf()
        cache = map
        return map
    }

    /** Moves an unreadable [file] aside to [BAD_FILE_NAME] (keeping the newest bad copy) so its bytes survive. */
    private fun quarantineCorruptFileLocked() {
        val bad = File(dir, BAD_FILE_NAME)
        runCatching {
            if (bad.exists()) bad.delete()
            if (!file.renameTo(bad)) {
                file.copyTo(bad, overwrite = true)
                file.delete()
            }
        }
    }

    private fun persistLocked(map: Map<String, String>) {
        dir.mkdirs()
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(InnerTube.json.encodeToString(MAP_SERIALIZER, map), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    fun get(songId: String): String? = synchronized(lock) { loadLocked()[songId]?.takeIf { it.isNotBlank() } }

    fun put(songId: String, lrc: String) = synchronized(lock) {
        val map = loadLocked()
        val prev = map[songId]
        if (lrc.isBlank()) map.remove(songId) else map[songId] = lrc
        try {
            persistLocked(map)
        } catch (e: IOException) {
            if (prev == null) map.remove(songId) else map[songId] = prev
            throw e
        }
        com.prism.music.sync.SyncSignal.changed()
    }

    fun remove(songId: String) = synchronized(lock) {
        val map = loadLocked()
        if (map.remove(songId) != null) { persistLocked(map); com.prism.music.sync.SyncSignal.changed() }
    }

    fun all(): Map<String, String> = synchronized(lock) { loadLocked().toMap() }

    /** Clears the in-memory cache so the next read loads fresh from disk (e.g. after a restore). */
    fun reload() = synchronized(lock) { cache = null }

    companion object {
        const val DIR = "user_lyrics"
        const val FILE_NAME = "synced.json"
        const val BAD_FILE_NAME = "$FILE_NAME.bad"
        private val MAP_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
    }
}
