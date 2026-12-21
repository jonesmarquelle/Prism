package com.prism.music.sync

import com.prism.music.data.model.Song

/**
 * The kinds of data Prism syncs (plan-sync.md, "What syncs"), by name, with each one's id and value. Values are the
 * app's own JSON. The full table, with where each lives on the phone and the desktop, is in
 * `.claude/sync/inventory.md`. Names are part of the exchange: never rename one; a new one is fine (an older Prism keeps
 * and passes on what it doesn't know).
 */
object SyncKinds {
    /** A Prism playlist (or smart playlist): id the playlist's id; value its title, description, created time, rules. */
    const val PLAYLIST = "playlist"
    /** A Prism playlist's songs ([ListKind], parent [PLAYLIST]): list id the playlist's, member id the song's. */
    const val PLAYLIST_SONG = "playlist.song"
    /** A folder of playlists: id the folder's; value its name and created time. */
    const val FOLDER = "folder"
    /** Which folder a playlist sits in (one at most): id the playlist's (any kind); value the folder id. */
    const val FOLDER_OF = "folder.of"
    /** An album saved to the library: id the album's browse id; value the saved album. */
    const val ALBUM = "album"
    /** A YouTube playlist saved (bookmarked) without an account: id as opened; value the bookmark. */
    const val SAVED_PLAYLIST = "saved_playlist"
    /** A playlist hidden from Library: id the playlist's key; value "1". */
    const val HIDDEN_PLAYLIST = "hidden_playlist"
    /** A song with a tag: id `<tag>/<songId>`; value when it was tagged. */
    const val TAG = "tag"
    /** The listener's own best part of a song: id the song's; value its start in ms. */
    const val BEST_PART = "best_part"
    /** An own cover or artist photo: id the phone's key (`song:<id>`, `album:<id>`, `artist:<id>`, a playlist id); value a web address or a picture's content hash (the picture goes as a file). */
    const val COVER = "cover"
    /** A song's lyric offset: id the phone's offset key; value ms. */
    const val LYRIC_OFFSET = "lyric_offset"
    /** The listener's own synced lyrics: id the song's; value the LRC text. */
    const val USER_LYRICS = "user_lyrics"
    /** The version picked to play in a song's place: id the song's; value the pick. */
    const val SONG_VERSION = "song_version"
    /**
     * A liked song, only between devices signed out of YouTube (signed in, likes are the account's): id the song's;
     * value when it was liked and the song. Unliked: deleted.
     */
    const val LIKE = "like"
    /** A disliked song: id the song's; value "1". */
    const val DISLIKE = "dislike"
    /** Something kept out of recommendations: id `<artists|playlists|songs>/<id>`; value its name and picture. */
    const val EXCLUSION = "exclusion"
    /** A favorite (starred) artist: id the artist's; value the artist and when. */
    const val FAVORITE_ARTIST = "favorite_artist"
    /** A playlist kept downloaded (the list, never the audio): id the phone's keep key; value "1". */
    const val KEPT_PLAYLIST = "kept_playlist"
    /** One play ([Plays]): id `<songId>@<timestamp>`; value the play. Union: a play is never lost or counted twice. */
    const val PLAY = "play"
    /** One of the listener's own Looks: id the Look's; value its code. */
    const val LOOK = "look"
    /** A setting that means the same on both devices (inventory, "Settings"): id its key; value its typed value. */
    const val SETTING = "setting"

    /** Whether a song id may sync: the device's own files (`local:`) never leave it, as in Bring. */
    fun syncable(songId: String): Boolean = songId.isNotBlank() && !songId.startsWith(Song.LOCAL_PREFIX)
}

/**
 * Replay plays: one item per play, id `<songId>@<timestamp ms>` (BringOver's rule: the same song at the same time is
 * one play). A play never changes, so it is written once ([record] skips one already held) and merges as a union across
 * devices. Removing a play from history is a deletion marker, as for any item.
 */
object Plays {
    fun id(songId: String, timestamp: Long): String = "$songId@$timestamp"

    /** The song and time of a play id, or null when it isn't one. */
    fun parse(id: String): Pair<String, Long>? {
        val at = id.lastIndexOf('@')
        if (at <= 0) return null
        return id.substring(at + 1).toLongOrNull()?.let { id.substring(0, at) to it }
    }

    /** Records this device's play (its JSON [value]); null when it was already held or the song is a local file. */
    fun record(store: SyncStore, songId: String, timestamp: Long, value: String): Change? = synchronized(store) {
        if (!SyncKinds.syncable(songId) || timestamp <= 0) return null
        val id = id(songId, timestamp)
        if (store.get(SyncKinds.PLAY, id) != null) return null
        store.put(SyncKinds.PLAY, id, value)
    }
}
