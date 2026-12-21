package com.prism.music.sync.control

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The phone's [SyncControl] as screens get it: cheap to hand out on the main thread (Settings → Sync opened with nothing
 * paired builds nothing). The real one ([make]: the runner on the phone's stores, slow to build) is made off the main
 * thread ([Dispatchers.IO]) the first time something needs it: a sync pairing listed ([pairings]), a first sync, "Sync
 * now", a forget. Until then its peers come from [pairings] and its state is [SyncState.Idle].
 *
 * A build that fails (the sync folder can't be read) never crashes the app: [log] gets its kind of error (no data),
 * [state] says [failedWords], and the next action tries again.
 */
class DeferredSyncControl(
    private val pairings: SyncPairings,
    private val scope: CoroutineScope,
    /** The words for a sync that couldn't start (the app's own, translated). */
    private val failedWords: () -> String = { com.prism.music.sync.SyncRunner.words(com.prism.music.sync.SyncFailure.DATA) },
    private val log: (String) -> Unit = {},
    private val make: () -> SyncControl,
) : SyncControl {
    @Volatile private var real: SyncControl? = null
    private val lock = Any()

    /** Whether the real one has been made. */
    val made: Boolean get() = real != null

    override val pairedPeers: StateFlow<List<SyncPeer>> get() = pairings.peers

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    override val state: StateFlow<SyncState> = _state.asStateFlow()

    init {
        // A pairing listed (now, or later): the real one is made, so sync runs.
        scope.launch { pairings.peers.collect { if (it.isNotEmpty()) later { } } }
    }

    /** The real one, made here if it isn't yet (call it off the main thread); null when it couldn't be made. */
    fun realNow(): SyncControl? = real ?: synchronized(lock) {
        real ?: runCatching(make).onFailure { e ->
            log("sync: couldn't start: ${e.javaClass.simpleName}")
            _state.value = SyncState.Failed(null, runCatching(failedWords).getOrDefault(""))
        }.getOrNull()?.also { r ->
            real = r
            scope.launch { r.state.collect { _state.value = it } }
        }
    }

    /** [block] with the real one, off the main thread (made first if needed; nothing when it can't be). */
    private fun later(block: (SyncControl) -> Unit) {
        scope.launch(Dispatchers.IO) { realNow()?.let(block) }
    }

    override fun firstSync(peer: SyncPeer) = later { it.firstSync(peer) }

    override fun syncNow() = later { it.syncNow() }

    override fun forget(peer: SyncPeer) = later { it.forget(peer) }

    override fun lastSynced(peer: SyncPeer): Long? = real?.lastSynced(peer)
}
