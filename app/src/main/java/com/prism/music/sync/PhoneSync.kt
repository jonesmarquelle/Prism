package com.prism.music.sync

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.prism.music.AppContainer
import com.prism.music.container
import com.prism.music.data.PrismLibrary
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import com.prism.music.data.looks.LookStore
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncPairings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The phone's database for the sync kinds: Room's own transactions. */
class RoomSyncDb(private val db: PrismDatabase) : SyncDb {
    override fun <T> write(block: suspend (PrismDatabase) -> T): T = runBlocking { db.withTransaction { block(db) } }
    override fun <T> read(block: suspend (PrismDatabase) -> T): T = runBlocking { block(db) }
}

/**
 * Sync on the phone (plan-sync.md, Part 2): the shared kinds on the phone's stores, and the runner. **When** it syncs:
 * - about 5 s after a change here ([SyncSignal], the synced settings), with a scan first;
 * - when Prism comes to the front ([start]'s activity count going from none to one), on Wi-Fi;
 * - every hour in the background on an unmetered network ([SyncWorker]), while a device is paired;
 * - at once after a pairing ([SyncControl.firstSync]) or Settings → Sync's "Sync now" (any network).
 * Nothing runs while no device is paired, and an exchange only once a transport is plugged in ([SyncRunner.transport]).
 *
 * Wiring (the integration's, not this file's): `AppContainer.sync = PhoneSync.of(c, pairings).also { it.start(app) }.control`;
 * [current] is then set, for the play and history hooks.
 */
