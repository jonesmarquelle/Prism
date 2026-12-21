package com.prism.music.connect

import com.prism.music.R
import com.prism.music.tr
import android.app.Application
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import com.prism.music.AppContainer
import com.prism.music.data.Notifications
import com.prism.music.asStore
import com.prism.music.playback.toSong
import com.prism.music.sync.control.PhoneSyncPairings
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.control.SyncSetup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Another Prism on this network that's available for handoff. [hosts]: every address it answers on, the likeliest first
 * ([LinkReach.order]); [host] is the first.
 */
data class PrismDevice(
    val name: String, val host: String, val port: Int, val id: String?, val key: String, val paired: Boolean, val tv: Boolean = false,
    val hosts: List<String> = listOf(host),
    /** A computer (Prism for Windows): it takes a sign-in, nothing else (never "Bring your Prism"). */
    val computer: Boolean = false,
    /** Its pairing link asked for sync too (`y=1`): once its sign-in is taken, it's a sync pairing. */
    val sync: Boolean = false,
)

/** A code this device is showing for another to type in, while it pairs. */
data class ShownCode(val code: String, val from: String)

/**
 * Prism Connect's handoff: what's playing moves from one Prism to another on the same Wi-Fi (phone to tablet, one phone
 * to another), queue, place, shuffle and all; or is brought over from the other one. A device that's "available for
 * handoff" (Settings → Prism Connect) listens and advertises itself as `_prismconnect._tcp`; any Prism can find it. The
 * first time two pair with a code shown on the receiving one; after that they recognise each other. Local network
 * only, no server, and its own protocol (Listen Together's is separate).
 */
class Handoff(private val app: Application, private val c: AppContainer) : HandoffLocal {
    private val prefs = app.getSharedPreferences("connect_handoff", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nsd: NsdManager? by lazy { app.getSystemService(NsdManager::class.java) }
    private val peer = HandoffPeer(this)

    private val _devices = MutableStateFlow<List<PrismDevice>>(emptyList())
    val devices: StateFlow<List<PrismDevice>> = _devices.asStateFlow()
    private val _shown = MutableStateFlow<ShownCode?>(null)
    /** The pairing code this device is showing (in the app and as a notification). */
    val shownCode: StateFlow<ShownCode?> = _shown.asStateFlow()
    private val _asking = MutableStateFlow<String?>(null)
    /** The device whose code the listener is being asked for. */
    val askingCodeFor: StateFlow<String?> = _asking.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    /** "Moving to Pixel Tablet…" while a handoff is under way. */
    val busy: StateFlow<String?> = _busy.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()
    private val _unreachable = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Devices (by [PrismDevice.key]) that didn't answer the last time, and why: shown on their rows, tapped to try again. */
    val unreachable: StateFlow<Map<String, String>> = _unreachable.asStateFlow()
    init {
        // 1.8.0: links are encrypted now (version 2); keys from before can't be used for it, so those devices pair again once.
        val old = prefs.all.keys.filter { it.startsWith("s:") }
        if (old.isNotEmpty()) prefs.edit().apply { old.forEach { k -> remove(k); remove("n:" + k.removePrefix("s:")) } }.apply()
    }

    private val _pairings = MutableStateFlow(pairings())
    /** Devices this one is paired with: id → name. */
    val pairedDevices: StateFlow<List<Pair<String, String>>> = _pairings.asStateFlow()

    override val device: String = prefs.getString("me", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("me", it).apply() }

    override val name: String
        get() {
            val label = runCatching { app.applicationInfo.loadLabel(app.packageManager).toString() }.getOrDefault("Prism")
            val who = c.displayName(first = true)
            val base = if (who.isNotBlank()) "$who's ${Build.MODEL}" else Build.MODEL ?: "Prism"
            // Two copies of Prism on one phone (a test copy beside the real one) need telling apart.
            return if (label != "Prism") "$base ($label)" else base
        }

    // ------------------------------------------------------------ Pairings

    private fun pairings(): List<Pair<String, String>> = prefs.all.keys.filter { it.startsWith("k:") }.map { k ->
        val id = k.removePrefix("k:")
        id to (prefs.getString("n:$id", null) ?: tr(R.string.a_prism_device))
    }.sortedBy { it.second.lowercase() }

    override fun secretFor(device: String): String? = prefs.getString("k:$device", null)

    override fun savePairing(device: String, name: String, secret: String) {
        // commit, not apply: the sync mark that may follow reads the key back at once. A pairing (again) under this id
        // starts without a sync mark or a kind: only the setup that asked for sync marks it, and only this pairing's
        // own code-confirmed hello says what the device is ([pairedKind]).
        prefs.edit().putString("k:$device", secret).putString("n:$device", name)
            .remove(PhoneSyncPairings.markKey(device)).remove("t:$device").commit()
        _pairings.value = pairings()
        syncPairings.refresh()
        refreshPaired()
        _pairedWith.tryEmit(name)
    }

    override fun forget(device: String) {
        prefs.edit().remove("k:$device").remove("n:$device").remove(PhoneSyncPairings.markKey(device)).remove("t:$device").commit()
        _pairings.value = pairings()
        syncPairings.refresh()
        refreshPaired()
    }

    /** What [device] was when it paired with a code ("t:<id>"); later hellos that say otherwise are refused. */
    override fun kindOf(device: String): String? = prefs.getString("t:$device", null)

    override fun pairedKind(device: String, kind: String) {
        if (secretFor(device) == null || prefs.getString("t:$device", null) != null) return
        prefs.edit().putString("t:$device", kind).commit()
    }

    // ------------------------------------------------------------ Phone/desktop sync (plan-sync.md, section Q)

    /** Which pairings are sync pairings (a mark beside the pairing in these prefs; no second pairing). */
    val syncPairings: PhoneSyncPairings by lazy { PhoneSyncPairings(prefs.asStore(), forgetPairing = { forget(it) }, account = { syncAccount }) }

    /** This phone's YouTube account (its data sync id) for sync's marks; null signed out or not known yet. */
    val syncAccount: String?
        get() = c.settings.current.let { com.prism.music.sync.control.SyncAccount.key(it.dataSyncId) }

    /** Where this phone stands for sync's account check: signed out, signed in with the id not known yet, or known. */
    override val syncIdentity: com.prism.music.sync.control.SyncIdentity
        get() = c.settings.current.let { com.prism.music.sync.control.SyncAccount.identity(it.isLoggedIn, it.dataSyncId) }

    /**
     * This phone's identity for sync, its data sync id fetched first when signed in without one (sign-in's own fetch
     * can time out). Still [com.prism.music.sync.control.SyncIdentity.Unknown] when the fetch fails: the session then
     * holds (no data). The sync runner calls it before each session's account check (.claude/sync/api.md).
     */
    suspend fun ensureSyncAccount(): com.prism.music.sync.control.SyncIdentity {
        val s = c.settings.current
        if (syncIdentity == com.prism.music.sync.control.SyncIdentity.Unknown) {
            val fetched = kotlinx.coroutines.withTimeoutOrNull(10_000) { runCatching { c.innerTube.sessionInfo(s.cookie) }.getOrNull() }?.second
            if (!fetched.isNullOrBlank() && c.settings.current.cookie == s.cookie) c.settings.saveIdentity(s.authUser, fetched)
        }
        return syncIdentity
    }

    /** After a computer paired for sync: the mark, the playlists offer (once ever), the first sync. */
    /**
     * Section Q's steps after a sync pairing. The playlists offer is put to the mirror at each pairing; the mirror asks
     * it once ever (`playlist_mirror_offered`, set by its answer or the switch), and only signed in, so a pairing made
     * signed out doesn't use it up.
     */
    val syncSetup: SyncSetup by lazy { SyncSetup(syncPairings, { c.sync }, { c.mirrorOffer }, com.prism.music.sync.control.OnceFlag { true }) }

    private fun refreshPaired() {
        _devices.value = _devices.value.map { it.copy(paired = it.id != null && secretFor(it.id) != null) }
    }

    override fun showCode(code: String?, from: String) {
        // A TV's code is on its pairing screen already, not in a notification.
        if (isTv) return
        _shown.value = code?.let { ShownCode(it, from) }
        if (code == null) {
            runCatching { androidx.core.app.NotificationManagerCompat.from(app).cancel(Notifications.CONNECT, NOTIFY_ID) }
        } else {
            Notifications.post(
                app, Notifications.CONNECT, NOTIFY_ID, tr(R.string.pairing_code_2, code.take(3), code.drop(3)),
                tr(R.string.wants_to_play_music_on_this, from, from), "prism://connect",
            ) { it.setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH).setTimeoutAfter(HandoffPeer.PAIR_WAIT_MS.toLong()) }
        }
    }

