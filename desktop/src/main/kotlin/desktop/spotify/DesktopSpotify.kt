package desktop.spotify

import com.prism.music.R
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.MatchResult
import com.prism.music.data.imports.TrackMatcher
import com.prism.music.data.imports.TrackToMatch
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.spotify.ApiLibrary
import com.prism.music.data.spotify.SessionTokens
import com.prism.music.data.spotify.SpotifyCodeBook
import com.prism.music.data.spotify.SpotifyLibrary
import com.prism.music.data.spotify.SpotifyWeb
import com.prism.music.data.spotify.SpotifyWebParse
import com.prism.music.data.spotify.WebLibrary
import com.prism.music.data.spotify.Pkce
import com.prism.music.data.spotify.SpotifyApi
import com.prism.music.data.spotify.SpotifyError
import com.prism.music.data.spotify.SpotifyFeature
import com.prism.music.data.spotify.SpotifyGuard
import com.prism.music.data.spotify.SpotifyOAuth
import com.prism.music.data.spotify.SpotifyPlaylists
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.TokenBox
import com.prism.music.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/**
 * Spotify on the desktop (milestone 4, B6): the phone's connection through the listener's own developer app (Spotify's
 * official Web API, Authorization Code with PKCE), with the phone's own client, store, guard and playlists' mirror
 * (shared as they are). What differs:
 * - The sign-in comes back to the same loopback address the phone registers (`http://127.0.0.1:43827/callback`), so one
 *   developer app serves both; [SignInListener] listens there only while a sign-in waits, and its page tells the listener
 *   to close the tab (a computer doesn't open the phone's `prism://`).
 * - The tokens are in [store]'s auth prefs, a file sealed for this Windows user (desktop.services.SealedPrefs, DPAPI),
 *   so the box itself is plain ([PlainBox]); never in the settings file, a backup or a log.
 * - The mirrored playlists live on [SpotifyShelf] (the desktop has no Prism playlists yet) and show in Library.
 * - Only "Your playlists" (and Keep in step) are offered. Recent plays and Top songs need the desktop's Replay sources and
 *   mixes to take them; Liked Songs both ways needs likes kept in Prism only (the phone's default for imported likes),
 *   which the desktop doesn't have: they wait.
 * - "Sign in to Spotify" (milestone 7, B7, [signIn]): the phone's web-player session, read only, with Edge or Chrome in
 *   place of Android's WebView ([SpotifyWebSession]: cookies sealed with DPAPI, never in settings, logs or backups). Its
 *   reads are the phone's own ([SpotifyWeb], [WebLibrary]); Liked Songs come in as one more playlist ([WithLikedSongs]),
 *   and the playlists the listener follows can come too ("Followed playlists too"). Signing in gives up an own-key
 *   connection, as on the phone; Disconnect wipes the session's token and cookies.
 * The playlists are read again on the phone's schedule ([runScheduled], every few hours from Prism's background jobs:
 * all of them once a day, songs matched since put in their places at every run), and when one is opened (Keep in step).
 */
