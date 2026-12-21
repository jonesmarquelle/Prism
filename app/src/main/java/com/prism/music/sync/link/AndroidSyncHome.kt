package com.prism.music.sync.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's home network for sync: its Wi-Fi (or Ethernet) network, never mobile data or a VPN. [home] is its IPv4
 * address and prefix there, null when the phone isn't on one; it changes when the network does, and the transport
 * starts again on the new one ([SyncNode]). [network] is Android's handle for it (NSD is pinned to it on Android 13+).
 */
class AndroidSyncHome(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val nets = LinkedHashMap<Network, HomeNetworks.Candidate>()
    private val _home = MutableStateFlow<SyncHome?>(null)
    val home: StateFlow<SyncHome?> = _home.asStateFlow()

    @Volatile var network: Network? = null
        private set

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = update(n) {
            it.copy(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            )
        }

        override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) = update(n) { c ->
            c.copy(addresses = lp.linkAddresses.map { it.address to it.prefixLength })
        }

        override fun onLost(n: Network) {
            synchronized(nets) { nets.remove(n) }
            publish()
        }
    }

    init {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching { cm?.registerNetworkCallback(request, callback) }
    }

    private fun update(n: Network, change: (HomeNetworks.Candidate) -> HomeNetworks.Candidate) {
        synchronized(nets) { nets[n] = change(nets[n] ?: HomeNetworks.Candidate()) }
        publish()
    }

    private fun publish() {
        val picked = synchronized(nets) { nets.entries.firstOrNull { HomeNetworks.homeOf(it.value) != null } }
        network = picked?.key
        _home.value = picked?.value?.let(HomeNetworks::homeOf)
    }

    fun close() { runCatching { cm?.unregisterNetworkCallback(callback) } }
}

/** Which network is a home network, in plain Kotlin (tested on the JVM). */
object HomeNetworks {
    data class Candidate(
        val wifi: Boolean = false,
        val ethernet: Boolean = false,
        val cellular: Boolean = false,
        val vpn: Boolean = false,
        val addresses: List<Pair<InetAddress, Int>> = emptyList(),
    )

    /**
     * The home network on [c]: its private IPv4 address and prefix, when it is Wi-Fi or Ethernet and neither mobile data
     * nor a VPN; else null.
     */
    fun homeOf(c: Candidate): SyncHome? {
        if (!(c.wifi || c.ethernet) || c.cellular || c.vpn) return null
        val (a, prefix) = c.addresses.firstOrNull { (a, p) -> a is Inet4Address && a.isSiteLocalAddress && p in 8..30 } ?: return null
        return SyncHome(a, prefix)
    }
}
