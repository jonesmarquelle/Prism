package com.prism.music.download

import com.prism.music.data.PrismLibrary
import com.prism.music.data.model.Song

/*
 * Desktop stand-in: the phone's PlaylistDownloads object, word for word (app/.../download/PlaylistDownloads.kt). Its file
 * also holds DownloadSkips and KeptPlaylists, which are tied to the phone's AppContainer, so the pure rules are copied
 * here rather than shared (as PlayLikelihood is). Keep it the same as the phone's until the :core move gives it a file
 * of its own. desktop.offline keeps lists downloaded with these rules.
 */

/**
 * Downloading a whole list: which of its songs count (#221) and what keeping it downloaded still has to fetch (#298).
 * Pure, so what decides a playlist's downloads can be tested without a phone.
 */
object PlaylistDownloads {
    /** [id] was marked to skip, itself or (for a video row) the song it comes down as. */
    fun isSkipped(id: String, skipped: Set<String>, standIns: Map<String, String>): Boolean =
        id in skipped || standIns[id]?.let { it in skipped } == true

    /** The songs a list's download means: all but the skipped. */
    fun wanted(songs: List<Song>, skipped: Set<String>, standIns: Map<String, String>): List<Song> =
        if (skipped.isEmpty()) songs else songs.filterNot { isSkipped(it.id, skipped, standIns) }

    /** A list counts as downloaded when every song it wants is here; one with nothing it wants doesn't. */
    fun allDownloaded(songs: List<Song>, skipped: Set<String>, standIns: Map<String, String>, done: (String) -> Boolean): Boolean {
        val want = wanted(songs, skipped, standIns)
        return want.isNotEmpty() && want.all { done(it.id) }
    }

    /**
     * What keeping a list downloaded still has to fetch: its wanted songs with no download of any kind yet. One that
     * failed before is left for Failed downloads ([failed] and failed entries in [known]), so a song YouTube won't serve
     * isn't asked for again each time the list is looked at. Nor is one the listener [deleted] while the list was kept.
     */
    fun toFetch(
        songs: List<Song>, skipped: Set<String>, standIns: Map<String, String>, known: Set<String>, failed: Set<String>,
        deleted: Set<String> = emptySet(),
    ): List<Song> = wanted(songs, skipped, standIns).filter { s ->
        val kept = standIns[s.id] ?: s.id
        !s.isLocal && !s.isRss && !s.isLive && s.id !in known && kept !in known && s.id !in failed && kept !in failed &&
            s.id !in deleted && kept !in deleted
    }

    /** A list's record of what was deleted, once all of the list has been read: what's left the list needn't stay in it. */
    fun stillDeleted(deleted: Set<String>, songs: List<Song>, standIns: Map<String, String>): Set<String> {
        val on = songs.flatMapTo(HashSet()) { listOfNotNull(it.id, standIns[it.id]) }
        return deleted.filterTo(HashSet()) { it in on }
    }

    /** May a kept list be read and fetched now: online, and on Wi-Fi if downloads wait for that. */
    fun mayFetch(online: Boolean, metered: Boolean, wifiOnly: Boolean) = online && (!metered || !wifiOnly)

    /** How a playlist is remembered, whichever way it was opened ("VLPL…" or "PL…"). */
    fun keepKey(id: String) = id.removePrefix("VL")

    /** L3 (1.8.8.5, #608): the kept list a song was just added to ([playlistId], either spelling), or null. */
    fun keptFor(playlistId: String, kept: Set<String>): String? = keepKey(playlistId).takeIf { it in kept }

    /** Whether a playlist can be kept: a mix is different every time it's opened. */
    fun canKeep(id: String) = !PrismLibrary.isMix(id) && keepKey(id) != "LM"

    /** A YouTube playlist is read again at most this often by itself, since each read is a request. */
    const val READ_GAP_MS = 60 * 60_000L

    fun readDue(lastRead: Long, now: Long) = now - lastRead >= READ_GAP_MS || lastRead > now
}
