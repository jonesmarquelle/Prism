package desktop.sync

import com.prism.music.connect.ClosingServerSocket
import com.prism.music.sync.link.SyncDiscovery
import com.prism.music.sync.link.SyncFound
import com.prism.music.sync.link.SyncHome
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import desktop.connect.JmdnsFinder
import desktop.connect.NetworkCard
import desktop.connect.ServiceFinder
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket

/** The desktop's [SyncDiscovery]: an mDNS finder ([ServiceFinder], JmDNS on the home card) for `_prismsync._tcp`. */
class FinderSyncDiscovery(private val finder: ServiceFinder) : SyncDiscovery {
    override fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable = finder.advertise(SyncIds.SERVICE, name, port, attrs)

    override fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable =
        finder.browse(SyncIds.SERVICE, { f -> onFound(SyncFound(f.name, f.hosts, f.port, f.attrs)) }, onLost)

    override fun close() { finder.close() }
}

/**
 * Home-network sync's transport on this computer (plan-sync.md Part 2): the shared [SyncNode], as a "computer", for the
 * phones the setup marked for sync ([PairingStore.asSyncPairings]). Only on the home card (never a VPN, WSL or Hyper-V
 * card): it listens on its address and answers its subnet only, and the card is looked at again every [pollMs], so a
 * new network (or a new address) starts it again there. Its mDNS is its own, opened on the card it runs on.
 */
object DesktopSyncLink {
    fun create(
        pairings: PairingStore,
        scope: CoroutineScope,
        /** The store's sync marks (SignInController.syncPairings in the app: one store, so any view of it is the same). */
        syncPairings: com.prism.music.sync.control.SyncPairings = pairings.asSyncPairings(),
        /** The home card now (tests pass their own). */
        homeNow: () -> NetworkCard.Home? = { NetworkCard.home() },
        /** mDNS on a card's address (tests: an in-memory network). */
        finder: (InetAddress) -> ServiceFinder? = { JmdnsFinder(it, "prism-sync") },
        limits: SyncLimits = SyncLimits(),
        port: Int = SyncIds.PORT,
        /** Connections from this computer itself: only tests take them. */
        allowLoopback: Boolean = false,
        pollMs: Long = POLL_MS,
        openServer: (Int, SyncHome) -> ServerSocket = { p, h -> ClosingServerSocket(p, 50, h.address) },
        /** Each phone's last address that worked (the app keeps it in a file: [addressFile]). */
        addresses: com.prism.music.sync.link.SyncAddressBook = com.prism.music.sync.link.SyncAddressBook.Memory(),
        /** The port a phone that called in is taken to listen on, until one is known. */
        peerPort: Int = SyncIds.PORT,
    ): SyncNode = SyncNode(
        me = { pairings.device },
        kind = SyncIds.KIND_COMPUTER,
        pairings = syncPairings,
        home = homeFlow(scope, homeNow, pollMs),
        discovery = { h -> finder(h.address)?.let(::FinderSyncDiscovery) },
        scope = scope,
        limits = limits,
        port = port,
        allowLoopback = allowLoopback,
        openServer = openServer,
        // A computer looks for its phones all the while Prism runs (the plan: "whenever Prism is running").
        browseAlways = true,
        kindOf = pairings::kindOf,
        addresses = addresses,
        peerPort = peerPort,
    )

    /** Each phone's last address that worked, kept in [file] (a line per pairing; written only when one changes). */
    fun addressFile(file: java.io.File): com.prism.music.sync.link.SyncAddressBook = com.prism.music.sync.link.SyncAddressBook.Saved(
        read = { file.takeIf { it.isFile }?.readText() },
        write = { text ->
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        },
    )

    /**
     * Plugs this computer's sync ([sync]'s runner) into [node]: its requests go out over the link, the phone's come in to
     * it, every session starting with the account check, this computer's account being the sign-in's (its data sync id
     * only); the engine forgets a pairing as it goes. The transport.
     */
    fun plug(sync: DesktopSync, node: SyncNode, signIn: desktop.signin.SignInController, scope: CoroutineScope): com.prism.music.sync.link.SyncLinkTransport {
        val store = signIn.store
        val gate = com.prism.music.sync.link.SyncAccountGate(
            { com.prism.music.sync.control.SyncAccount.identity(store.current() != null, store.current()?.dataSyncId) },
            signIn.syncPairings,
        )
        seedAtPairing(node, signIn)
        return com.prism.music.sync.link.SyncLinkTransport.plug(sync.runner, node, gate, signIn.syncPairings, scope) { System.err.println(it) }
    }

    /**
     * A sync pairing's first address, from the pairing itself: the QR carries this computer's sync port (`sp`), and a
     * phone whose code was proven is kept at the address its pairing came from ([SyncNode.rememberPaired]), so the first
     * sync doesn't wait on mDNS (a network marked Public, or one that drops multicast).
     */
    fun seedAtPairing(node: SyncNode, signIn: desktop.signin.SignInController) {
        signIn.syncPort = { node.listeningPort }
        signIn.onSyncPaired = { device, from -> node.rememberPaired(device, from) }
    }

    /** The home card as it is, looked at again every [pollMs] (Windows says nothing when it changes). */
    fun homeFlow(scope: CoroutineScope, homeNow: () -> NetworkCard.Home?, pollMs: Long): StateFlow<SyncHome?> {
        fun now() = runCatching { homeNow() }.getOrNull()?.let { SyncHome(it.address, it.prefix) }
        val flow = MutableStateFlow(now())
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(pollMs)
                flow.value = now()
            }
        }
        return flow
    }

    const val POLL_MS = 15_000L
}
