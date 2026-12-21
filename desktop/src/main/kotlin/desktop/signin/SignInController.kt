package desktop.signin

import com.prism.music.sync.control.PendingSyncControl
import com.prism.music.sync.control.SyncAccount
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncPairings
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.link.SyncIds
import desktop.signin.connect.ConnectNote
import desktop.signin.connect.ConnectReceiver
import desktop.signin.connect.DesktopLan
import desktop.signin.connect.PairingStore
import desktop.signin.connect.PendingSwitch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.InetAddress

/** The phone panel's state: the pairing link (for the QR), its code, or why there is none. */
data class PhoneLink(val link: String?, val code: String?, val problem: String?)

/**
 * What the sign-in page works with: the [store] (the sign-in itself), the phone link ([receiver], listening only
 * while the page shows it: [openPhone] / [closePhone]), the paired phones ([phones], [forget]) and the backup file.
 * After a fresh sign-in, [fillIn] (the phone's own follow-up, InnerTube.sessionInfo and YouTubeMusic.accountInfo)
 * runs in the background. [close] at exit.
 */
class SignInController(
    val store: SignInStore,
    /** This computer's Connect pairings, shared with desktop.connect (moves, a TV's remote): one store, one id. */
    val pairings: PairingStore,
    private val fillIn: suspend (SignInStore) -> Unit = {},
    /**
     * Where to listen: null (the app) is this computer's address on the home network ([address]), so nothing on
     * another network (a VPN, WSL, Docker) reaches it; tests pass 127.0.0.1 (no firewall prompt).
     */
    private val bind: InetAddress? = null,
    private val port: Int = com.prism.music.connect.Handoff.PORT,
    private val address: () -> String? = DesktopLan::ownAddress,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Asks for the backup file (Windows' own dialog); tests hand one in. */
    val pickBackup: () -> File? = ::pickBackupFile,
    /** The name phones show for this computer ("Prism on <computer name>"). */
    name: String = ConnectReceiver.defaultName(),
    /** Connections from this computer itself: only tests take them. */
    allowLoopback: Boolean = false,
    /**
     * Phone/desktop sync (plan-sync.md section Q): what a fresh sync pairing starts. Null: [PendingSyncControl] (syncs
     * nothing) until the app sets [sync] to the adapters' runner (Main.kt, once DesktopSync is made).
     */
    syncControl: SyncControl? = null,
) {
    /** This computer's sync pairings ([PairingStore] keeps the marks). */
    val syncPairings: SyncPairings = pairings.asSyncPairings { accountKey() }

    /** This computer's account for sync (its data sync id only); null signed out or until [fillIn] brings it. */
    private fun accountKey(): String? = store.current()?.let { SyncAccount.key(it.dataSyncId) }

    private val _signedOut = MutableStateFlow(store.current() == null)

    private val _syncProblem = MutableStateFlow<String?>(null)
    /** Why the last phone that paired from Settings → Sync isn't a sync pairing (another YouTube account), or null. */
    val syncProblem: StateFlow<String?> = _syncProblem.asStateFlow()

    /**
     * Sync's controls: Settings → Sync and the "Bringing your Prism…" line read it. The app sets it to DesktopSync's
     * runner as it starts (DesktopSync needs [syncPairings], made here first).
     */
    @Volatile var sync: SyncControl = syncControl ?: PendingSyncControl(syncPairings)

    /**
     * The screens that need the Connect listener now: the sign-in page's phone panel and Settings → Sync's QR share one
     * listener, which stops only when neither needs it (one closing never stops it under the other). A set, so asking
     * twice from one screen (Sync's fresh code after a pairing) still counts once.
     */
    private val holders = mutableSetOf<Holder>()

    private enum class Holder { SIGN_IN_PAGE, SYNC }

    /**
     * A QR code that asks for sync (`y=1`) is showing: Settings → Sync's, or the sign-in page's (a phone with no sign-in
     * to give pairs for sync from it too). A phone that pairs for sync in its session is a sync pairing then.
     */
    private val pairingForSync: Boolean get() = synchronized(holders) { holders.isNotEmpty() }

    /** Whether the Connect listener is on (some screen needs it). */
    val listening: Boolean get() = receiver.port != null

    private val _problem = MutableStateFlow<String?>(null)
    /** Why the phone panel has no link (no network, couldn't listen, stopped listening). */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    val receiver = ConnectReceiver(
        store, pairings, name = name, allowLoopback = allowLoopback,
        onSignedIn = { afterSignIn() },
        onFailed = { _problem.value = it },
        onPeer = ::peerDone,
        onSyncMark = ::syncMark,
        onSyncAnswered = ::syncAnswered,
    )

    val account: StateFlow<Account?> = store.account

    init {
        // A sign-in to another YouTube account drops this computer's sync marks; signing out keeps them.
        store.onChange { previous, now ->
            _signedOut.value = now == null
            // Another account straight from the last: the marks go now, even before its data sync id is known.
            if (AccountChange.of(previous, now) == AccountChange.SWITCHED) runCatching { pairings.accountSwitched() }
            runCatching { pairings.accountChanged(now?.let { SyncAccount.key(it.dataSyncId) }) }
        }
    }

    /**
     * A phone's sign-in was kept here and its link asked for sync (the sign-in page's QR, or Settings → Sync's on a
     * computer signed out: `s=1&y=1`): a sync pairing; the phone marks its side on the sign-in's Ok ([syncAnswered]).
     */
    private fun peerDone(p: desktop.signin.connect.PeerDone) {
        if (pairedAsPhone(p.device)) syncPairings.mark(SyncPeer(p.device, p.name))
    }

    /**
     * The phone has the answer to a mark made here ([heard]): its first address for sync is kept, then the first sync
     * starts (a network without working mDNS still finds it). It never got it: the mark is off again (the receiver took
     * it off), nothing starts, and Settings → Sync says the phone didn't answer. The desktop never asks the playlists
     * offer: that sheet is the phone's.
     */
    private fun syncAnswered(p: desktop.signin.connect.PeerDone, heard: Boolean) {
        if (!heard) { _syncProblem.value = com.prism.music.tr(com.prism.music.R.string.didn_t_answer, p.name); return }
        if (!pairings.isSync(p.device)) return
        _syncProblem.value = null
        syncPaired(p.device, p.from)
        runCatching { sync.firstSync(SyncPeer(p.device, p.name)) }
    }

    /** Only a device that paired as a phone (or before kinds were kept) becomes a sync pairing. */
    private fun pairedAsPhone(device: String): Boolean = pairings.kindOf(device).let { it == null || it == SyncIds.KIND_PHONE }

    /**
     * Settings → Sync's pairing without a sign-in (its QR on a computer signed in, `y=1` alone, or the typed code): this
     * side marks first and says so; the phone marks only on that word, and says it heard ([syncAnswered]). Refused, with
     * why (shown on the phone, and here as [syncProblem]):
     * - unless a sync QR is showing (Settings → Sync's or the sign-in page's) and the phone paired afresh with the code (an older key only proved never);
     * - when the two are signed in to different YouTube accounts (the session's account check). Either side signed out
     *   or not knowing its data sync id yet is "pending": allowed. So a signed-out computer pairs for sync too: with a
     *   signed-out phone (which has no sign-in to send for the QR's `s=1`), or with a phone typing the code.
     */
    private fun syncMark(a: desktop.signin.connect.SyncAsk): String? {
        val why = when {
            !a.fresh || !pairingForSync || !pairedAsPhone(a.device) -> com.prism.music.tr(com.prism.music.R.string.d_sync_not_pairing, a.here, com.prism.music.tr(com.prism.music.R.string.device_sync_pair))
            !com.prism.music.sync.control.PhoneSyncPairings.accountsAllow(a.verdict) -> {
                _syncProblem.value = com.prism.music.tr(com.prism.music.R.string.device_sync_other_account, a.name)
                return com.prism.music.tr(com.prism.music.R.string.device_sync_other_account, a.here)
            }
            else -> null
        }
        if (why == null) {
            _syncProblem.value = null
            syncPairings.mark(SyncPeer(a.device, a.name))
        }
        return why
    }

    /**
     * Each change of the sign-in, in order, as it happens ([SignInStore.onChange]); [AccountChange] says what kind. The
     * likes follow it ([followLikes]).
     */
    fun onAccountChange(listener: (previous: SignIn?, now: SignIn?) -> Unit) = store.onChange(listener)
    val note: StateFlow<ConnectNote?> = receiver.note
    val code: StateFlow<String?> = receiver.pairingCode
    /** A paired phone's sign-in to another account, waiting for an answer ([answerSwitch]). */
    val switch: StateFlow<PendingSwitch?> = receiver.switch
    /** Phones paired with this computer: id → name. */
    val phones: StateFlow<Map<String, String>> = pairings.phones

    private val _signOutProblem = MutableStateFlow<String?>(null)
    /** Why the last sign-out left something behind, or null. */
    val signOutProblem: StateFlow<String?> = _signOutProblem.asStateFlow()

    /** Starts listening for the phone (the page's phone panel is showing). */
    fun openPhone() = open(Holder.SIGN_IN_PAGE)

    /** The sign-in page's panel went: listening stops unless Settings → Sync still shows its QR. */
    fun closePhone() = close(Holder.SIGN_IN_PAGE)

    private fun open(who: Holder) {
        synchronized(holders) { holders += who }
        listen()
    }

    private fun close(who: Holder) {
        synchronized(holders) {
            holders -= who
            if (holders.isEmpty()) receiver.stop()
        }
    }

    private fun listen() {
        val host = address()
        if (host == null) { _problem.value = SignInStrings.NO_NETWORK; return }
        val at = bind ?: runCatching { InetAddress.getByName(host) }.getOrNull()
        if (at == null || receiver.start(at, port) == null) { _problem.value = SignInStrings.PORT_BUSY; return }
        _problem.value = null
    }

    /** The link for the QR code now (it changes with the code). */
    fun link(): String? = address()?.let { receiver.pairingLink(it, syncPort = runCatching { syncPort() }.getOrNull()) }

    /** The port this computer's sync listens on now ([desktop.sync.DesktopSyncLink.plug] sets it), for the QR's `sp`. */
    @Volatile var syncPort: () -> Int? = { null }

    /**
     * A sync pairing was just made with a phone whose code was proven, from that address: the sync link keeps it as the
     * phone's first address ([com.prism.music.sync.link.SyncNode.rememberPaired]; set by DesktopSyncLink.plug).
     */
    @Volatile var onSyncPaired: (String, java.net.InetAddress) -> Unit = { _, _ -> }

    private fun syncPaired(device: String, from: java.net.InetAddress?) {
        if (from != null) runCatching { onSyncPaired(device, from) }
    }

    /**
     * Settings → Sync's "Pair a device" (section Q, "Other cases"): listens as the sign-in page does, and a phone that
     * pairs is a sync pairing, signed in here already or not. [closeSyncPairing] when it goes.
     */
    fun openSyncPairing() = open(Holder.SYNC)

    /** Settings → Sync's QR went: listening stops unless the sign-in page still shows its phone panel. */
    fun closeSyncPairing() = close(Holder.SYNC)

    /**
     * Settings → Sync's QR link: signed in here, it pairs for sync without the phone's sign-in (`y=1`); signed out (away
     * from home earlier, or after signing out), it signs this computer in and syncs, as the sign-in page's (`s=1&y=1`).
     */
    fun syncLink(): String? = address()?.let { receiver.pairingLink(it, signIn = store.current() == null, syncPort = runCatching { syncPort() }.getOrNull()) }

    /** What Settings → Sync works with: the sync controls and this computer's pairing QR, code and address. */
    val syncPanel: SyncPanel = object : SyncPanel {
        override val control: SyncControl get() = sync
        override val code: StateFlow<String?> get() = this@SignInController.code
        override fun open() = openSyncPairing()
        override fun close() = closeSyncPairing()
        override fun link(): String? = syncLink()
        override val problem: StateFlow<String?> get() = syncProblem
        override val signedOut: StateFlow<Boolean> get() = _signedOut
        override val suspended: StateFlow<Set<String>> get() = syncPairings.suspended
        override fun typedAddress(): String? = this@SignInController.typedAddress()
    }

    /** This computer's address and the port it listens on, as typed on the phone when the camera can't read the QR. */
    fun typedAddress(): String? {
        val host = address() ?: return null
        val p = receiver.port ?: return null
        return if (p == com.prism.music.connect.Handoff.PORT) host else "$host:$p"
    }

    /** Signs in from a phone backup file: only its Accounts part is read. */
    fun signInFromBackup(file: File): SignInResult {
        val values = BackupSignIn.signInValues(file).getOrElse { return SignInResult.Refused(it.message ?: SignInStrings.NO_SIGN_IN) }
        return store.signInFrom(values).also { if (it is SignInResult.Done) { _signOutProblem.value = null; afterSignIn() } }
    }

    /** The page's answer to [switch]. */
    fun answerSwitch(yes: Boolean) = receiver.answerSwitch(yes)

    /** Forgets a paired phone. Whether it's gone from the file too. */
    fun forget(device: String): Boolean = runCatching { pairings.forget(device) }.isSuccess

    /**
     * Signs out ([forgetPhones]: every paired phone is forgotten too). False when the sign-in file couldn't be
     * deleted: [signOutProblem] then says so.
     */
    fun signOut(forgetPhones: Boolean = false): Boolean {
        if (forgetPhones) runCatching { pairings.forgetAll() }
        val ok = store.signOut()
        _signOutProblem.value = if (ok) null else SignInStrings.SIGN_OUT_FAILED
        return ok
    }

    /** At exit: stops listening (every connection with it) and the background work. */
    fun close() {
        synchronized(holders) { holders.clear() }
        receiver.stop(all = true)
        scope.cancel()
    }

    private fun afterSignIn() {
        scope.launch { runCatching { fillIn(store) } }
    }
}

/** Settings → Sync's side of the sign-in controller (tests fake it). */
interface SyncPanel {
    val control: SyncControl
    /** The six-digit code while pairing is open (null otherwise). */
    val code: StateFlow<String?>
    /** "Pair a device" shown: listen for a phone; a phone that pairs is a sync pairing. */
    fun open()
    fun close()
    /** The QR's link (`y=1`), or null when not listening. */
    fun link(): String?
    /** The address a phone types instead ("192.168.1.5", ":port" only when not Connect's own). */
    fun typedAddress(): String?
    /** Why the last phone paired here isn't syncing (another YouTube account), in plain words; null for nothing. */
    val problem: StateFlow<String?> get() = NO_PROBLEM
    /** This computer is signed out: the QR signs it in, and typing the code can't (the panel then says to scan). */
    val signedOut: StateFlow<Boolean> get() = NO
    /** Sync pairings suspended (synced with another YouTube account): listed with that, until paired again. */
    val suspended: StateFlow<Set<String>> get() = NONE

    companion object {
        private val NO_PROBLEM: StateFlow<String?> = MutableStateFlow(null)
        private val NO: StateFlow<Boolean> = MutableStateFlow(false)
        private val NONE: StateFlow<Set<String>> = MutableStateFlow(emptySet())
    }
}

/** Windows' own file dialog for a phone backup (a .zip). Null when the listener cancels. */
fun pickBackupFile(): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, SignInStrings.PICK_TITLE, java.awt.FileDialog.LOAD)
    dialog.file = "*.zip"
    dialog.isVisible = true
    val name = dialog.file ?: return null
    File(dialog.directory, name)
}.getOrNull()
