package com.prism.music.playback

/**
 * Desktop stand-in for the phone's queue kinds and sources (playback/QueueState.kt), as far as the shared Finish the
 * lyric game names them when it plays the round's songs ([PlayerConnection.playQueue]). The desktop's own queue sources
 * are desktop.player.QueueSource.
 */
enum class QueueKind { SINGLE, ALBUM, PLAYLIST, RADIO, LIBRARY, REPLAY, OTHER }

data class QueueSource(
    val kind: QueueKind,
    val title: String,
    val seedId: String? = null,
    val originId: String? = null,
)
