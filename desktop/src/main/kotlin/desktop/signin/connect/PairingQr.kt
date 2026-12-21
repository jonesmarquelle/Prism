package desktop.signin.connect

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.Inet4Address
import java.net.NetworkInterface

/** A QR code's modules: [size] × [size], dark where [dark] says so (row by row). */
class QrModules(val size: Int, private val bits: BooleanArray) {
    fun dark(x: Int, y: Int): Boolean = bits[y * size + x]

    companion object {
        /** [text] as a QR code (ZXing, error correction M, no quiet zone: the page draws its own margin). */
        fun of(text: String): QrModules {
            val m = QRCodeWriter().encode(
                text, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET to "UTF-8"),
            )
            val n = m.width
            return QrModules(n, BooleanArray(n * n) { m.get(it % n, it / n) })
        }
    }
}

/**
 * This computer's address on the home network, for the pairing link: an up, non-loopback adapter's private IPv4
 * address, Wi-Fi and Ethernet before the virtual adapters Windows often has (Hyper-V, WSL, VPNs, VirtualBox, VMware),
 * which a phone can't reach.
 */
object DesktopLan {
    private val virtualWords = listOf("virtual", "vethernet", "hyper-v", "vmware", "vbox", "virtualbox", "wsl", "tap", "tun", "vpn", "loopback", "bluetooth", "docker", "zerotier", "tailscale")

    /** One network card's IPv4 address; [prefix]: its network's prefix length (0 when unknown). */
    data class Adapter(val name: String, val displayName: String, val address: String, val prefix: Int = 0)

    fun ownAddress(): String? = pick(adapters())

    /** The best of [list]: physical before virtual, then Wi-Fi, then Ethernet, then the rest; null when none. */
    fun pick(list: List<Adapter>): String? = best(list)?.address

    /** [pick]'s card itself (with its network's prefix), for the servers that listen on it (desktop.connect.NetworkCard). */
    fun best(list: List<Adapter>): Adapter? = list
        .sortedWith(compareBy<Adapter>({ a -> virtual(a) }, { a ->
            when {
                a.name.startsWith("wlan") || a.displayName.contains("wi-fi", ignoreCase = true) || a.displayName.contains("wireless", ignoreCase = true) -> 0
                a.name.startsWith("eth") -> 1
                else -> 2
            }
        }))
        .firstOrNull()

    /** A card a phone can't usually reach (Hyper-V, WSL, VPNs, VirtualBox, VMware…). */
    fun virtual(a: Adapter): Boolean = virtualWords.any { a.displayName.lowercase().contains(it) || a.name.lowercase().contains(it) }

    /** Every up, non-loopback card's private IPv4 addresses. */
    fun adapters(): List<Adapter> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { i ->
                i.interfaceAddresses.filter { it.address is Inet4Address && it.address.isSiteLocalAddress }
                    .mapNotNull { a -> a.address.hostAddress?.let { Adapter(i.name.orEmpty(), i.displayName.orEmpty(), it, a.networkPrefixLength.toInt()) } }
            }
    }.getOrDefault(emptyList())
}