    /** Puts the shown code away (the other device's wait then simply runs out). */
    fun hideCode() {
        _shown.value = null
        runCatching { androidx.core.app.NotificationManagerCompat.from(app).cancel(Notifications.CONNECT, NOTIFY_ID) }
    }

    // ------------------------------------------------------------ The player

    override fun snapshot(): HandoffSnapshot? = runBlocking(Dispatchers.Main) {
        val p = c.player.player ?: return@runBlocking null
        if (p.mediaItemCount == 0) return@runBlocking null
        val songs = (0 until p.mediaItemCount).mapNotNull { p.getMediaItemAt(it).toSong() }
        if (songs.size != p.mediaItemCount) return@runBlocking null
        // The play order, read off the timeline (it covers every song once, shuffled or not).
        val order = if (!p.shuffleModeEnabled) emptyList() else buildList {
            val tl = p.currentTimeline
            var i = tl.getFirstWindowIndex(true)
            while (i != androidx.media3.common.C.INDEX_UNSET && size < tl.windowCount) {
                add(i); i = tl.getNextWindowIndex(i, androidx.media3.common.Player.REPEAT_MODE_OFF, true)
            }
        }
        HandoffSnapshot(
            songs = songs, index = p.currentMediaItemIndex, positionMs = p.currentPosition, playing = p.playWhenReady,
            shuffle = p.shuffleModeEnabled, order = order, repeat = p.repeatMode, title = c.queue.source.value.title,
        )
    }

    /**
     * Android (15 and later) won't let an app in the background start playing: its request for the speaker is ignored.
     * So music only moves here while Prism is open here, or already playing (it has the speaker then); otherwise the
     * other device is told so and keeps playing, rather than going quiet with nothing playing here either.
     */
    override fun takeOver(s: HandoffSnapshot, from: String): String? {
        val canPlay = runBlocking(Dispatchers.Main) { onScreen() || c.player.isPlaying.value }
        if (s.playing && !canPlay) {
            Log.i(TAG, "turned down a move from $from: not on screen or playing here")
            return tr(R.string.open_prism_on_first_android_only, name)
        }
        runBlocking(Dispatchers.Main) {
            c.player.takeOver(s.songs, s.index, s.positionMs, s.playing, s.order.takeIf { s.shuffle }, s.repeat, s.title.ifBlank { tr(R.string.from, from) })
        }
        if (s.playing) {
            // Started for real (the speaker can still be refused): only then does the other device stop.
            val started = runBlocking { withTimeoutOrNull(START_WAIT_MS) { while (!c.player.isPlaying.value) delay(100); true } } == true
            if (!started) return tr(R.string.couldn_t_start_playing_open_prism, name)
        }
        _events.tryEmit(tr(R.string.playing_here_from, from))
        return null
    }

    private fun onScreen(): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    override fun stepAside() {
        runBlocking(Dispatchers.Main) {
            val p = c.player.player ?: return@runBlocking
            if (!p.playWhenReady) return@runBlocking
            // Faded out rather than cut (unless casting, where the phone's own player is silent anyway).
            if (!c.cast.casting) {
                val start = p.volume
                for (step in 1..12) { p.volume = start * (1f - step / 12f); delay(70) }
                p.pause()
                p.volume = start
            } else p.pause()
        }
    }