class PhoneSync(
    val filesDir: File,
    private val parts: Parts,
    private val pairings: SyncPairings = MemorySyncPairings(),
    private val scope: CoroutineScope,
    /** Whether an exchange may start now: on Wi-Fi (an unmetered network). */
    mayExchange: () -> Boolean = { true },
    transport: SyncTransport? = null,
    debounceMs: Long = SyncRunner.DEBOUNCE_MS,
    reasonWords: (SyncStatus.Failed) -> String = { it.words },
    log: (String) -> Unit = { android.util.Log.w("PrismSync", it) },
) {
    /** The phone's stores the kinds read and write ([of] takes them from the app's container). */
    class Parts(
        val library: PrismLibrary,
        val settings: SettingsRepository,
        val prefs: (String) -> SharedPreferences,
        val database: PrismDatabase? = null,
        val covers: PrefsKinds.CoverBook? = null,
        val looks: () -> LookStore? = { null },
        val userLyrics: () -> UserLyricsStore? = { null },
        /** Re-reads the stores that keep a copy in memory, once a kind's changes are in (by kind name). */
        val reload: (String) -> Unit = {},
    )

    private val store = AtomicReference<SyncStore?>()
    val kinds: List<DataKind> = kinds(parts) { store.get() }

    /** The app, once [start] ran (for the background try). */
    @Volatile private var app: Application? = null

    /**
     * A try that failed with something still to send sets up one SyncWorker try in a minute on an unmetered network
     * ([SyncWorker.once]): a cached app's own network is blocked (Android 16), a job's isn't while it runs.
     */
    val backgroundRetry = BackgroundRetry { app?.let { SyncWorker.once(it) } }

    val runner: SyncRunner = SyncRunner(
        FileSyncStorage(File(filesDir, DIR)), kinds, pairings, scope, transport,
        mayExchange = mayExchange,
        debounceMs = debounceMs,
        prepare = { e ->
            store.set(e.store)
            parts.database?.let { db -> if (DbKinds.seedPlays(e.store, RoomSyncDb(db)).heldBack > 0) full() else runner.release(SyncFailure.FULL) }
        },
        met = MetPeers(File(File(filesDir, DIR), MET)),
        // The phone is where the listener's Prism already is: in a first sync its Looks and settings are kept (D3).
        firstSyncYields = false,
        reasonWords = reasonWords,
        log = log,
        limits = SyncLimits.PHONE,
        gate = { parts.settings.current.behavior.syncLookSettings },
        // Signed in, likes are the account's: they travel over home sync only while signed out.
        likesGate = { !parts.settings.current.isLoggedIn },
        backgroundRetry = backgroundRetry,
    )

    /** Sync's controls for Settings → Sync and the setup: the runner itself. */
    val control: SyncControl get() = runner

    private fun full() = runner.held(SyncFailure.FULL)

    /**
     * A change of this device's written straight to the store (a play, a removal), off the caller's thread: the store
     * may still be opening. Then an exchange without a scan (the change is its own).
     */
    private fun write(block: (SyncStore) -> Unit): kotlinx.coroutines.Job? {
        if (pairings.peers.value.isEmpty() && store.get() == null) return null
        return scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runner.engine()?.store?.let { runCatching { block(it) }.onFailure { e -> android.util.Log.w("PrismSync", "write failed: $e") } }
            runner.changed(scan = false)
        }
    }

    /** A play the phone just wrote (PlaybackService): recorded for the other devices. */
    fun recordPlay(e: PlayEventEntity, song: SongEntity?) = write { s -> if (DbKinds.recordPlay(s, e, song) == DbKinds.Recorded.HELD) full() }

    /** Plays taken out of history ("Remove from history"): gone on the other devices too. */
    fun playsRemoved(events: List<PlayEventEntity>) = write { if (!DbKinds.removePlays(it, events)) full() }

    /** Undo of a removal: the plays back, on the other devices too. */
    fun playsRestored(events: List<PlayEventEntity>, songs: Map<String, SongEntity>) = write { if (!DbKinds.restorePlays(it, events, songs)) full() }

    /** Starts syncing for this run (see the class's "When"). [app]: for the front-of-screen and hourly triggers. */
    fun start(app: Application?) {
        current = this
        this.app = app
        SyncSignal.listener = runner::changed
        scope.launch {
            parts.settings.prefsNow.map { p -> p.asMap().filterKeys { it.name in LookKinds.SYNCED } }.distinctUntilChanged().drop(1).collect { runner.changed() }
        }
        // Signed in or out: likes stop or start again (signed in, they're the account's). Off is kept at once, before the
        // account's likes are read in (that drops the ones that aren't the account's).
        scope.launch {
            parts.settings.flow.map { it.isLoggedIn }.distinctUntilChanged().drop(1).collect { signedIn ->
                if (signedIn) runner.likesOff()
                runner.changed()
            }
        }
        // "Keep look and settings the same" turned on or off: the runner registers the Looks and settings kinds again.
        scope.launch { parts.settings.flow.map { it.behavior.syncLookSettings }.distinctUntilChanged().drop(1).collect { runner.changed() } }
        scope.launch {
            pairings.peers.map { it.isNotEmpty() }.distinctUntilChanged().collect { paired ->
                if (app != null) runCatching { SyncWorker.schedule(app, paired) }
                if (paired) runner.changed()
            }
        }
        app?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0 && pairings.peers.value.isNotEmpty()) scope.launch { runCatching { runner.syncAll() } }
            }
            override fun onActivityStopped(activity: Activity) { started = (started - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    companion object {
        /** `files/sync`: the sync store (left out of every backup; a restore empties it). */
        const val DIR = com.prism.music.data.Backup.SYNC_DIR
        private const val MET = "met-devices"

        // The phone's prefs files the kinds keep (the same names Bring and the backups use).
        const val BEST_PARTS = "best_part_mine"
        const val LYRIC_OFFSETS = "lyric_offsets"
        const val VERSIONS = "song_versions"
        const val DISLIKES = "dislikes"
        const val EXCLUSIONS = "exclusions"
        const val ARTIST_PREFS = "artist_prefs"

        /** The songs liked here by another device over home sync (`ids`): kept out of the Liked songs playlist. */
        const val RECEIVED_LIKES = "sync_received_likes"

        /** [RECEIVED_LIKES] in [prefs]. */
        fun receivedLikes(prefs: SharedPreferences): Set<String> = prefs.getStringSet("ids", null)?.toSet().orEmpty()

        /** Adds [add] to [RECEIVED_LIKES] and takes [remove] out (liked here, or seen on the account: the listener's own). */
        @Synchronized
        fun noteReceivedLikes(prefs: SharedPreferences, add: Collection<String> = emptyList(), remove: Collection<String> = emptyList()) {
            val now = receivedLikes(prefs)
            val next = now + add - remove.toSet()
            if (next != now) prefs.edit().putStringSet("ids", next).commit()
        }

        /**
         * Likes are off from now on (signed in, or about to read the account's likes; [SyncRunner.likesOff]). Called
         * before anything drops a like here, whether or not sync has started this run: then straight into the store's
         * folder, when there is one.
         */
        fun likesOff(filesDir: File) {
            current?.let { it.runner.likesOff(); return }
            val dir = File(filesDir, DIR)
            if (dir.isDirectory) runCatching { com.prism.music.sync.FileSyncStorage(dir).setFlag(SyncRunner.LIKES_OFF, true) }
        }

        /** The phone's sync once it's wired in ([start]): PlaybackService and "Remove from history" tell it. */
        @Volatile var current: PhoneSync? = null
            private set

        /** The phone's sync on the app's own stores. [pairings]: the handoff's sync pairings. */
        fun of(
            c: AppContainer,
            pairings: SyncPairings,
            reasonWords: (SyncStatus.Failed) -> String = { f -> c.app.getString(SyncWords.reasonId(f.reason)) },
        ): PhoneSync {
            val app = c.app
            val prefs = { name: String -> app.getSharedPreferences(name, Context.MODE_PRIVATE) }
            val parts = Parts(
                library = c.prismLibrary,
                settings = c.settings,
                prefs = prefs,
                database = c.db,
                covers = c.covers.syncBook,
                looks = { c.looks },
                userLyrics = { c.userLyrics },
                reload = { kind ->
                    when (kind) {
                        SyncKinds.SONG_VERSION -> c.versions.reload()
                        SyncKinds.FAVORITE_ARTIST -> c.artistPrefs.reload()
                        SyncKinds.EXCLUSION -> com.prism.music.data.foryou.Exclusions.reloadAll()
                        SyncKinds.DISLIKE -> c.library.dislikedIds.value = prefs(DISLIKES).getStringSet("ids", emptySet()).orEmpty().toSet()
                    }
                },
            )
            val wifi = { app.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == false }
            return PhoneSync(app.filesDir, parts, pairings, c.scope, mayExchange = wifi, reasonWords = reasonWords)
        }

        /** The kinds on the phone's stores, owners before their lists (the same kinds and names as the desktop's). */
        fun kinds(parts: Parts, store: () -> SyncStore?): List<DataKind> = buildList {
            val library = LibraryKinds.all(parts.library, store)
            addAll(library.filterNot { it.name == SyncKinds.PLAYLIST_SONG })
            add(PrefsKinds.BestParts({ parts.prefs(BEST_PARTS) }) { parts.reload(SyncKinds.BEST_PART) })
            add(PrefsKinds.LyricOffsets({ parts.prefs(LYRIC_OFFSETS) }) { parts.reload(SyncKinds.LYRIC_OFFSET) })
            add(PrefsKinds.SongVersions({ parts.prefs(VERSIONS) }) { parts.reload(SyncKinds.SONG_VERSION) })
            add(PrefsKinds.Dislikes({ parts.prefs(DISLIKES) }) { parts.reload(SyncKinds.DISLIKE) })
            add(PrefsKinds.Exclusions({ parts.prefs(EXCLUSIONS) }) { parts.reload(SyncKinds.EXCLUSION) })
            add(PrefsKinds.FavoriteArtists({ parts.prefs(ARTIST_PREFS) }) { parts.reload(SyncKinds.FAVORITE_ARTIST) })
            parts.covers?.let { add(PrefsKinds.Covers(it, store)) }
            add(PrefsKinds.KeptPlaylists(parts.settings))
            parts.database?.let { db ->
                val sdb = RoomSyncDb(db)
                add(DbKinds.TagsKind(sdb, store))
                add(DbKinds.SongsKind(sdb))
                add(DbKinds.PlaysKind(sdb))
                // Likes only while signed out of YouTube: the runner leaves the kind out while signed in (likesGate).
                // Those that came from another device are noted, so none of them is ever sent to an account.
                add(DbKinds.LikesKind(sdb, store, on = { !parts.settings.current.isLoggedIn }) { liked, unliked ->
                    noteReceivedLikes(parts.prefs(RECEIVED_LIKES), add = liked, remove = unliked)
                })
            }
            add(UserLyricsKind(parts.userLyrics))
            val gate = { parts.settings.current.behavior.syncLookSettings }
            add(LookKinds.Settings(parts.settings, gate, store))
            add(LookKinds.Looks(parts.looks, gate))
            // Lists last, after their owners.
            addAll(library.filter { it.name == SyncKinds.PLAYLIST_SONG })
        }
    }
}

/** The hourly sync in the background, on an unmetered network, while a device is paired. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // The container makes the phone's sync on first use (AppContainer.phoneSync), off the main thread here.
        val sync = runCatching { applicationContext.container.phoneSync }.getOrNull() ?: return Result.success()
        // A try in the background sets up no other one when it fails (BackgroundRetry): it can't go on by itself.
        sync.backgroundRetry.inBackground = true
        try {
            runCatching { sync.runner.syncAll() }
        } finally {
            sync.backgroundRetry.inBackground = false
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "prism_sync_hourly"
        private const val ONCE = "prism_sync_once"

        /**
         * One sync try in the background in about a minute, on an unmetered network (a try that failed with something
         * still to send; [BackgroundRetry] makes it once per run of failures). One waiting already: kept as it is.
         */
        fun once(context: Context) {
            val net = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONCE, androidx.work.ExistingWorkPolicy.KEEP,
                androidx.work.OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(net).setInitialDelay(1, TimeUnit.MINUTES).build(),
            )
        }

        /** On while a device is paired, off once none is. */
        fun schedule(context: Context, paired: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!paired) { wm.cancelUniqueWork(NAME); return }
            val net = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS).setConstraints(net).build())
        }
    }
}
