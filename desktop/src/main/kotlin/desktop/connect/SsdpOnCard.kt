package desktop.connect

import com.prism.music.connect.Ssdp
import com.prism.music.connect.SsdpMessage
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * The phone's SSDP search for speakers and TVs (connect/Discovery.kt's SsdpSearch: MediaRenderers, AVTransport and
 * Sonos ZonePlayers, three rounds, only answers about themselves), sent from one network card: [bind] (the home card;
 * 127.0.0.1 in tests). The phone's own search sends from whatever card Windows routes multicast through, which on a
 * computer can be a VPN or a virtual adapter. The messages, the answers' checks and the targets are the phone's.
 */
object SsdpOnCard {
    fun run(
        bind: InetAddress,
        windowMs: Long,
        to: InetSocketAddress = InetSocketAddress(Ssdp.ADDRESS, Ssdp.PORT),
        stop: () -> Boolean = { false },
        onFound: (SsdpMessage, InetAddress) -> Unit,
    ) {
        DatagramSocket(InetSocketAddress(bind, 0)).use { s ->
            s.soTimeout = 300
            val until = System.currentTimeMillis() + windowMs
            val buf = ByteArray(8 * 1024)
            var rounds = 0
            var nextSend = 0L
            while (System.currentTimeMillis() < until && !stop()) {
                if (rounds < 3 && System.currentTimeMillis() >= nextSend) {
                    for (t in listOf(Ssdp.RENDERER, Ssdp.AV_TRANSPORT, Ssdp.ZONE_PLAYER)) {
                        val b = Ssdp.search(t).toByteArray()
                        runCatching { s.send(DatagramPacket(b, b.size, to)) }
                    }
                    rounds++
                    nextSend = System.currentTimeMillis() + 350
                }
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                val m = SsdpMessage.parse(String(p.data, 0, p.length, Charsets.UTF_8)) ?: continue
                if (Ssdp.isRenderer(m) && Ssdp.speaksForItself(m, p.address)) onFound(m, p.address)
            }
        }
    }
}