    // ------------------------------------------------------------ A TV's side (1.8.0)

    override val isTv: Boolean by lazy { com.prism.music.ui.tv.TvDevice.isTv(app) }

    private val tvPairing = PairingCode()
    /** The code the TV's pairing screen shows, while it's open; a TV takes pairings only then. */
    val tvCode: StateFlow<String?> = tvPairing.value
    private val _pairedWith = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** A device that just paired with this one (its name): the TV's pairing screen moves on. */
    val pairedWith = _pairedWith.asSharedFlow()
    private val _signedIn = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** The account a phone just signed this TV in with. */
    val signedIn = _signedIn.asSharedFlow()

    /** The TV's pairing screen opens: a fresh code, shown on it. */
    fun openPairing(): String = tvPairing.open()
    fun closePairing() = tvPairing.close()

    override fun takesPairing(): Boolean = !isTv || tvPairing.value.value != null

    /** A TV: a new code after every try (shown on its screen and in the QR code), none once a phone has paired. */
    override fun pairingEnded(code: String, matched: Boolean): Boolean = if (isTv) tvPairing.ended(code, matched) else matched

    /**
     * The link a TV's pairing screen puts in its QR code: this TV's address and port, its name and the code shown, and
     * whether the phone should then offer its sign-in ([signIn]). A phone's camera opens it in Prism ([pairFromLink]).
     */
    fun pairingLink(code: String, signIn: Boolean): String? {
        val host = Lan.ownAddress() ?: return null
        val port = server?.localPort ?: return null
        return android.net.Uri.Builder().scheme("prism").authority("pair")
            .appendQueryParameter("h", host).appendQueryParameter("p", port.toString())
            .appendQueryParameter("n", name).appendQueryParameter("c", code)
            .apply { if (signIn) appendQueryParameter("s", "1") }
            .build().toString()
    }

    private val _signInAsk = MutableStateFlow<PrismDevice?>(null)
    /** A TV this phone just paired with asked for its sign-in: the phone asks the listener first ([HandoffDialogs]). */
    val signInAsk: StateFlow<PrismDevice?> = _signInAsk.asStateFlow()
    fun askSignIn(d: PrismDevice?) { _signInAsk.value = d }

    /** A pairing link opened on this phone, waiting for the listener's yes ([HandoffDialogs]). */
    data class LinkPair(
        val name: String, val address: java.net.InetAddress, val port: Int, val code: String, val signIn: Boolean,
        /** A computer's Settings → Sync QR (`y=1`): the pairing is for sync (section Q). */
        val sync: Boolean = false,
        /** The port the computer's sync listens on (`sp`), when its QR says; else sync's usual port. */
        val syncPort: Int? = null,
    ) {
        val shownAddress: String get() = address.hostAddress ?: "?"
    }

    private val _linkPair = MutableStateFlow<LinkPair?>(null)
    val linkPair: StateFlow<LinkPair?> = _linkPair.asStateFlow()

    /**
     * A TV's QR code, scanned on this phone: once the listener says yes to the TV's name and address ([answerLinkPair]),
     * pairs with it (the code comes with the link), then offers the sign-in if it's a TV. Any page or app can open such
     * a link, so nothing happens without that yes, and only to an address on this network (not this phone itself).
     */
    fun pairFromLink(link: android.net.Uri) {
        val host = link.getQueryParameter("h") ?: return
        val port = link.getQueryParameter("p")?.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return
        val code = link.getQueryParameter("c")?.filter { it.isDigit() }?.takeIf { it.length == 6 } ?: return
        val name = link.getQueryParameter("n")?.trim()?.take(60)?.ifBlank { null }
        val signIn = link.getQueryParameter("s") == "1"
        val sync = link.getQueryParameter("y") == "1"
        val syncPort = link.getQueryParameter("sp")?.toIntOrNull()?.takeIf { it in 1_024..65_535 }
        scope.launch {
            // Looked up once, here, and connected to as found (a name can't point elsewhere in between).
            val address = localAddress(host) ?: return@launch
            _linkPair.value = LinkPair(name ?: address.hostAddress ?: host, address, port, code, signIn, sync, syncPort)
        }
    }

    /** One try at a connection to [at]; throws when it didn't come about (nothing left open). */
    private fun socketTo(at: InetSocketAddress, withinMs: Int): Socket {
        val s = Socket()
        try { s.connect(at, withinMs); s.tcpNoDelay = true; return s } catch (t: Throwable) { runCatching { s.close() }; throw t }
    }

    /** [host] looked up once, if it's on this network and not this phone itself. */
    private fun localAddress(host: String): java.net.InetAddress? {
        val address = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return null
        if (address.isLoopbackAddress || address.isAnyLocalAddress || !Lan.isLocal(address)) return null
        return address
    }

    /**
     * Settings → Sync's "Type the code instead" (the camera can't read the computer's screen): the address and code its
     * Settings → Sync shows. Pairs as its QR would ([LinkPair.sync]); the listener typed it, so no second question. Null
     * when it started; otherwise what's wrong with what was typed.
     */
    fun pairForSync(typedAddress: String, code: String): String? {
        val digits = code.filter { it.isDigit() }
        if (digits.length != 6) return tr(R.string.device_sync_six_digits)
        val (host, port) = com.prism.music.sync.control.SyncTyping.hostAndPort(typedAddress) ?: return tr(R.string.device_sync_type_address)
        scope.launch {
            val address = localAddress(host) ?: run { _events.tryEmit(tr(R.string.couldn_t_reach_is_prism_open, host)); return@launch }
            pairWith(LinkPair(address.hostAddress ?: host, address, port, digits, signIn = false, sync = true))
        }
        return null
    }

    /** Computers paired from a sync QR whose sign-in is still to come: where the pairing reached them, and `sp`. */
    private val seeds = HashMap<String, Pair<java.net.InetAddress, Int?>>()

