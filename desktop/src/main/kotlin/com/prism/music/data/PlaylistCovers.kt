package com.prism.music.data

/**
 * Desktop stand-in for the phone's PlaylistCovers (a listener's own cover for a song, set on the phone): the desktop has
 * none yet, so a song's art is its own thumbnail, which is what the phone falls back to.
 */
class PlaylistCovers {
    companion object {
        fun artOf(song: com.prism.music.data.model.Song): String? = song.thumbnail
    }
}
