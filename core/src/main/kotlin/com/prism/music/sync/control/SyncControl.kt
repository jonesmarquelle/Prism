package com.prism.music.sync.control

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phone/desktop sync's controls, as the setup flow and Settings → Sync use them (plan-sync.md, section Q and D1-D3).
 * Plain Kotlin, shared by the phone and the desktop. The real one is the adapters' `SyncRunner`; until it is wired in,
 * [PendingSyncControl] stands in (it records what it's asked and syncs nothing).
 *
 * Which Connect pairings are sync pairings is kept by [SyncPairings] (the setup records them); a [SyncControl] reads its
 * peers from there ([pairedPeers]) and forgets through it ([forget]).
 */
interface SyncControl {
    /** The devices this one syncs with (its sync pairings), by name. */
    val pairedPeers: StateFlow<List<SyncPeer>>

    /** What sync is doing now: nothing, syncing, done or failed (the desktop's "Bringing your Prism…" reads it). */
    val state: StateFlow<SyncState>

    /**
     * The first sync with a device just paired (section Q: "starts the first sync at once"). Returns at once: the work
     * runs in the background and [state] follows it. Never blocks the app.
     */
    fun firstSync(peer: SyncPeer)

    /** Settings → Sync's "Sync now": a sync with every paired device it can reach. Returns at once. */
    fun syncNow()

    /** Settings → Sync's "Forget this device": the sync pairing goes (and the Connect pairing with it); the sign-in stays. */
    fun forget(peer: SyncPeer)

    /** When the last sync with [peer] finished well (ms since 1970), or null for never. */
    fun lastSynced(peer: SyncPeer): Long?
}

/** A device this one syncs with: its Connect device id and the name it gave when pairing. */
data class SyncPeer(val id: String, val name: String)

/** What a sync brought in (the desktop's "here" line may name them; zero is fine). */
data class SyncCounts(val playlists: Int = 0, val looks: Int = 0, val plays: Int = 0)

/** What sync is doing. [first]: the first sync after a pairing (the desktop's "Bringing your Prism…" shows only for it). */
sealed interface SyncState {
    data object Idle : SyncState
    data class Syncing(val peer: SyncPeer?, val first: Boolean = false) : SyncState
    data class Done(val peer: SyncPeer?, val counts: SyncCounts = SyncCounts(), val first: Boolean = false, val at: Long = 0) : SyncState
    /** [reason]: in plain words, for the listener (the runner's own text, already translated). */
    data class Failed(val peer: SyncPeer?, val reason: String, val first: Boolean = false) : SyncState
}

/**
 * Where a device keeps which of its Prism Connect pairings are sync pairings (D1: pairing is the choice, so a sync
 * pairing is a Connect pairing with a mark, never a second pairing or new keys). Phone: the "connect_handoff" prefs;
 * desktop: `PairingStore`.
 */
interface SyncPairings {
    /** Sync pairings, by name (the order Settings → Sync lists them). */
    val peers: StateFlow<List<SyncPeer>>

    /** Marks the Connect pairing with [peer] as a sync pairing (it must be paired already; otherwise nothing). */
    fun mark(peer: SyncPeer)

    /** Forgets the device: its Connect pairing and its sync mark. The sign-in is not touched. */
    fun forget(id: String)

    /** The pairing's key (hex) for the transport, or null when [id] isn't a sync pairing or is suspended. */
    fun keyFor(id: String): String?

    /**
     * Sync pairings suspended because the two were found signed in to different YouTube accounts
     * ([SyncAccountCheck.settle]): still listed, with "Synced with another YouTube account. Pair again to sync.", and
     * not synced until a new sync pairing ([mark] lifts it).
     */
    val suspended: StateFlow<Set<String>>

    /** Suspends the sync pairing with [id] (nothing when it isn't one). */
    fun suspend(id: String)
}

/**
 * The once-only sheet on the phone, right after a sync pairing: "Keep Prism's playlists in your YouTube account?"
 * Yes / Not now (D2). The playlist-mirror helper builds the sheet and its setting; [ask] only puts it up (it returns at
 * once). [None] until it's wired in, and on the desktop.
 */
fun interface MirrorOffer {
    fun ask()

    companion object {
        val None = MirrorOffer { }
    }
}

/** A flag that is true only once ever (kept across restarts by the app's own store). */
fun interface OnceFlag {
    /** True the first time it's called, false every time after. */
    fun take(): Boolean
}

/**
 * Section Q's steps once a phone and a computer have paired (and, from the sign-in page, the computer was signed in):
 * 1. the pairing is recorded as a sync pairing ([SyncPairings.mark]);
 * 2. on the phone, the playlists offer is asked, once ever ([offer], [offerOnce]); the desktop passes none;
 * 3. the first sync starts at once ([SyncControl.firstSync]), in the background.
 * Each pairing does all three again (another PC, or after signing out), except the offer.
 */
class SyncSetup(
    private val pairings: SyncPairings,
    /** Read when needed, so the runner can be wired in after the setup is made. */
    private val control: () -> SyncControl,
    private val offer: () -> MirrorOffer = { MirrorOffer.None },
    private val offerOnce: OnceFlag? = null,
) {
    fun paired(peer: SyncPeer) {
        pairings.mark(peer)
        if (offerOnce != null && offerOnce.take()) runCatching { offer().ask() }
        runCatching { control().firstSync(peer) }
    }
}

/**
 * The stand-in until the adapters' SyncRunner is wired in: peers and forgetting go through [pairings]; [firstSync] and
 * [syncNow] are recorded ([firstSyncs], [syncNows]) and sync nothing, so [state] stays [SyncState.Idle]. Tests use it as
 * their fake ([setState], [setLastSynced]).
 */
class PendingSyncControl(private val pairings: SyncPairings) : SyncControl {
    override val pairedPeers: StateFlow<List<SyncPeer>> get() = pairings.peers

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    override val state: StateFlow<SyncState> = _state.asStateFlow()

    private val _firstSyncs = mutableListOf<SyncPeer>()
    /** Every [firstSync] asked, in order. */
    val firstSyncs: List<SyncPeer> get() = synchronized(_firstSyncs) { _firstSyncs.toList() }

    @Volatile var syncNows: Int = 0
        private set

    private val last = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun firstSync(peer: SyncPeer) { synchronized(_firstSyncs) { _firstSyncs += peer } }

    override fun syncNow() { syncNows++ }

    override fun forget(peer: SyncPeer) {
        last.remove(peer.id)
        pairings.forget(peer.id)
    }

    override fun lastSynced(peer: SyncPeer): Long? = last[peer.id]

    fun setState(s: SyncState) { _state.value = s }

    fun setLastSynced(peer: SyncPeer, at: Long) { last[peer.id] = at }
}

/** [SyncPairings] in memory, for tests (and a device that keeps nothing). [paired]: the Connect pairings, id → key. */
class MemorySyncPairings(private val paired: MutableMap<String, String> = mutableMapOf()) : SyncPairings {
    private val marks = linkedMapOf<String, String>()
    private val _peers = MutableStateFlow<List<SyncPeer>>(emptyList())
    override val peers: StateFlow<List<SyncPeer>> = _peers.asStateFlow()
    private val _suspended = MutableStateFlow<Set<String>>(emptySet())
    override val suspended: StateFlow<Set<String>> = _suspended.asStateFlow()

    @Synchronized override fun suspend(id: String) { if (id in marks) _suspended.value = _suspended.value + id }

    @Synchronized fun pair(id: String, key: String) { paired[id] = key }

    @Synchronized fun isPaired(id: String): Boolean = id in paired

    @Synchronized override fun mark(peer: SyncPeer) {
        if (peer.id !in paired) return
        marks[peer.id] = peer.name
        _suspended.value = _suspended.value - peer.id
        publish()
    }

    @Synchronized override fun forget(id: String) {
        paired.remove(id)
        marks.remove(id)
        _suspended.value = _suspended.value - id
        publish()
    }

    @Synchronized override fun keyFor(id: String): String? = if (id in marks && id !in _suspended.value) paired[id] else null

    private fun publish() {
        _peers.value = marks.map { SyncPeer(it.key, it.value) }.sortedBy { it.name.lowercase() }
    }
}