    /**
     * A sync pairing with the computer [device] is confirmed: [at] (where its pairing connection reached it, the code
     * proven) is its first address for sync, on [port] (its QR's `sp`) or sync's usual port. Never on a TV.
     */
    private fun seedSync(device: String, at: java.net.InetAddress, port: Int?) {
        if (isTv) return
        runCatching { c.syncLink.rememberPaired(device, at, port ?: com.prism.music.sync.link.SyncIds.PORT) }
    }

    /** The listener's answer to [linkPair]. */
    fun answerLinkPair(yes: Boolean) {
        val ask = _linkPair.value ?: return
        _linkPair.value = null
        if (!yes) return
        // One at a time: a second yes while the first still tries would show a failure over a pairing that worked.
        if (!pairingLink.compareAndSet(false, true)) { _events.tryEmit(tr(R.string.connecting_to, ask.name)); return }
        scope.launch {
            // On a slow network the tries take a while ([LinkReach.JUST_SEEN_TRIES]), and the question is gone: say so.
            val saying = launch { delay(SAY_CONNECTING_MS); _events.tryEmit(tr(R.string.connecting_to, ask.name)) }
            try { pairWith(ask) { saying.cancel() } } finally { saying.cancel(); pairingLink.set(false) }
        }
    }

    private val pairingLink = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Pairs with [ask]; [connected] once its connection is there, or isn't coming. */
    private suspend fun pairWith(ask: LinkPair, connected: () -> Unit = {}) {
        // Sync's account check needs this phone's data sync id: fetched first when a sign-in came without it.
        if (ask.sync) ensureSyncAccount()
        run {
            val socket = runCatching { LinkReach.open { socketTo(InetSocketAddress(ask.address, ask.port), 5_000) } }.getOrNull()
            connected()
            // A sync link always pairs afresh with its code (never only proves an older key), so both sides know it's new.
            val expect = HandoffExpect(repair = ask.sync)
            // Sync without a sign-in (y=1 alone, or typed; or s=1&y=1 with no sign-in here to give): the computer marks
            // its side first, inside the session, and this phone marks only on its word, so the two never disagree.
            val syncNow = PhoneSyncPairings.syncPairNow(ask.sync, ask.signIn, c.settings.current.isLoggedIn)
            val request = if (syncNow) HandoffRequest.SyncPair else HandoffRequest.Pair
            val r = socket?.let { s -> HLink(s).use { link -> runCatching { peer.request(link, request, expect) { ask.code } }.getOrNull() } }
            when (r) {
                is HandoffResult.Done -> {
                    val them = r.peer ?: return
                    _events.tryEmit(tr(R.string.tv_paired_with, them.name))
                    // Settings → Sync's QR on a signed-in computer (y=1 alone, or typed): a sync pairing now, once the
                    // computer marked its side (it refuses another YouTube account, or when it's signed out); its first
                    // sync starts. With s=1 too, the sign-in comes first and the sync pairing after it ([sendSignIn]).
                    if (them.synced && PhoneSyncPairings.afterLinkPair(them.computer, syncNow)) {
                        // The computer's first address for sync: where this pairing reached it, its code proven.
                        seedSync(them.device, ask.address, ask.syncPort)
                        syncSetup.paired(SyncPeer(them.device, them.name))
                    } else if (ask.sync && them.computer) {
                        // Paired for the sign-in first (s=1&y=1): kept for when the sign-in makes it a sync pairing.
                        synchronized(seeds) { seeds[them.device] = ask.address to ask.syncPort }
                    }
                    // The sign-in is offered to the device that just proved itself, and only if it says it's a TV (and
                    // there's a sign-in here to give); then, as without one, bringing the listener's Prism there.
                    val next = afterPair(them, ask.signIn, c.settings.current.isLoggedIn)
                    if (next != AfterPair.NOTHING && !syncNow) {
                        val d = PrismDevice(them.name, ask.shownAddress, ask.port, them.device, "link:${them.device}", true, tv = them.tv, computer = them.computer, sync = ask.sync)
                        if (next == AfterPair.SIGN_IN) _signInAsk.value = d else _bringAsk.value = d
                    }
                }
                is HandoffResult.Failed -> _events.tryEmit(r.reason)
                else -> _events.tryEmit(tr(R.string.couldn_t_reach_is_prism_open, ask.name))
            }
        }
    }

    /**
     * This phone's YouTube Music sign-in, sent to [d] (after the listener said yes); what to tell them. Only to the
     * device [d] names, paired already and a TV ([HandoffPeer.request]).
     */
    suspend fun sendSignIn(d: PrismDevice): String {
        if (d.id == null) return tr(R.string.tv_sign_in_pair_first, d.name)
        val values = c.settings.forBackup(settings = false, accounts = true).filterKeys { it in SIGN_IN_KEYS }
        val account = c.settings.current.let { it.accountEmail.ifBlank { it.accountName } }
        return when (val r = ask(d, HandoffRequest.SignIn(values, account, sync = d.sync && d.computer))) {
            is HandoffResult.Done -> {
                // Signed in: the same flow then asks about the listening, likes and Prism playlists.
                if (d.tv) _bringAsk.value = d
                // A computer signed in from this phone syncs with it from now on (section Q, D1).
                if (PhoneSyncPairings.afterSignIn(d.computer, d.sync)) {
                    synchronized(seeds) { seeds.remove(d.id) }?.let { (at, port) -> seedSync(d.id, at, port) }
                    syncSetup.paired(SyncPeer(d.id, d.name))
                }
                tr(R.string.tv_signed_in_on, d.name)
            }
            is HandoffResult.Failed -> r.reason
            else -> tr(R.string.couldn_t_reach_is_prism_open, d.name)
        }
    }

    private fun lookCode(): String =
        c.looks.code(com.prism.music.data.looks.Look("sent", name, c.settings.lookValues.value, c.looks.currentIcons(), null, System.currentTimeMillis()))

