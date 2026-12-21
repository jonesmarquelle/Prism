package com.prism.music.data

import com.prism.music.core.CoreLog
import com.prism.music.data.mirror.MirrorAccount
import com.prism.music.data.mirror.MirrorStore
import com.prism.music.data.mirror.OwnList
import com.prism.music.data.mirror.OwnLists
import com.prism.music.data.mirror.PlaylistMirror
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * Prism's playlists as the mirror sees them: its own ones that aren't smart, less [leaveOut]: copies another source keeps
 * in step (release check 1.9.0 B3: the phone's Bring over copies of the account's own playlists, which would put each
 * one in the account twice, and Spotify's playlists, which Spotify's next refresh writes over). A copy that had a mirror
 * already counts as gone here, so that mirror is deleted like one whose Prism playlist went (after a read in the same
 * sync shows Prism's marker on it); the copy itself stays in Prism.
 */
class PrismLists(private val lib: PrismLibrary, private val leaveOut: (String) -> Boolean = { false }) : OwnLists {
    override fun all(): List<OwnList> = lib.lists.value
        .filter { it.smart == null && PrismLibrary.isPrismList(it.id) && !leaveOut(it.id) }
        .map { OwnList(it.id, it.title, it.description, it.songs) }

    /** Any playlist at all, smart ones and copies too: with only those, the library did load. */
    override fun loaded(): Boolean = lib.lists.value.isNotEmpty()

    override fun replace(before: OwnList, title: String, description: String, songs: List<Song>): Boolean =
        lib.fromMirrorIf(before.id, { it.title == before.title && it.description == before.description && it.songs.map { s -> s.id } == before.songs.map { s -> s.id } }, title, description, songs)
}

/**
 * "Keep Prism's playlists in your YouTube account" (sync 1b) on a device: the phone (AppContainer) and the desktop
 * (desktop.app.Main) run this same class around the shared [PlaylistMirror].
 *
 * When it syncs, with the switch on and signed in:
 * - about [EDIT_WAIT_MS] after Prism's playlists change here: only what changed here (a delete, an edit, a new playlist);
 * - after the account was read ([accountRead]: the phone's library sync, the desktop's account pull), at most every
 *   [FULL_GAP_MS]: every mirror is read, so edits made elsewhere come in;
 * - when the switch is turned on, or another account is signed in.
 *
 * [ask] is the one question at pairing (plan-sync.md D2), for the QR pairing flow to call: it shows nothing itself; the
 * phone's root draws [offer] as a sheet, and [answer] takes its Yes or Not now.
 */
class PrismPlaylistMirror(
    libraryDir: File,
    private val lib: PrismLibrary,
    remote: MirrorAccount,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    /** Prism playlists the mirror leaves out ([PrismLists]); the phone's are its Bring over and Spotify copies. */
    leaveOut: (String) -> Boolean = { false },
) {
    val engine = PlaylistMirror(
        MirrorStore(File(libraryDir, MirrorStore.FILE)), PrismLists(lib, leaveOut), remote,
        accountKey = { accountKey(settings.current) },
        on = { settings.current.library.mirror },
    )

    private val _offer = MutableStateFlow(false)
    /** The question at pairing is up. */
    val offer: StateFlow<Boolean> = _offer

    @Volatile private var lastFull = 0L
    @Volatile private var started = false

    /** Starts following Prism's playlists and the switch (once). */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        lib.addDeleteListener { engine.deleted(it) }
        scope.launch { lib.lists.drop(1).debounce(EDIT_WAIT_MS).collect { run(changedOnly = true) } }
        scope.launch {
            settings.flow.map { (it.library.mirror && it.isLoggedIn) to accountKey(it) }.distinctUntilChanged().collect { (on, _) ->
                if (on) run(changedOnly = false)
            }
        }
    }

    /** The account was just read: edits made to the mirrors elsewhere come in (at most every [FULL_GAP_MS]). */
    fun accountRead() {
        val s = settings.current
        if (!s.library.mirror || !s.isLoggedIn || now() - lastFull < FULL_GAP_MS) return
        scope.launch { run(changedOnly = false) }
    }

    private suspend fun run(changedOnly: Boolean) {
        if (!changedOnly) lastFull = now()
        val r = runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { engine.sync(changedOnly) } }.getOrNull() ?: return
        if (r.skipped) return
        if (r != PlaylistMirror.Report()) {
            CoreLog.diag(
                "playlists",
                "mirrors${if (changedOnly) " (after an edit)" else ""}: ${r.created} made, ${r.linked} linked, ${r.pushed} sent, ${r.pulled} brought in, " +
                    "${r.deleted} deleted, ${r.released} let go, ${r.failed} to try again",
            )
        }
    }

    /** The account's playlists without this device's mirrors, which Library shows as Prism's own (switch on only). */
    fun <T : BrowseItem> withoutMirrors(list: List<T>): List<T> {
        if (!settings.current.library.mirror) return list
        val ids = engine.mirrorIds()
        return if (ids.isEmpty()) list else list.filterNot { it.id.removePrefix("VL") in ids }
    }

    /**
     * D2: asks once, "Keep Prism's playlists in your YouTube account?". For the QR pairing flow; nothing else calls it.
     * Not asked when signed out, already on, or answered before (or set by hand). Whether it's asked.
     */
    fun ask(): Boolean {
        if (!offerDue(settings.current)) return false
        _offer.value = true
        return true
    }

    /** The question's answer: Yes turns the switch on; Not now (or a swipe away) leaves it off. Never asked again. */
    fun answer(turnOn: Boolean) {
        _offer.value = false
        settings.answerPlaylistMirrorOffer(turnOn)
    }

    companion object {
        const val EDIT_WAIT_MS = 5_000L
        const val FULL_GAP_MS = 5 * 60_000L

        /** The signed-in account's key for the links, or null when signed out. */
        fun accountKey(s: AppSettings): String? = if (!s.isLoggedIn) null else MirrorStore.accountKeyOf(s.dataSyncId, s.accountEmail)

        /** Whether the question at pairing is due: signed in, the switch off, never answered or set. */
        fun offerDue(s: AppSettings): Boolean = s.isLoggedIn && !s.library.mirror && !s.library.mirrorOffered
    }
}