class DesktopSpotify(
    val store: SpotifyStore,
    http: OkHttpClient,
    /** The mirror's files (`<data>\spotify`): playlists.json, followed.json and the shelf. */
    private val dir: File,
    /** The database now (null when there is none this run). */
    private val database: () -> PrismDatabase?,
    /** Bring your history's importer on that database: Spotify's songs are matched with every import's. */
    private val importer: HistoryImporter,
    /** YouTube Music's song search, for the matcher. */
    search: suspend (String) -> List<Song>,
    private val scope: CoroutineScope,
    /** Opens a page in the listener's browser; false when it couldn't. */
    private val openBrowser: (String) -> Boolean,
    /** Starts Bring your history's background matching (the songs a run lined up). */
    private val startMatching: () -> Unit = {},
    /** The loopback port the sign-in listens on (the one registered; 0 in tests: any free port). */
    private val port: Int = SpotifyOAuth.PORT,
    private val waitMs: Long = WAIT_MS,
    private val now: () -> Long = System::currentTimeMillis,
    /** Spaces Spotify's requests (a test passes a no-op). */
    apiPause: suspend (Long) -> Unit = { delay(it) },
    /** Spaces the matching of a playlist's first songs when it's opened (a test passes a no-op). */
    private val matchPause: suspend (Long) -> Unit = { delay(it) },
    /** Matching for a test: a song for each track (null: none), in place of YouTube Music's search. */
    matchForTest: (suspend (TrackToMatch) -> Song?)? = null,
    /** "Sign in to Spotify" (B7); null: not offered (no browser piece this run). */
    val web: SpotifyWebSession? = null,
    /**
     * A Spotify data download's Liked Songs and playlists (desktop.data.imports.DownloadLibrary's shelf): listed in
     * Library after the connection's, whether connected or not, and never taken away by Disconnect.
     */
    val downloads: SpotifyShelf? = null,
) {
    val api = SpotifyApi(http, store, now, apiPause)
    val shelf = SpotifyShelf(File(dir, "shelf.json"))
    val guard = SpotifyGuard(store.prefs, SpotifyFeature.PLAYLISTS, now)

    private val matcher = TrackMatcher(search)
    private val match: suspend (TrackToMatch) -> MatchResult = matchForTest?.let { f ->
        { t: TrackToMatch ->
            f(t)?.let { MatchResult(com.prism.music.data.imports.MatchStatus.SURE, it, listOf(it)) }
                ?: MatchResult(com.prism.music.data.imports.MatchStatus.NONE, null, emptyList())
        }
    } ?: { t -> matcher.match(t) }

    // ---- The sign-in's reads (B7): the phone's own, read only

    /** The session's token: the kept one while it lasts, else one fetched by [web]'s hidden page. */
    val sessionTokens: SessionTokens? = web?.let { SessionTokens(store, it, now) }

    /** The session's reads (the web player's own GraphQL). Nothing through it can change anything on Spotify. */
    val reads: SpotifyWeb? = sessionTokens?.let { t ->
        SpotifyWeb(http, t, SpotifyCodeBook(store.prefs, http, now), userAgent = { web?.userAgent.orEmpty() }, now = now, pause = apiPause)
    }

    private val webLibrary: SpotifyLibrary? = reads?.let { r ->
        WithLikedSongs(
            WebLibrary(r) { p -> SpotifyPlaylists.isYours(p, store.userId.orEmpty()) || p.id in mirrorOn?.second?.mirror()?.brought.orEmpty() },
            likesOn = { _options.value.likes }, playlistsOn = { _options.value.playlists },
            owner = { store.userId.orEmpty() }, ownerName = { store.userName ?: store.userId.orEmpty() },
            title = { tr(R.string.spot_session_likes) },
            likedCount = { SpotifyWebParse.liked(r.read("fetchLibraryTracks", WebLibrary.pageVars(1, 0))).total },
        )
    }
    private val ownLibrary = ApiLibrary(api)

    /**
     * "Spotify's canvas first" (B31): a song's canvas through the sign-in's reads, for whatever draws a canvas. Asks
     * nothing until its switch is on ([setCanvas], off by default) and the session is signed in.
     */
    val canvas: SpotifyCanvasFinder? = reads?.let { r ->
        SpotifyCanvasFinder(
            enabled = { _options.value.canvas && store.sessionOn && !store.sessionEnded },
            read = { op, v -> r.read(op, v) }, quietUntil = { r.quietUntil }, now = now,
            // Spotify ended the session while a canvas was asked for: the card says so, as a library read would.
            onRevoked = { if (store.sessionOn && store.sessionEnded) _connection.value = Connection.Revoked },
        )
    }

    private fun canvasForget() { canvas?.forget() }

    /** The library as the connection reads it now: the sign-in's reads, or the listener's own developer app. */
    private val library: () -> SpotifyLibrary = { webLibrary?.takeIf { store.sessionOn } ?: ownLibrary }

    /** Connected by the sign-in on Spotify's page (not by the listener's own developer app). */
    val bySession: Boolean get() = store.sessionOn

    /** The phone's mirror, on the database now (made again if the database was swapped by a restore). */
    private var mirrorOn: Pair<PrismDatabase, SpotifyPlaylists>? = null

    @Synchronized
    private fun playlists(): SpotifyPlaylists? {
        val db = database() ?: return null
        mirrorOn?.let { (d, p) -> if (d === db) return p }
        return SpotifyPlaylists(api, db, importer, dir, shelf, match, matchPause, library).also { mirrorOn = db to it }
    }

    // ---- The connection

    sealed interface Connection {
        data object None : Connection
        /** The browser is open on Spotify's page; Prism waits for its answer. */
        data object Waiting : Connection
        /** "Sign in to Spotify": its window is open (or the first token is being fetched). */
        data object SigningIn : Connection
        data class Connected(val name: String) : Connection
        /** Spotify took the access back: Reconnect. */
        data object Revoked : Connection
        /** The last try didn't work ([message] says why, in the listener's words); [signIn]: "Sign in to Spotify"'s. */
        data class Failed(val message: String, val signIn: Boolean = false) : Connection
    }

    private fun connectionNow(): Connection = when {
        store.sessionOn && store.sessionEnded -> Connection.Revoked
        store.revoked -> Connection.Revoked
        store.connected -> Connection.Connected(store.userName ?: store.userId.orEmpty())
        else -> Connection.None
    }

    private val _connection = MutableStateFlow(connectionNow())
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    val connected: Boolean get() = store.connected

    private var waiting: Job? = null
    private var listener: SignInListener? = null

    /**
     * Opens Spotify's authorize page in the browser for [clientId] and waits (up to [waitMs]) on the loopback address for
     * its answer. False when the Client ID can't be one.
     */
    @Synchronized
    fun connect(clientId: String): Boolean {
        val id = clientId.trim()
        if (!SpotifyOAuth.validClientId(id)) return false
        store.clientId = id
        cancelConnect()
        val verifier = Pkce.verifier()
        val state = Pkce.state()
        val l = runCatching { SignInListener(tr(R.string.d_spot_browser_done), port) }.getOrElse {
            _connection.value = Connection.Failed(tr(R.string.spot_failed_receiver)); return true
        }
        listener = l
        val redirect = SpotifyOAuth.redirectUri(l.port)
        val url = SpotifyOAuth.authorizeUrl(id, redirect, state, Pkce.challenge(verifier))
        if (!openBrowser(url)) {
            l.close()
            if (listener === l) listener = null
            _connection.value = Connection.Failed(tr(R.string.d_spot_no_browser))
            return true
        }
        _connection.value = Connection.Waiting
        waiting = scope.launch(Dispatchers.IO) {
            try {
                val end = now() + waitMs
                while (true) {
                    val left = end - now()
                    val query = if (left > 0) l.await(left) else null
                    if (!isActive || synchronized(this@DesktopSpotify) { listener !== l }) return@launch
                    // Timed out (the tab was left): back to as it was.
                    if (query == null) { _connection.value = connectionNow(); return@launch }
                    when (val cb = SpotifyOAuth.parseCallback(query, state)) {
                        is SpotifyOAuth.Callback.WrongState, SpotifyOAuth.Callback.Invalid -> continue
                        is SpotifyOAuth.Callback.Refused -> {
                            log("sign-in refused: ${cb.error}")
                            _connection.value = Connection.Failed(
                                if (cb.error == "access_denied") tr(R.string.spot_failed_denied) else tr(R.string.spot_failed_refused, cb.error),
                            )
                            return@launch
                        }
                        is SpotifyOAuth.Callback.Code -> { finish(id, cb.code, redirect, verifier); return@launch }
                    }
                }
            } finally {
                l.close()
                synchronized(this@DesktopSpotify) { if (listener === l) listener = null }
            }
        }
        return true
    }

    private suspend fun finish(clientId: String, code: String, redirect: String, verifier: String) {
        try {
            val p = api.exchange(clientId, code, redirect, verifier)
            // One route at a time: an ended (or any) web-player session goes with its cookies and canvases.
            store.clearSession()
            web?.signOut()
            canvasForget()
            log("connected")
            _connection.value = Connection.Connected(p.name)
            if (options.value.playlists) scope.launch { run() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("sign-in didn't finish: ${e.javaClass.simpleName}")
            store.clearTokens()
            _connection.value = Connection.Failed(
                when (e) {
                    is SpotifyError.Forbidden -> tr(R.string.spot_failed_forbidden)
                    is SpotifyError.Revoked -> tr(R.string.spot_failed_client)
                    else -> tr(R.string.spot_failed_network)
                },
            )
        }
    }

    /** Stops waiting for Spotify's page (the listener closes at once), or for the sign-in's window (it closes). */
    @Synchronized
    fun cancelConnect() {
        waiting?.cancel(); waiting = null
        listener?.close(); listener = null
        // The sign-in run winds up by itself (its window closes, what it kept goes) and then says how things stand.
        signing?.cancel()
        if (_connection.value == Connection.Waiting || _connection.value == Connection.SigningIn) _connection.value = connectionNow()
    }

    // ---- "Sign in to Spotify" (B7)

    /** The sign-in run now; a newer one, or Disconnect, waits for it to end (window closed, its leftovers gone). */
    private var signing: Job? = null
    /** Which run may still change [connection]: a newer sign-in or a Disconnect makes the older one's words void. */
    private var runId = 0L
    /** One sign-in or Disconnect at a time, each start to end. */
    private val signLock = Mutex()

    /** "Sign in to Spotify" is offered: a browser to sign in with is on this computer. */
    val canSignIn: Boolean get() = web?.available == true

    /** Shows [c] if run [my] is still the latest and wasn't cancelled. */
    private suspend fun show(my: Long, c: Connection) {
        val active = currentCoroutineContext().isActive
        synchronized(this) { if (runId == my && active) _connection.value = c }
    }

    /**
     * Opens Spotify's own sign-in page in a small browser window and waits for the listener to sign in there; then the
     * first token is fetched and the account's name read ([Connection.Connected]). False when it isn't offered.
     */
    @Synchronized
    fun signIn(): Boolean {
        val w = web ?: return false
        cancelConnect()
        val before = signing
        val my = ++runId
        _connection.value = Connection.SigningIn
        signing = scope.launch(Dispatchers.IO) {
            before?.join()
            signLock.withLock {
                if (synchronized(this@DesktopSpotify) { runId != my }) return@withLock
                var saved = false
                var connected = false
                try {
                    when (val r = w.signIn()) {
                        SpotifyWebSession.SignIn.Done -> { saved = true; connected = sessionSignedIn(my) }
                        SpotifyWebSession.SignIn.Closed -> show(my, connectionNow())
                        SpotifyWebSession.SignIn.NoBrowser -> show(my, Connection.Failed(tr(R.string.d_spot_signin_no_browser), signIn = true))
                        is SpotifyWebSession.SignIn.Failed -> {
                            log("sign-in window: ${r.why}")
                            show(my, Connection.Failed(tr(R.string.spot_signin_failed), signIn = true))
                        }
                    }
                } finally {
                    // Cookies this run kept, for a sign-in that didn't finish (failed or cancelled): they go.
                    if (saved && !connected) withContext(NonCancellable) {
                        store.clearSession()
                        w.signOut()
                        synchronized(this@DesktopSpotify) { if (runId == my && _connection.value !is Connection.Failed) _connection.value = connectionNow() }
                    }
                }
            }
        }
        return true
    }

    /**
     * Signed in on Spotify's page: the first token (the hidden page), then the account's name. One route at a time: an
     * own-key connection is given up. True once connected; false (the caller wipes the session) when it didn't finish.
     */
    private suspend fun sessionSignedIn(my: Long): Boolean {
        val tokens = sessionTokens ?: return false
        val r = reads ?: return false
        return try {
            if (store.tokens() != null) store.clearTokens()
            if (!tokens.begin()) throw SpotifyError.Unavailable(0, "no token after the sign-in")
            val p = SpotifyWebParse.profile(r.read("profileAttributes"))
            // Cancelled meanwhile (Cancel, a newer sign-in, Disconnect): nothing is kept.
            currentCoroutineContext().ensureActive()
            store.userId = p.id
            store.userName = p.name
            log("connected by sign-in")
            show(my, Connection.Connected(p.name))
            if (anyOn()) scope.launch { run() }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("sign-in didn't finish: ${e.javaClass.simpleName}")
            show(my, Connection.Failed(if (e is SpotifyError.Revoked) tr(R.string.spot_signin_failed) else tr(R.string.spot_failed_network), signIn = true))
            false
        }
    }

    /**
     * Forgets the connection: the tokens, what was read, the playlists in Library; the Client ID too when [clientIdToo].
     * Not cancellable once begun (a half-done disconnect would keep the playlists and their files). A sign-in going on
     * is cancelled and waited for first, so nothing it does lands after.
     */
    suspend fun disconnect(clientIdToo: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        val inFlight = synchronized(this@DesktopSpotify) {
            runId++
            cancelConnect()
            signing
        }
        inFlight?.cancelAndJoin()
        signLock.withLock {
            // The tokens first, so a run going on now stops at its next request; then it is waited for. The sign-in's
            // cookies go too (also those of a sign-in that never finished).
            store.wipe(clientIdToo)
            web?.signOut()
            canvasForget()
            running.withLock {
                playlists()?.let { runCatching { it.forget(keep = false) } }
                // Whatever the mirror didn't name (a shelf without a database this run) goes too.
                shelf.lists.value.forEach { shelf.delete(it.id) }
            }
            dir.listFiles()?.forEach { it.deleteRecursively() }
            guard.reset()
            _options.value = optionsNow()
            changed()
            _connection.value = Connection.None
        }
        log("disconnected")
    }

    // ---- The switches (in the "spotify" prefs, as on the phone: on_playlists, keep_in_step)

    /**
     * [likes] and [followedToo] are the sign-in's only (B7: the phone's on_likes and followed_too keys); [canvas] is
     * "Spotify's canvas first" (B31, the sign-in only, off by default).
     */
    data class Options(
        val playlists: Boolean = false,
        val keepInStep: Boolean = true,
        val likes: Boolean = false,
        val followedToo: Boolean = false,
        val canvas: Boolean = false,
    )

    private fun optionsNow() = Options(
        store.prefs.getBoolean("on_playlists", false), store.prefs.getBoolean("keep_in_step", true),
        store.prefs.getBoolean("on_likes", false), store.prefs.getBoolean("followed_too", false),
        store.prefs.getBoolean(CANVAS_KEY, false),
    )
    private val _options = MutableStateFlow(optionsNow())
    val options: StateFlow<Options> = _options.asStateFlow()

    /** Something is read from Spotify: "Your playlists", or (the sign-in only) Liked Songs. */
    private fun anyOn(): Boolean = _options.value.playlists || (store.sessionOn && _options.value.likes)

    /** "Your playlists": on, they are read at once; off, they leave Library. */
    fun setPlaylists(on: Boolean): Job = setSwitch("on_playlists", on)

    /** "Liked Songs" (the sign-in): on, they come in as a playlist of their own; off, it leaves Library. */
    fun setLikes(on: Boolean): Job = setSwitch("on_likes", on)

    /** "Followed playlists too" (the sign-in): the playlists the listener follows come in by themselves, the first 50. */
    fun setFollowedToo(on: Boolean): Job = setSwitch("followed_too", on)

    /** One of the switches that change what is read: read again at once; with nothing left on, all of it leaves Library. */
    private fun setSwitch(key: String, on: Boolean): Job {
        store.prefs.edit().putBoolean(key, on).apply()
        _options.value = optionsNow()
        guard.reset()
        return scope.launch {
            if (anyOn()) run()
            else running.withLock {
                if (!anyOn()) {
                    playlists()?.let { runCatching { it.forget(keep = false) } }
                    changed()
                }
            }
        }
    }

    /** "Spotify's canvas first" (B31): off forgets what was found. */
    fun setCanvas(on: Boolean) {
        store.prefs.edit().putBoolean(CANVAS_KEY, on).apply()
        _options.value = optionsNow()
        if (!on) canvasForget()
    }

    fun setKeepInStep(on: Boolean) {
        store.prefs.edit().putBoolean("keep_in_step", on).apply()
        _options.value = optionsNow()
    }

    // ---- Running

    private val running = Mutex()

    private val _refreshing = MutableStateFlow(false)
    /** A read of the playlists is going on ("Refresh now" says so). */
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** "Refresh now": the playlists read again at once, whatever the day's run did. */
    fun refreshNow(): Job = scope.launch { run() }

    /** The background job (every few hours): all the playlists once a day, songs matched since put in their places. */
    suspend fun runScheduled() = run(scheduled = true)

    /** Reads the playlists (or, [scheduled] within a day of the last read, only places songs matched since). */
    suspend fun run(scheduled: Boolean = false) = running.withLock {
        if (!store.connected || !anyOn()) return@withLock
        if (!guard.mayRun()) return@withLock
        val p = playlists() ?: return@withLock
        _refreshing.value = true
        try {
            val t = now()
            if (!scheduled || t - p.mirror().listedAt >= DAILY_MS) {
                p.refreshAll(store.userId.orEmpty(), t, bringAll = store.sessionOn && _options.value.followedToo)
            } else p.reapply()
            guard.succeeded()
            startMatching()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SpotifyError.Revoked) {
            log("playlists: access taken back")
            _connection.value = Connection.Revoked
        } catch (e: SpotifyError.NotConnected) {
            _connection.value = connectionNow()
        } catch (e: Exception) {
            guard.failed(e)
        } finally {
            _refreshing.value = false
            changed()
        }
    }

    /** Bring your history's matching found some songs: they go into their playlists now (nothing is asked of Spotify). */
    suspend fun placeMatched() {
        if (!store.connected || !anyOn()) return
        running.withLock { playlists()?.let { runCatching { it.reapply() } }; changed() }
    }

    /** Places matched songs a moment after Bring your history's matching changes anything ([changes]: its counts). */
    @OptIn(FlowPreview::class)
    fun watchMatches(changes: Flow<*>): Job = scope.launch { changes.drop(1).debounce(PLACE_AFTER_MS).collect { placeMatched() } }

    /** A Spotify playlist's page opened ([id], its shelf id): Keep in step reads it again if Spotify says it changed. */
    fun opened(id: String): Job? {
        if (!store.connected || !anyOn() || !SpotifyShelf.isShelf(id) || !guard.mayRun()) return null
        return scope.launch {
            running.withLock {
                val p = playlists() ?: return@withLock
                try {
                    p.refreshOne(id, readAgain = _options.value.keepInStep)
                    guard.succeeded()
                } catch (e: CancellationException) { throw e } catch (e: SpotifyError.Revoked) {
                    _connection.value = Connection.Revoked
                } catch (e: Exception) { guard.failed(e) } finally { changed() }
            }
        }
    }

    // ---- What Library shows

    /** Playlists listed in Library, made from the shelf and the mirror (its Spotify picture, owner and filling). */
    data class Shown(val item: PlaylistItem, val songs: Int)

    private val _shown = MutableStateFlow<List<Shown>>(emptyList())

    /** The Spotify playlists Library lists while "Your playlists" is on and connected, in Spotify's order. */
    val shown: StateFlow<List<Shown>> = _shown.asStateFlow()

    /**
     * How many playlists the listener follows that aren't brought in: a developer app can't read them (the page says so);
     * with the sign-in, "Followed playlists too" brings them.
     */
    val notYours: Int get() = playlists()?.mirror()?.notYours ?: 0

    /** Brings [shown] up to date with the shelf and the mirror. */
    fun changed() {
        val on = store.connected && anyOn()
        val p = if (on) playlists() else null
        val fromDownload = downloads?.lists?.value.orEmpty().map { l ->
            Shown(PlaylistItem(l.id, l.title, tr(R.string.d_spot_download_subtitle), l.songs.firstOrNull()?.thumbnail), l.songs.size)
        }
        if (p == null) { _shown.value = fromDownload; return }
        val filling = p.filling.value
        val byId = shelf.lists.value.associateBy { it.id }
        _shown.value = p.mirror().lists.mapNotNull { m ->
            val id = m.prismId?.takeIf { !m.removed } ?: return@mapNotNull null
            val list = byId[id] ?: return@mapNotNull null
            val fill = filling[id]
            val subtitle = if (fill != null) tr(R.string.spot_playlist_syncing, fill.done, fill.total)
            else tr(R.string.spot_playlist_subtitle, m.playlist.ownerName.ifBlank { m.playlist.ownerId })
            Shown(PlaylistItem(id, list.title, subtitle, m.playlist.image ?: list.songs.firstOrNull()?.thumbnail), list.songs.size)
        } + fromDownload
    }

    /** Every list a Spotify page can show (the connection's and a download's), for a page to follow as it fills. */
    val pageLists: StateFlow<List<ShelfPlaylist>> =
        if (downloads == null) shelf.lists
        else kotlinx.coroutines.flow.combine(shelf.lists, downloads.lists) { a, b -> a + b }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, shelf.lists.value + downloads.lists.value)

    /** A shelf playlist as its page shows it, or null when there is none of that id. */
    fun page(id: String): CollectionPage? {
        val list = shelf.get(id) ?: downloads?.get(id) ?: return null
        val shown = _shown.value.firstOrNull { it.item.id == id }?.item
        return CollectionPage(
            id = id, kind = CollectionKind.PLAYLIST, title = list.title, subtitle = shown?.subtitle ?: tr(R.string.spotify),
            description = list.description.takeIf { it.isNotBlank() }, thumbnail = shown?.thumbnail, songs = list.songs,
        )
    }

    private fun log(s: String) = System.err.println("spotify: $s")

    init {
        changed()
        // A download's lists fill as their songs are matched: Library follows.
        // Subscribed at once and every value taken (a change made before the watcher ran isn't lost).
        downloads?.let { d -> scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { d.lists.collect { changed() } } }
    }

    /** The tokens as they are: the file holding them is sealed whole for this Windows user (desktop.services.SealedPrefs). */
    object PlainBox : TokenBox {
        override fun seal(plain: String) = plain
        override fun open(sealed: String) = sealed
    }

    companion object {
        private const val WAIT_MS = 10 * 60_000L
        /** A little under a day, so a job that runs every few hours reads them once a day (the phone's DAILY_MS). */
        const val DAILY_MS = 20 * 3_600_000L
        /** How often the background job comes (the phone's SpotifyWorker: every 3 hours). */
        const val JOB_EVERY_MS = 3 * 3_600_000L
        const val JOB_NAME = "spotify_sync"
        private const val PLACE_AFTER_MS = 3_000L
        /** "Spotify's canvas first" (B31), in the spotify prefs; off by default. */
        const val CANVAS_KEY = "canvas_first"
    }
}