    // ------------------------------------------------------------ Bring your Prism (1.8.0), the phone's side

    private val _bringAsk = MutableStateFlow<PrismDevice?>(null)
    /** A TV to offer "Bring your Prism" to (after pairing with it, or signing it in): asked first ([HandoffDialogs]). */
    val bringAsk: StateFlow<PrismDevice?> = _bringAsk.asStateFlow()
    fun askBring(d: PrismDevice?) { _bringAsk.value = d }

    /** A bring under way, or just over ([done], or [failed] with why), from this phone to [device]. */
    data class Bringing(val device: PrismDevice, val sent: Long = 0, val total: Long = 0, val done: Boolean = false, val failed: String? = null) {
        val running: Boolean get() = !done && failed == null
        val fraction: Float get() = if (total > 0) (sent.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    private val _bringing = MutableStateFlow<Bringing?>(null)
    val bringing: StateFlow<Bringing?> = _bringing.asStateFlow()
    fun dismissBringing() { if (_bringing.value?.running != true) _bringing.value = null }

    /**
     * Brings this phone's Prism to [d] (the listener said yes): listening history and likes, Prism playlists, folders and
     * saved albums, starred artists, song versions, lyric timings, best parts and exclusions ([com.prism.music.data.Backup.bringBundle]),
     * and the look with [withLook]. Only to the TV [d] names, paired already ([HandoffPeer.request]). Progress in [bringing].
     */
    fun bringTo(d: PrismDevice, withLook: Boolean) {
        if (_bringing.value?.running == true) return
        _bringing.value = Bringing(d)
        scope.launch {
            val out = java.io.File(app.cacheDir, "bring-out-${UUID.randomUUID()}.zip")
            var size = 0L
            val result = try {
                if (d.id == null || !d.tv) HandoffResult.Failed(tr(R.string.bring_pair_first, d.name))
                else {
                    c.backup.bringBundle(out, if (withLook) lookCode() else null)
                    size = out.length()
                    if (size > BringTransfer.MAX_BYTES) HandoffResult.Failed(tr(R.string.bring_too_big))
                    else ask(d, HandoffRequest.Bring(BringSource.of(out)) { sent, total -> _bringing.value = Bringing(d, sent, total) })
                }
            } catch (e: Exception) {
                Log.w(TAG, "bringing to ${d.name} failed", e)
                HandoffResult.Failed(tr(R.string.bring_failed))
            } finally {
                out.delete()
            }
            _bringing.value = when (result) {
                is HandoffResult.Done -> Bringing(d, size, size, done = true)
                is HandoffResult.Failed -> Bringing(d, failed = result.reason)
                else -> Bringing(d, failed = tr(R.string.bring_failed))
            }
        }
    }

    // ------------------------------------------------------------ Bring your Prism, the TV's side

    /** A phone's Prism coming in ([from]: its name), or just in ([done]) or not ([failed]: nothing here changed). */
    data class BringingIn(val from: String, val got: Long = 0, val total: Long = 0, val done: Boolean = false, val failed: Boolean = false) {
        val fraction: Float get() = if (total > 0) (got.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    private val _bringIn = MutableStateFlow<BringingIn?>(null)
    val bringIn: StateFlow<BringingIn?> = _bringIn.asStateFlow()
    private val _broughtAt = MutableStateFlow(0L)
    /** When a phone's Prism was last merged in here (0: never, this run): Home's own rows are made again from it. */
    val broughtAt: StateFlow<Long> = _broughtAt.asStateFlow()

    override fun bringStarting(from: String, size: Long): String? = synchronized(_bringIn) {
        if (!isTv) return tr(R.string.tv_not_a_tv, name)
        val now = _bringIn.value
        if (now != null && !now.done && !now.failed) return tr(R.string.bring_busy, now.from)
        _bringIn.value = BringingIn(from, 0, size)
        null
    }

    override fun bringProgress(from: String, got: Long, total: Long) { _bringIn.value = BringingIn(from, got, total) }

    override fun bringScratch(): java.io.File = java.io.File(app.cacheDir, "bring-in-${UUID.randomUUID()}.zip")

    override fun bringArrived(file: java.io.File, from: String): String? {
        if (!isTv) return tr(R.string.tv_not_a_tv, name)
        val merged = runCatching { runBlocking(Dispatchers.IO) { c.backup.mergeBrought(file) } }
            .onFailure { Log.w(TAG, "bringing in from $from failed", it) }.getOrNull() ?: return tr(R.string.bring_failed)
        Log.i(TAG, "brought in from $from: $merged")
        // Prism's own rows are made from it now: Made for you's mixes again, the rest as Home asks.
        c.scope.launch(Dispatchers.IO) { runCatching { c.forYou.refresh(force = true) } }
        _broughtAt.value = System.currentTimeMillis()
        return null
    }

    override fun bringEnded(from: String, ok: Boolean) {
        val now = _bringIn.value
        val ended = BringingIn(from, now?.got ?: 0, now?.total ?: 0, done = ok, failed = !ok)
        _bringIn.value = ended
        scope.launch { delay(if (ok) 6_000 else 12_000); _bringIn.compareAndSet(ended, null) }
    }

    /** The look this phone has now, sent to [d] as a Look code; what to tell the listener. */
    suspend fun sendLook(d: PrismDevice): String {
        return when (val r = ask(d, HandoffRequest.Look(lookCode()))) {
            is HandoffResult.Done -> tr(R.string.tv_look_sent, d.name)
            is HandoffResult.Failed -> r.reason
            else -> tr(R.string.couldn_t_reach_is_prism_open, d.name)
        }
    }

    override fun pairingCode(from: String): String? = if (isTv) tvPairing.value.value else HandoffKeys.newCode().also { showCode(it, from) }

    override fun remote(key: RemoteKey, value: Long): String? {
        runBlocking(Dispatchers.Main) {
            val p = c.player
            when (key) {
                RemoteKey.TOGGLE -> p.togglePlay()
                RemoteKey.PLAY -> p.setPlaying(true)
                RemoteKey.PAUSE -> p.setPlaying(false)
                RemoteKey.NEXT -> p.next()
                RemoteKey.PREVIOUS -> p.previous()
                RemoteKey.SEEK_TO -> p.seekTo(value.coerceAtLeast(0))
                RemoteKey.SEEK_BY -> p.seekBy(value)
                RemoteKey.VOLUME_UP, RemoteKey.VOLUME_DOWN -> app.getSystemService(android.media.AudioManager::class.java)?.adjustStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    if (key == RemoteKey.VOLUME_UP) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
                    android.media.AudioManager.FLAG_SHOW_UI,
                )
            }
        }
        return null
    }

    override fun nowPlaying(): RemoteNow? = runBlocking(Dispatchers.Main) {
        val song = c.player.currentSong.value ?: return@runBlocking null
        val audio = app.getSystemService(android.media.AudioManager::class.java)
        val volume = audio?.let { a ->
            val max = a.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            a.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 100 / max
        } ?: 0
        RemoteNow(song.title, song.artistText, song.thumbnail, c.player.isPlaying.value, c.player.position, c.player.duration, volume)
    }

    override fun addSongs(songs: List<com.prism.music.data.model.Song>, next: Boolean, from: String): String? {
        runBlocking(Dispatchers.Main) {
            val source = com.prism.music.playback.QueueSource(com.prism.music.playback.QueueKind.OTHER, tr(R.string.from, from))
            when {
                c.player.queue.value.isEmpty() -> c.player.playQueue(songs, 0, source)
                next -> c.player.playNext(songs, source)
                else -> c.player.addToQueue(songs, source)
            }
        }
        return null
    }

    /** A phone's sign-in: only a TV takes one (and only the sign-in's own settings; Discord and Last.fm never come). */
    override fun signIn(values: Map<String, String>, account: String, from: String): String? {
        if (!isTv) return tr(R.string.tv_not_a_tv, name)
        val signIn = values.filterKeys { it in SIGN_IN_KEYS }
        if (signIn["cookie"].isNullOrBlank()) return tr(R.string.tv_not_a_tv, name)
        // Another account was signed in here: its library, offline copies and Home go first, as on signing out.
        if (c.settings.current.isLoggedIn) c.library.forgetAccount()
        runBlocking {
            c.settings.fromBackup(signIn, settings = false, accounts = true)
            c.settings.setOnboarded(true)
        }
        c.library.syncInBackground()
        _signedIn.tryEmit(account)
        return null
    }

    /** A Look sent from a phone: a TV uses it (on a phone, Looks are shared as codes and files instead). */
    override fun useLook(code: String, from: String): String? {
        if (!isTv) return tr(R.string.tv_not_a_tv, name)
        val look = c.looks.decode(code) ?: return tr(R.string.that_look_code_couldn_t_be)
        runBlocking { c.looks.apply(look) }
        return null
    }

    // ------------------------------------------------------------ Being available

    @Volatile private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null

    fun setAvailable(on: Boolean) { if (on) startServer() else stopServer() }

    /** The port this device listens on while available (null: not listening). */
    val port: Int? get() = server?.localPort

    /** Connections being served, on threads of their own ([LinkGate]). */
    private val links = LinkGate(MAX_LINKS, MAX_LINKS_PER_ADDRESS) { s ->
        HLink(s.apply { tcpNoDelay = true }).use { link -> runCatching { peer.serve(link) }.onFailure { Log.w(TAG, "handoff from ${link.remote} failed", it) } }
    }

    @Synchronized
    private fun startServer() {
        if (server != null) return
        val ss = runCatching { ServerSocket(PORT) }.getOrNull() ?: runCatching { ServerSocket(0) }.getOrNull() ?: return
        server = ss
        kotlin.concurrent.thread(name = "handoff-accept", isDaemon = true) {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                // A home network's addresses are private ones, or any on this device's own network (some routers hand
                // out others, 1.8.1).
                if (!Lan.isLocal(s.inetAddress) && !Lan.sameNetwork(s.inetAddress, Lan.ownNetworks())) { runCatching { s.close() }; continue }
                links.take(s)
            }
        }
        register(ss.localPort)
        Log.i(TAG, "available for handoff on ${ss.localPort} as $name")
    }

    @Synchronized
    private fun stopServer() {
        registration?.let { l -> runCatching { nsd?.unregisterService(l) } }
        registration = null
        runCatching { server?.close() }
        server = null
    }

    private fun register(port: Int) {
        val manager = nsd ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "$NAME_PREFIX${name.take(40)}"
            serviceType = SERVICE
            setPort(port)
            setAttribute("id", device)
            setAttribute("v", VERSION.toString())
            if (isTv) setAttribute("tv", "1")
            // Its IPv4 addresses, said outright (1.8.1): a phone on Android 13 or older is told one address by its lookup,
            // often an IPv6 link-local one it can't connect to.
            Lan.ownAddresses().take(3).joinToString(",").takeIf { it.isNotEmpty() }?.let { setAttribute("a", it) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w(TAG, "advertising failed: $error") }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        registration = listener
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { registration = null }
    }

    // ------------------------------------------------------------ Finding others

    private var discovery: NsdManager.DiscoveryListener? = null
    private var lookers = 0
    private val resolveLock = Mutex()

    fun startDiscovery() {
        lookers++
        val manager = nsd ?: return
        if (discovery != null) return
        _devices.value = testPeers()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { if (info.serviceType.contains(SERVICE_LABEL)) resolve(info) }
            override fun onServiceLost(info: NsdServiceInfo) { _devices.value = _devices.value.filterNot { it.key == info.serviceName } }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { discovery = null }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        discovery = listener
        runCatching { manager.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { discovery = null }
    }

    /**
     * Debug builds only: Prisms by address, one "host:port|name|tv" per line in …/files/connect_peers.txt, for the
     * two-emulator tests (emulators can't find each other on a network; adb forwards a port between them).
     */
    private fun testPeers(): List<PrismDevice> {
        if (!com.prism.music.BuildConfig.DEBUG) return emptyList()
        val f = app.getExternalFilesDir(null)?.let { java.io.File(it, "connect_peers.txt") }?.takeIf { it.isFile } ?: return emptyList()
        return f.readLines().mapNotNull { line ->
            val parts = line.trim().split("|")
            val host = parts[0].substringBeforeLast(':').takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val port = parts[0].substringAfterLast(':').toIntOrNull() ?: return@mapNotNull null
            val name = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: host
            PrismDevice(name, host, port, null, "test:$host:$port", false, tv = parts.getOrNull(2) == "tv")
        }
    }

    fun stopDiscovery() {
        lookers = (lookers - 1).coerceAtLeast(0)
        if (lookers > 0) return
        discovery?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        discovery = null
    }

    private fun resolve(info: NsdServiceInfo) {
        scope.launch {
            val d = lookUp(info) ?: return@launch
            _devices.value = (_devices.value.filterNot { it.key == d.key } + d).sortedBy { it.name.lowercase() }
        }
    }

    /** The Prism advertised as [info], looked up afresh (its addresses and port); null if it didn't answer, or is this one. */
    private suspend fun lookUp(info: NsdServiceInfo): PrismDevice? {
        val manager = nsd ?: return null
        return resolveLock.withLock {
            val r = withTimeoutOrNull(6_000) {
                suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                    runCatching {
                        @Suppress("DEPRECATION")
                        manager.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(i: NsdServiceInfo, error: Int) { if (cont.isActive) cont.resume(null) }
                            override fun onServiceResolved(i: NsdServiceInfo) { if (cont.isActive) cont.resume(i) }
                        })
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            } ?: return@withLock null
            val id = r.attributes["id"]?.toString(Charsets.UTF_8)
            // Itself (this very app, advertising while it looks).
            if (id == device) return@withLock null
            @Suppress("DEPRECATION")
            val all = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses else listOfNotNull(r.host)
            val said = r.attributes["a"]?.toString(Charsets.UTF_8)?.split(',').orEmpty()
            val hosts = LinkReach.order(all, said, Lan.ownNetworks(), ::scopedToWifi).takeIf { it.isNotEmpty() } ?: return@withLock null
            val tv = r.attributes["tv"]?.toString(Charsets.UTF_8) == "1"
            val d = PrismDevice(r.serviceName.removePrefix(NAME_PREFIX), hosts.first(), r.port, id, r.serviceName, id != null && secretFor(id) != null, tv, hosts)
            if (tv) prefs.edit().apply { hosts.forEach { putString("tvhost:$it", d.name) } }.apply()
            Log.i(TAG, "found ${d.name} on ${hosts.joinToString()} port ${d.port}")
            d
        }
    }

    /** An IPv6 link-local address, given this device's Wi-Fi as its scope (it can't be connected to without one). */
    private fun scopedToWifi(a: java.net.Inet6Address): java.net.InetAddress = runCatching {
        val wifi = java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && it.inetAddresses.toList().any { x -> x is java.net.Inet6Address && x.isLinkLocalAddress } }
            .minByOrNull { i -> listOf("wlan", "swlan", "eth").indexOfFirst { i.name.startsWith(it) }.let { if (it < 0) 9 else it } }
        java.net.Inet6Address.getByAddress(null, a.address, wifi)
    }.getOrDefault(a)

