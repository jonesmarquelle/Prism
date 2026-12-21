package desktop.connect

import java.io.Closeable
import java.net.InetAddress

/** A home network in a test: services are put there by hand; nothing goes out on a real network. */
class FakeFinder : ServiceFinder {
    private class Browse(val type: String, val found: (FoundService) -> Unit, val lost: (String) -> Unit)

    private val browses = ArrayList<Browse>()
    val ads = ArrayList<Triple<String, String, Map<String, String>>>()
    var closed = false
    var opened = 0

    @Synchronized override fun browse(type: String, onFound: (FoundService) -> Unit, onLost: (String) -> Unit): Closeable {
        val b = Browse(type, onFound, onLost)
        browses += b
        return Closeable { synchronized(this) { browses.remove(b) } }
    }

    @Synchronized override fun advertise(type: String, name: String, port: Int, attrs: Map<String, String>): Closeable {
        val ad = Triple(type, name, attrs + ("port" to port.toString()))
        ads += ad
        return Closeable { synchronized(this) { ads.remove(ad) } }
    }

    override fun close() { closed = true }

    val browsing: Int @Synchronized get() = browses.size

    fun appear(type: String, name: String, port: Int, attrs: Map<String, String>, vararg hosts: String) {
        val s = FoundService(type, name, hosts.map { InetAddress.getByName(it) }, port, attrs)
        synchronized(this) { browses.filter { it.type == type }.toList() }.forEach { it.found(s) }
    }

    fun leave(type: String, name: String) {
        synchronized(this) { browses.filter { it.type == type }.toList() }.forEach { it.lost(name) }
    }
}
