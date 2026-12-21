package com.prism.music.sync

import com.prism.music.data.lyrics.UserLyricsStore

/** The listener's own synced lyrics ([SyncKinds.USER_LYRICS], `user_lyrics/synced.json` on both): song id → the LRC text. */
class UserLyricsKind(private val lyrics: () -> UserLyricsStore?) : RegisterKind {
    override val name = SyncKinds.USER_LYRICS

    override fun rows(): Map<String, String>? = lyrics()?.all()?.filter { (id, lrc) -> ok(id, lrc) }

    override fun applyIncoming(changed: Map<String, String?>) {
        if (changed.isEmpty()) return
        val store = lyrics() ?: throw IllegalStateException("own lyrics aren't open yet")
        // Lyrics this build can't take (no line times, too long) are refused before anything is written (review S-1).
        changed.entries.firstOrNull { (id, lrc) -> lrc != null && SyncKinds.syncable(id) && !ok(id, lrc) }?.let { LibraryKinds.unreadable(name, it.key) }
        for ((id, lrc) in changed) {
            if (lrc == null) { if (SyncKinds.syncable(id)) store.remove(id) }
            else if (ok(id, lrc)) store.put(id, lrc)
        }
    }

    private fun ok(id: String, lrc: String) =
        SyncKinds.syncable(id) && id.length <= 64 && lrc.length <= SyncStore.MAX_VALUE && TIMED.containsMatchIn(lrc)

    private companion object {
        /** Synced lyrics carry line times ("[01:23.45]"); text without any isn't one. */
        val TIMED = Regex("\\[\\d{1,3}:\\d{2}")
    }
}
