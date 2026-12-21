package com.prism.music.connect

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Where the shared servers listen on the desktop (the web remote's [RemoteServer], the casting [MediaServer]): the copy
 * of the phone's [HttpServer] opens its socket here (build.gradle.kts changes those two lines as it copies the file).
 *
 * The phone listens on every address and turns away what isn't local. A computer often has more networks than a phone
 * (a VPN, Hyper-V and WSL adapters, a second card), so the desktop listens on the one address [address] names: this
 * computer's home network card (desktop.connect.NetworkCard), set when a feature that needs the network is switched on.
 * Until then, and in tests, it is this computer itself (127.0.0.1): nothing on the network can reach it, and Windows
 * asks nothing about its firewall.
 */
object DesktopBind {
    /** The address servers listen on; null: only this computer (loopback). */
    @Volatile var address: InetAddress? = null

    /** Where the last server opened here listens (for tests and diagnostics). */
    @Volatile var lastBound: InetAddress? = null
        private set

    /** A listening socket on [port] (0: any free one) at [address]. */
    fun server(port: Int): ServerSocket {
        val at = address ?: InetAddress.getLoopbackAddress()
        return ClosingServerSocket(port, 50, at).also { lastBound = it.inetAddress }
    }
}

/**
 * A listening socket that closes every connection it accepted when it closes. The phone's [HttpServer.stop] closes only
 * its listening socket, so an event stream (the web remote's /api/events) or a song a speaker is fetching from the
 * [MediaServer] would carry on; on the desktop, stopping a server ends them too. Prism Connect's and Listen Together's
 * servers use it as well (desktop.connect), so switching them off cuts a device off mid-pairing.
 */
class ClosingServerSocket(port: Int, backlog: Int, at: InetAddress?) : ServerSocket(port, backlog, at) {
    private val live: MutableSet<Socket> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private inner class Tracked : Socket() {
        override fun close() {
            live.remove(this)
            super.close()
        }
    }

    /** Connections accepted and still open. */
    val open: Int get() = live.size

    override fun accept(): Socket {
        val s = Tracked()
        implAccept(s)
        live += s
        // Closed while this one came in: it goes too.
        if (isClosed) s.close()
        return s
    }

    override fun close() {
        super.close()
        live.toList().forEach { runCatching { it.close() } }
    }
}