    // ------------------------------------------------------------ Moving

    private var code: CompletableDeferred<String?>? = null

    /** The code the listener typed for [askingCodeFor] (null: cancelled). */
    fun submitCode(value: String?) {
        code?.complete(value?.filter { it.isDigit() }?.takeIf { it.length == 6 })
    }

    /**
     * The Prism TV last seen at [host] (its name), or null: a TV's own Cast or DLNA player on that address is the same
     * TV, where Prism plays better (1.8.0). Kept from when its Prism was found on this Wi-Fi.
     */
    fun prismTvAt(host: String?): String? = host?.let { prefs.getString("tvhost:$it", null) }

    /** What's playing here goes to [d]. */
    fun moveTo(d: PrismDevice) = run(d, HandoffCommand.MOVE, tr(R.string.moving_to, d.name))

    /** What's playing on [d] comes here. */
    fun bringFrom(d: PrismDevice) = run(d, HandoffCommand.PULL, tr(R.string.bringing_it_over_from, d.name))

    private fun run(d: PrismDevice, command: HandoffCommand, label: String) {
        if (_busy.value != null) return
        _busy.value = label
        scope.launch {
            try {
                val request = if (command == HandoffCommand.MOVE) HandoffRequest.Move else HandoffRequest.Pull
                var result = attempt(d, request)
                // Its key was refused (forgotten over there): pair again, once.
                if (result == HandoffResult.Unpaired) result = attempt(d, request, repair = true)
                when (result) {
                    is HandoffResult.Done -> _events.tryEmit(
                        (if (command == HandoffCommand.MOVE) tr(R.string.playing_on, d.name) else tr(R.string.playing_here)) + (result.note?.let { " · $it" } ?: "")
                    )
                    is HandoffResult.Failed -> _events.tryEmit(result.reason)
                    HandoffResult.Unpaired -> _events.tryEmit(tr(R.string.didn_t_accept_the_pairing_try, d.name))
                    HandoffResult.Cancelled, is HandoffResult.Playing -> Unit
                }
            } finally {
                _busy.value = null
                _asking.value = null
            }
        }
    }

