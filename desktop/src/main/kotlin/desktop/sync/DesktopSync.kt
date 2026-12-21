package desktop.sync

import android.content.FilePrefsContext
import android.content.SharedPreferences
import com.prism.music.data.PrismLibrary
import com.prism.music.data.SongVersions
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.looks.LookStore
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.DataKind
import com.prism.music.sync.DbKinds
import com.prism.music.sync.FileSyncStorage
import com.prism.music.sync.LibraryKinds
import com.prism.music.sync.LookKinds
import com.prism.music.sync.PrefsKinds
import com.prism.music.sync.SyncDb
import com.prism.music.sync.SyncRunner
import com.prism.music.sync.SyncStatus
import com.prism.music.sync.SyncSignal
import com.prism.music.sync.SyncStore
import com.prism.music.sync.SyncTransport
import com.prism.music.sync.UserLyricsKind
import desktop.data.DesktopDatabase
import desktop.data.extras.OwnBestParts
import desktop.data.extras.OwnCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncPairings
import com.prism.music.sync.control.SyncPeer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** The desktop's database for the sync kinds: its own transactions ([DesktopDatabase.write]), which wait out a library swap. */
class DesktopSyncDb(private val database: DesktopDatabase) : SyncDb {
    override fun <T> write(block: suspend (PrismDatabase) -> T): T = database.write(block)
    override fun <T> read(block: suspend (PrismDatabase) -> T): T = database.read(block)
}

/**
 * Sync on the desktop (plan-sync.md, Part 2): the shared kinds on this computer's stores, and the runner. It syncs
 * whenever Prism runs (the tray included): at start, about 5 s after a change here ([SyncSignal], the settings), and
 * every [PERIOD_MS]; only with a device paired ([pairedPeers], the sync pairings) and once a transport is plugged
 * in ([SyncRunner.transport]).
 *
 * Kinds the desktop doesn't use yet (lyric offsets, dislikes, starred artists) are still kept, in the phone's prefs files
 * under `<data>\prefs`, so they go on to other devices and are here once the desktop reads them; none of them ever reads
 * as "all deleted" here.
 */
