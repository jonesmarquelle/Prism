package desktop.data

/**
 * When the desktop reads the account again (likes and playlists), so a like or a playlist change made on the phone shows
 * up here by itself, whatever network either is on (owner 2026-12-14: "seamless and automatic"): when the window comes
 * back to the front, at most once every [focusGapMs], and every [everyMs] while Prism is open. Prism has no server, so
 * nothing tells the desktop of a change; these reads are how it hears of one. Signing in and a playlist edit here read
 * the account as before.
 */
class AccountPull(
    private val now: () -> Long = System::currentTimeMillis,
    val everyMs: Long = 15 * 60_000L,
    private val focusGapMs: Long = 5 * 60_000L,
) {
    /** Prism reads the account as it starts, so the start counts as a read. */
    @Volatile private var lastAt = now()

    /** A read is starting (any reason): the next focus waits [focusGapMs] from now. */
    fun pulled() { lastAt = now() }

    /** The window came to the front: whether to read the account now. */
    fun onFocus(): Boolean = now() - lastAt >= focusGapMs

    /** The minute timer: whether a read is due ([everyMs] since the last read of any kind). */
    fun onTimer(): Boolean = now() - lastAt >= everyMs
}