    /**
     * [request] of [d] (a TV's remote button, what it's playing, a sign-in, a Look), pairing first if they aren't yet
     * (the code is asked for as for a move); its answer. Off the main thread.
     */
    suspend fun ask(d: PrismDevice, request: HandoffRequest): HandoffResult = withContext(Dispatchers.IO) {
        val r = attempt(d, request)
        if (r == HandoffResult.Unpaired) attempt(d, request, repair = true) else r
    }

    /** [repair]: pair again though a key is kept (it was refused); the kept key is replaced only once that works. */
    private fun attempt(d: PrismDevice, request: HandoffRequest, repair: Boolean = false): HandoffResult {
        val (link, why) = connect(d)
        return link?.use { attempt(d, it, request, repair) } ?: HandoffResult.Failed(why ?: tr(R.string.couldn_t_reach_is_prism_open, d.name))
    }

    /**
     * A connection to [d], or why not: each of its addresses in turn ([LinkReach]), then, if none answered, each of the
     * ones a fresh lookup gives (it may have moved to another address, or another port, since it was found). Blocking.
     */
    private fun connect(d: PrismDevice): Pair<HLink?, String?> {
        val failures = ArrayList<LinkReach.Failure>()
        val tried = HashSet<String>()
        fun tryAll(hosts: List<String>, port: Int): HLink? {
            for (h in hosts) {
                if (!tried.add("$h:$port")) continue
                try {
                    // ("link:": paired from its QR code a moment ago, so it's there: worth more than one try.)
                    val tries = if (d.key.startsWith("link:")) LinkReach.JUST_SEEN_TRIES else 1
                    return HLink(LinkReach.open(tries) { socketTo(InetSocketAddress(h, port), LinkReach.CONNECT_MS) })
                } catch (t: Throwable) {
                    failures += LinkReach.failure(t)
                    Log.i(TAG, "${d.name} didn't answer on $h:$port: $t")
                }
            }
            return null
        }
        val link = tryAll(d.hosts, d.port) ?: run {
            val info = NsdServiceInfo().apply { serviceName = d.key; serviceType = SERVICE }
            val fresh = if (d.key.startsWith("test:") || d.key.startsWith("link:")) null else runBlocking { lookUp(info) }
            fresh?.let { f ->
                _devices.value = _devices.value.map { if (it.key == f.key) f else it }
                tryAll(f.hosts, f.port)
            }
        }
        if (link != null) { _unreachable.value = _unreachable.value - d.key; return link to null }
        val why = LinkReach.why(d.name, failures)
        _unreachable.value = _unreachable.value + (d.key to why)
        return null to why
    }

