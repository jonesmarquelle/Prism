package com.prism.music.data

import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.Song
import com.prism.music.download.PlaylistDownloads

/**
 * Library's "Downloaded" chip (#537, 1.8.8.5): Songs, Playlists and Albums show only what has downloads, in the order
 * they had. Nothing is read for it: only what Library already knows (the downloads, the playlists kept downloaded, the
 * songs of Prism's own playlists and of the pages kept for offline).
 */
object LibraryDownloaded {
    fun songs(list: List<Song>, done: (String) -> Boolean): List<Song> = list.filter { done(it.id) }

    /** An album with at least one downloaded song, by its id or (another edition's id) by its title. */
    fun <T : BrowseItem> albums(list: List<T>, perId: Map<String, Int>, perTitle: Map<String, Int>, keptWithDownloads: Set<String> = emptySet()): List<T> =
        list.filter { a -> (perId[a.id] ?: 0) > 0 || (perTitle[a.title.lowercase()] ?: 0) > 0 || a.id in keptWithDownloads }

    /**
     * A playlist kept downloaded ([kept], as "Download" keeps it up to date), or one whose songs Prism knows ([songsOf])
     * with at least one of them downloaded.
     */
    fun <T : BrowseItem> playlists(list: List<T>, kept: Set<String>, songsOf: (String) -> List<Song>?, done: (String) -> Boolean): List<T> =
        list.filter { p ->
            PlaylistDownloads.keepKey(p.id) in kept || songsOf(p.id)?.any { done(it.id) } == true
        }
}
