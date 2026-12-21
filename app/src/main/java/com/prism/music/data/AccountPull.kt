package com.prism.music.data

/**
 * When the phone reads the account's likes and playlists again by itself (plan-sync 1a), so a like or playlist change
 * made on the desktop shows up without a restart: when Prism comes back to the front, at most once every [gapMs]. Prism
 * has no server, so nothing tells the phone of a change; these reads are how it hears of one. Any read counts
 * ([pulled]), the start included: it is made when this is created. The hourly background read is
 * [AccountPullWorker].
 */
class AccountPull(
    private val now: () -> Long = System::currentTimeMillis,
    private val gapMs: Long = GAP_MS,
) {
    @Volatile private var lastAt = now()

    /** A read is starting (any reason): the next return to the front waits [gapMs] from now. */
    fun pulled() { lastAt = now() }

    /** Prism came back to the front: whether to read the account now. */
    fun onReturn(): Boolean = now() - lastAt >= gapMs

    companion object {
        const val GAP_MS = 5 * 60_000L
    }
}