    private fun attempt(d: PrismDevice, link: HLink, request: HandoffRequest, repair: Boolean): HandoffResult = runCatching {
        peer.request(link, request, HandoffExpect(device = d.id, repair = repair)) { them ->
            val wait = CompletableDeferred<String?>()
            code = wait
            _asking.value = them
            try { runBlocking { withTimeoutOrNull(HandoffPeer.PAIR_WAIT_MS.toLong() - 5_000) { wait.await() } } } finally { _asking.value = null; code = null }
        }
    }.getOrElse { HandoffResult.Failed(tr(R.string.lost_the_connection_to, d.name)) }

    /**
     * A Prism TV playing along with this phone ([Cast.connectTv], 1.8.0), from [first] on, pairing first if they aren't
     * yet: the connection, kept open for it, or why not (null and null: the listener cancelled the code). Off the main
     * thread.
     */
    fun openFollow(d: PrismDevice, first: FollowState): Pair<HLink?, String?> {
        for (repair in listOf(false, true)) {
            val (link, why) = connect(d)
            if (link == null) return null to (why ?: tr(R.string.couldn_t_reach_is_prism_open, d.name))
            when (val r = attempt(d, link, HandoffRequest.Follow(first), repair)) {
                is HandoffResult.Done -> return link to null
                // Its key was refused (forgotten over there): pair again, once.
                HandoffResult.Unpaired -> link.close()
                is HandoffResult.Failed -> { link.close(); return null to r.reason }
                else -> { link.close(); return null to null }
            }
        }
        return null to tr(R.string.didn_t_accept_the_pairing_try, d.name)
    }

    // ------------------------------------------------------------ A TV playing along with a phone (1.8.0)

    override fun followStart(from: String): String? = if (!isTv) tr(R.string.tv_not_a_tv, name) else null

    override fun follow(link: HLink, first: FollowState, from: String) = TvFollower(c, link, from).run(first)

    /** What a link pairing leads to for the device that just proved itself. */
    enum class AfterPair { SIGN_IN, BRING, NOTHING }

    companion object {
        /** Connecting to a scanned QR's device is usually over well before this; when it isn't, the phone says it's trying. */
        private const val SAY_CONNECTING_MS = 1_500L

        /**
         * A TV or a computer is offered the sign-in (when the link asked for it and there's one here to give); a TV is
         * otherwise offered "Bring your Prism". A computer never is.
         */
        internal fun afterPair(them: LinkPeer, signInAsked: Boolean, loggedIn: Boolean): AfterPair = when {
            !them.tv && !them.computer -> AfterPair.NOTHING
            signInAsked && loggedIn -> AfterPair.SIGN_IN
            them.tv -> AfterPair.BRING
            else -> AfterPair.NOTHING
        }
        private const val TAG = "PrismHandoff"
        /** 2 (1.8.0): X25519 + AES-GCM; a version 1 Prism is told both need the latest. */
        const val VERSION = 2
        const val PORT = 47321
        private const val SERVICE_LABEL = "_prismconnect"
        private const val SERVICE = "$SERVICE_LABEL._tcp"
        private const val NAME_PREFIX = "Prism · "
        private const val NOTIFY_ID = 4701
        /** The sign-in's own settings (as the backup's "Accounts" part): all a phone sends a TV. */
        val SIGN_IN_KEYS = setOf("cookie", "visitor_data", "data_sync_id", "auth_user", "account_name", "account_email", "account_avatar")
        /** How long a song gets to start here (it may still be loading) before the move counts as failed. */
        private const val START_WAIT_MS = 12_000L
        /** Connections served at once (a move, a remote's buttons, a pairing), and from one address. */
        private const val MAX_LINKS = 6
        private const val MAX_LINKS_PER_ADDRESS = 3
    }
}