class DesktopSync(
    val dataDir: File,
    private val parts: Parts,
    private val scope: CoroutineScope,
    /** This computer's sync pairings (`SignInController.syncPairings`; the QR pairing marks them). */
    private val pairings: SyncPairings = MemorySyncPairings(),
    transport: SyncTransport? = null,
    debounceMs: Long = SyncRunner.DEBOUNCE_MS,
    /** The computer is the device being set up: in a first sync the phone's Looks and settings win (plan D3). */
    firstSyncYields: Boolean = true,
    /** A failure in the listener's words (the app's language). */
    reasonWords: (SyncStatus.Failed) -> String = { f -> com.prism.music.tr(com.prism.music.sync.SyncWords.reasonId(f.reason)) },
    log: (String) -> Unit = { System.err.println(it) },
    /** The store's limits: the desktop's (128 MB). Tests give a small store. */
    limits: com.prism.music.sync.SyncLimits = com.prism.music.sync.SyncLimits.DESKTOP,
    /** Whether this computer is signed in to YouTube (the sign-in's account): then likes go only through the account. */
    signedIn: (() -> Boolean)? = null,
) {
    /** This computer's stores the kinds read and write. */
    class Parts(
        val library: PrismLibrary,
        val settings: SettingsRepository,
        /** The phone's prefs files in `<data>\prefs` (one shared context: [FilePrefsContext.shared]). */
        val prefs: (String) -> SharedPreferences,
        val database: DesktopDatabase? = null,
        val covers: () -> OwnCovers? = { OwnCovers.shared },
        val bestParts: () -> OwnBestParts? = { null },
        val looks: () -> LookStore? = { null },
        val userLyrics: () -> UserLyricsStore? = { null },
    ) {
        companion object {
            /** The parts as this computer keeps them in [dataDir]. */
            fun of(dataDir: File, library: PrismLibrary, settings: SettingsRepository, database: DesktopDatabase?, bestParts: () -> OwnBestParts?, looks: () -> LookStore?, userLyrics: () -> UserLyricsStore?) =
                Parts(library, settings, FilePrefsContext.shared(File(dataDir, "prefs")).let { c -> { name: String -> c.getSharedPreferences(name, 0) } }, database, { OwnCovers.shared }, bestParts, looks, userLyrics)
        }
    }

    private val store = AtomicReference<SyncStore?>()
    /** Likes travel only while this computer is signed out of YouTube (signed in, they're the account's). */
    private val likesOn: () -> Boolean = { !(signedIn?.invoke() ?: parts.settings.current.isLoggedIn) }

    val kinds: List<DataKind> = kinds(parts, likesOn) { store.get() }

    val runner: SyncRunner = SyncRunner(
        FileSyncStorage(File(dataDir, DIR)), kinds, pairings, scope, transport,
        debounceMs = debounceMs,
        firstSyncYields = firstSyncYields,
        reasonWords = reasonWords,
        limits = limits,
        gate = { parts.settings.current.behavior.syncLookSettings },
        // Signed in, likes are the account's: they travel over home sync only while signed out.
        likesGate = likesOn,
        prepare = { e ->
            store.set(e.store)
            parts.database?.let { db -> if (DbKinds.seedPlays(e.store, DesktopSyncDb(db)).heldBack > 0) runnerHeld() else runner.release(com.prism.music.sync.SyncFailure.FULL) }
        },
        met = com.prism.music.sync.MetPeers(File(File(dataDir, DIR), MET)),
        log = log,
    )

    /** The devices paired for sync. */
    val pairedPeers: StateFlow<List<SyncPeer>> get() = pairings.peers

    /** Sync's controls for Settings → Sync and the setup (`SignInController(syncControl = …)`): the runner itself. */
    val control: SyncControl get() = runner

    /**
     * Another library put in place of this computer's ([swap]: [DesktopDatabase.replaceWith]'s own), with sync paused
     * across it and started afresh right after ([SyncRunner.replacing]).
     */
    suspend fun replacing(swap: () -> File?): File? =
        runner.replacing({ store.set(null); File(dataDir, DIR).deleteRecursively() }) { swap() }

    /** Starts sync afresh after another library was put in place of this computer's ([DesktopDatabase.replaceWith]). */
    suspend fun libraryReplaced() {
        runner.reset { File(dataDir, DIR).deleteRecursively() }
        store.set(null)
    }

    private fun runnerHeld() = runner.held(com.prism.music.sync.SyncFailure.FULL)

    /** A play this computer just wrote: recorded for the other devices (desktop.data.PlayHistory's onPlay), off its thread. */
    fun recordPlay(e: PlayEventEntity, song: SongEntity?): Job? {
        if (pairedPeers.value.isEmpty() && store.get() == null) return null
        return scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runner.engine()?.store?.let { s -> if (DbKinds.recordPlay(s, e, song) == DbKinds.Recorded.HELD) runnerHeld() }
            runner.changed(scan = false)
        }
    }

    /** Starts syncing for this run: at start and every [PERIOD_MS], and after each change. */
    /**
     * The sign-in changed ([now]: signed in). Signed in, likes are off at once, before the account's likes are read in
     * (that drops the ones that aren't the account's); either way the runner looks again.
     */
    fun signedInChanged(now: Boolean) {
        if (now) runner.likesOff()
        runner.changed()
    }

    fun start(): Job {
        SyncSignal.listener = runner::changed
        scope.launch {
            parts.settings.prefsNow.map { p -> p.asMap().filterKeys { it.name in LookKinds.SYNCED } }.distinctUntilChanged().drop(1).collect { runner.changed() }
        }
        // A phone's library put in place of this computer's (Settings → Backup): the old sync store no longer matches
        // what's here, so sync starts afresh, as after a restore (a new identity, a first add-only exchange). Sync is
        // paused across the swap itself, so nothing reads the new library against the old store in between.
        parts.database?.let { db -> db.aroundReplace = { swap -> runBlocking { replacing(swap) } } }
        // "Keep look and settings the same" turned on or off: the runner registers the Looks and settings kinds again.
        scope.launch { parts.settings.flow.map { it.behavior.syncLookSettings }.distinctUntilChanged().drop(1).collect { runner.changed() } }
        // Pairing a device starts a sync (the QR pairing's first sync goes through runner.firstSync itself).
        scope.launch { pairedPeers.drop(1).collect { if (it.isNotEmpty()) runner.changed() } }
        return scope.launch {
            while (isActive) {
                runCatching { runner.syncAll() }.onFailure { System.err.println("sync: $it") }
                delay(PERIOD_MS)
            }
        }
    }

    companion object {
        /** `<data>\sync`: the sync store (left out of backups; a restore empties it). */
        const val DIR = desktop.data.backup.PendingRestore.SYNC_DIR

        /**
         * Likes are off from now on (signed in, or about to read the account's likes; [SyncRunner.likesOff]), before
         * anything drops a like here: through [sync] once it's made, else straight into the store's folder in [dataDir].
         */
        fun likesOff(dataDir: File, sync: DesktopSync?) {
            sync?.let { it.runner.likesOff(); return }
            val dir = File(dataDir, DIR)
            if (dir.isDirectory) runCatching { com.prism.music.sync.FileSyncStorage(dir).setFlag(SyncRunner.LIKES_OFF, true) }
        }
        private const val MET = "met-devices"
        /** While Prism runs, a sync every few minutes besides those after a change. */
        const val PERIOD_MS = 5 * 60_000L

        /** The shared kinds on the desktop's [parts]; [store] is the sync store (some kinds compare with it). */
        fun kinds(parts: Parts, likesOn: () -> Boolean = { true }, store: () -> SyncStore?): List<DataKind> = buildList {
            addAll(LibraryKinds.all(parts.library, store).filterNot { it.name == com.prism.music.sync.SyncKinds.PLAYLIST_SONG })
            add(PrefsKinds.BestParts({ parts.prefs(BEST_PARTS) }) { parts.bestParts()?.reload() })
            add(PrefsKinds.LyricOffsets({ parts.prefs(LYRIC_OFFSETS) }))
            add(PrefsKinds.SongVersions({ parts.prefs(VERSIONS) }) { SongVersions.shared?.reload() })
            add(PrefsKinds.Dislikes({ parts.prefs(DISLIKES) }))
            add(PrefsKinds.Exclusions({ parts.prefs(EXCLUSIONS) }) { Exclusions.reloadAll() })
            add(PrefsKinds.FavoriteArtists({ parts.prefs(ARTIST_PREFS) }))
            add(PrefsKinds.Covers(CoverBookOf(parts.covers), store))
            add(PrefsKinds.KeptPlaylists(parts.settings))
            parts.database?.let { db ->
                val sdb = DesktopSyncDb(db)
                add(DbKinds.TagsKind(sdb, store))
                add(DbKinds.SongsKind(sdb))
                add(DbKinds.PlaysKind(sdb))
                // Likes only while signed out of YouTube: the runner leaves the kind out while signed in (likesGate).
                add(DbKinds.LikesKind(sdb, store, on = likesOn))
            }
            add(UserLyricsKind(parts.userLyrics))
            val gate = { parts.settings.current.behavior.syncLookSettings }
            add(LookKinds.Settings(parts.settings, gate, store))
            add(LookKinds.Looks(parts.looks, gate))
            // Lists last, after their owners.
            addAll(LibraryKinds.all(parts.library, store).filter { it.name == com.prism.music.sync.SyncKinds.PLAYLIST_SONG })
        }

        const val BEST_PARTS = "best_part_mine"
        const val LYRIC_OFFSETS = "lyric_offsets"
        const val VERSIONS = "song_versions"
        const val DISLIKES = "dislikes"
        const val EXCLUSIONS = "exclusions"
        const val ARTIST_PREFS = "artist_prefs"
    }

    /** The desktop's own covers as sync's [PrefsKinds.CoverBook]: nothing kept, nothing taken, until covers exist this run. */
    private class CoverBookOf(private val covers: () -> OwnCovers?) : PrefsKinds.CoverBook {
        override fun kept(): Map<String, String>? = covers()?.kept()
        override fun applySynced(changed: Map<String, String?>) {
            covers()?.applySynced(changed) ?: throw IllegalStateException("covers aren't open yet")
        }
    }
}
