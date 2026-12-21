package desktop.player

import com.prism.music.data.model.Song

/** What the player asks about the network when a stream can't be had (desktop/offline answers). */
interface PlayerNetwork {
    /** Whether this computer reached YouTube Music when last looked at. Never blocks. */
    fun online(): Boolean
    /** Looks now and says whether it's there. Takes a moment (a connection): never on the player's thread. */
    fun lookNow(): Boolean
    /** Look again soon: somebody is waiting for it. */
    fun lookAgain()
    /** Whether [e] says the network wasn't there (no name, no connection, no answer in time), not that the song is refused. */
    fun noNetwork(e: Throwable): Boolean
    /** Whether [song] plays from this computer (a download, a file of the listener's). May read the disk. */
    fun here(song: Song): Boolean
}

/**
 * The player waiting for the network (W7, the phone's NetworkRetry): the song stays where it is and plays on once the
 * network is back. Offline it waits as long as it takes. With the network said to be there (a blip the check hasn't
 * noticed, one server that doesn't answer), only [ONLINE_WAITS_MS], one after the other; then the song is skipped with
 * the reason, as any song that won't play.
 */
internal class NetworkWait(val uid: Long, val key: Long, val atMs: Long, val midSong: Boolean, val sinceNs: Long, val waitMs: Long) {
    /** The network was away at some point of this wait, and when it was seen back (0: not yet). */
    var offline = false
    var backNs = 0L
    /** When the check was last asked to look, and when a song on this computer was last looked for (0: not yet). */
    var askedNs = sinceNs
    var lookedNs = 0L

    companion object {
        val ONLINE_WAITS_MS = listOf(2_000L, 5_000L, 10_000L)
        /** After the network is back, a moment for it to settle (the phone's BACK_ONLINE_MS). */
        const val BACK_ONLINE_MS = 1_000L
        /** Offline this long, a song on this computer further on takes over (the phone's OFFLINE_GRACE_MS). */
        const val MOVE_ON_MS = 5_000L
        /** Looked for again this often (a download may have been there all along, or been added). */
        const val LOOK_HERE_AGAIN_MS = 15_000L
        /** The network check is asked to look this often while the player waits (the phone's RECHECK_MS). */
        const val ASK_AGAIN_MS = 5_000L
    }
}
