package desktop.connect

import desktop.signin.connect.DesktopLan
import java.net.Inet4Address
import java.net.InetAddress

/**
 * This computer's home network card: the one Prism Connect's features listen and look on. A computer often has
 * several (Wi-Fi and Ethernet, Hyper-V, WSL, VPNs, VirtualBox); a phone or a speaker can only reach the physical one
 * on the home network, so that one is picked the way the sign-in's pairing link picks it ([DesktopLan.best]: Wi-Fi,
 * then Ethernet), among physical cards only. Everything else stays closed.
 */
object NetworkCard {
    /** The card: its IPv4 address and its network's prefix length (24 when Windows doesn't say). */
    data class Home(val address: Inet4Address, val prefix: Int, val name: String = "") {
        /** Its network, as [com.prism.music.connect.Lan.sameNetwork] takes it. */
        val networks: List<Pair<InetAddress, Int>> get() = listOf(address to prefix)
        val host: String get() = address.hostAddress
    }

    /** The home card among [adapters], or null when this computer isn't on a network. */
    fun home(adapters: List<DesktopLan.Adapter> = DesktopLan.adapters()): Home? {
        // Only a physical card: a VPN, WSL, Hyper-V, VirtualBox or Docker adapter is never the home network, even when it
        // is the only one up (the servers then stay off).
        val best = DesktopLan.best(adapters.filterNot(DesktopLan::virtual)) ?: return null
        val address = runCatching { InetAddress.getByName(best.address) }.getOrNull() as? Inet4Address ?: return null
        if (!address.isSiteLocalAddress) return null
        return Home(address, best.prefix.takeIf { it in 8..30 } ?: 24, best.name)
    }
}
