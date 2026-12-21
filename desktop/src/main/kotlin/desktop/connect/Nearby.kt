package desktop.connect

import com.prism.music.connect.GoogleCastDevices
import com.prism.music.connect.Handoff
import com.prism.music.connect.LinkReach
import com.prism.music.connect.Renderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Another Prism on the home network (the phone's PrismDevice, as found): its [name], the addresses it answers on, the
 * likeliest first ([LinkReach.order]), its [port] and [id]; a TV says so ([tv]), a computer too ([computer]). [key] is
 * its service's name, which stays the same while it's there.
 */
data class NearbyPrism(
    val name: String, val hosts: List<String>, val port: Int, val id: String?, val tv: Boolean, val computer: Boolean, val key: String,
) {
    val host: String get() = hosts.first()
}

/**
 * What's on the home network for Prism Connect, found while something looks ([look]; each look is closed when its page
 * goes): other Prisms (`_prismconnect._tcp`, as the phone advertises them) and Google Cast devices (`_googlecast._tcp`).
 * [finder] is opened on the first look and closed after the last.
 */
class Nearby(
    private val openFinder: () -> ServiceFinder?,
    /** This computer's id on the link: its own announcement isn't listed. */
    private val ownId: () -> String?,
    /** This computer's networks, for ordering a Prism's addresses. */
    private val ownNetworks: () -> List<Pair<InetAddress, Int>>,
) {
    private val _prisms = MutableStateFlow<List<NearbyPrism>>(emptyList())
    val prisms: StateFlow<List<NearbyPrism>> = _prisms.asStateFlow()
    private val _casts = MutableStateFlow<List<Renderer>>(emptyList())
    /** Google Cast devices (Chromecast, Google TV, speakers with Cast). */
    val casts: StateFlow<List<Renderer>> = _casts.asStateFlow()

    private var finder: ServiceFinder? = null
    private val browsing = ArrayList<Closeable>()
    private var lookers = 0

    /** Starts looking (once for any number of lookers); closing the result stops this look. */
    @Synchronized fun look(): Closeable {
        lookers++
        if (finder == null) start()
        var closed = false
        return Closeable { synchronized(this) { if (!closed) { closed = true; endLook() } } }
    }

    private fun start() {
        val f = runCatching { openFinder() }.getOrNull() ?: return
        finder = f
        browsing += f.browse(PRISM, { s -> prismOf(s)?.let { p -> update(_prisms, p.key, p) { it.key } } }, { n -> remove(_prisms, n) { it.key } })
        browsing += f.browse(GoogleCastDevices.SERVICE, { s -> castOf(s)?.let { r -> update(_casts, s.name, r) { it.id } } }, { n -> _casts.value = _casts.value.filterNot { castNames[it.id] == n } })
    }

    private fun endLook() {
        lookers = (lookers - 1).coerceAtLeast(0)
        if (lookers > 0) return
        browsing.forEach { runCatching { it.close() } }
        browsing.clear()
        runCatching { finder?.close() }
        finder = null
        _prisms.value = emptyList()
        _casts.value = emptyList()
        castNames.clear()
    }

    private val castNames = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun <T> update(flow: MutableStateFlow<List<T>>, serviceName: String, item: T, key: (T) -> String) {
        if (flow === _casts) castNames[key(item)] = serviceName
        synchronized(flow) { flow.value = (flow.value.filterNot { key(it) == key(item) } + item).sortedBy { nameOf(it).lowercase() } }
    }

    private fun <T> remove(flow: MutableStateFlow<List<T>>, serviceName: String, key: (T) -> String) {
        synchronized(flow) { flow.value = flow.value.filterNot { key(it) == serviceName } }
    }

    private fun nameOf(it: Any?): String = when (it) { is NearbyPrism -> it.name; is Renderer -> it.name; else -> "" }

    /** A Prism's announcement as the phone reads it (Handoff.lookUp); null for this computer itself or one with no address. */
    internal fun prismOf(s: FoundService): NearbyPrism? {
        val id = s.attrs["id"]?.takeIf { it.isNotBlank() }
        if (id != null && id == ownId()) return null
        if (s.attrs["v"]?.toIntOrNull()?.let { it != Handoff.VERSION } == true) return null
        val said = s.attrs["a"]?.split(',').orEmpty().take(3)
        val hosts = LinkReach.order(s.hosts, said, ownNetworks()).takeIf { it.isNotEmpty() } ?: return null
        return NearbyPrism(
            name = s.name.removePrefix(NAME_PREFIX).ifBlank { s.name }, hosts = hosts, port = s.port, id = id,
            tv = s.attrs["tv"] == "1", computer = s.attrs[KIND] == KIND_COMPUTER, key = s.name,
        )
    }

    /** A Google Cast device as the phone reads it (Cast.resolveCast): its IPv4 address first. */
    internal fun castOf(s: FoundService): Renderer? {
        val host = (s.hosts.firstOrNull { it is Inet4Address } ?: s.hosts.firstOrNull())?.hostAddress ?: return null
        return GoogleCastDevices.renderer(s.name, host, s.port, s.attrs)
    }

    companion object {
        /** Prism Connect's service, as the phone advertises it (Handoff.SERVICE). */
        const val PRISM = "_prismconnect._tcp"
        /** The phone's name prefix for its service (Handoff.NAME_PREFIX). */
        const val NAME_PREFIX = "Prism · "
        /** A computer says what it is in its announcement too ("k": "computer"); phones read only id, v, tv and a. */
        const val KIND = "k"
        const val KIND_COMPUTER = "computer"
    }
}
