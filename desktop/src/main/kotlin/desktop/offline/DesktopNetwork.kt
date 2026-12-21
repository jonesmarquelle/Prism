package desktop.offline

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * "Am I online" on a computer (B24), in place of the phone's NetworkState (Android's validated network): a network card
 * is up with an address, and YouTube Music answers a connection ([reachable]), checked every half minute while online;
 * while not, after ten seconds, then less often (twice as long each time, up to a minute). Something that failed for
 * want of a network (a song, a page, a download: [failed]) has it look again soon: at once, or [minGapMs] after the
 * last look when failures come in a burst (one look for them all).
 * `-Dprism.offline=true` keeps it offline (checks, and trying Prism without a network on a connected PC).
 */
class DesktopNetwork(
    private val scope: CoroutineScope,
    private val probe: () -> Boolean = ::defaultProbe,
    private val onlineEveryMs: Long = 30_000,
    private val offlineEveryMs: Long = 10_000,
    private val offlineMaxMs: Long = 60_000,
    private val minGapMs: Long = 5_000,
) : AutoCloseable {
    private val forced = System.getProperty("prism.offline") == "true"
    private val _online = MutableStateFlow(!forced)
    /** True while this computer reaches YouTube Music. Starts true, so a first start isn't shown offline by mistake. */
    val online: StateFlow<Boolean> = _online
    private var job: Job? = null
    private val wake = MutableStateFlow(0)

    fun isOnline() = _online.value

    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            var offlineWait = offlineEveryMs
            while (isActive) {
                val seen = wake.value
                val lookedAt = System.currentTimeMillis()
                _online.value = !forced && runCatching(probe).getOrDefault(false)
                val wait = if (_online.value) onlineEveryMs.also { offlineWait = offlineEveryMs }
                    else offlineWait.also { offlineWait = minOf(offlineWait * 2, offlineMaxMs) }
                val end = System.currentTimeMillis() + wait
                // Asked to look again: not before minGapMs after the last look, so a burst of failures is one look.
                while (isActive) {
                    val now = System.currentTimeMillis()
                    if (now >= end || (wake.value != seen && now >= lookedAt + minGapMs)) break
                    delay(50)
                }
            }
        }
    }

    /** Looks now, on the caller's thread (a moment; seconds when nothing answers), and says whether it's there. */
    fun lookNow(): Boolean = (!forced && runCatching(probe).getOrDefault(false)).also { _online.value = it }

    /** Something failed as if offline: look again soon rather than at the next check. */
    fun recheck() { wake.value++ }

    /** Something failed: when for want of a network (no name, no connection, no answer in time), look again soon. */
    fun failed(e: Throwable) { if (noNetwork(e)) recheck() }

    override fun close() { job?.cancel() }

    companion object {
        /**
         * [e] (or what caused it) says the network wasn't there: a name that didn't resolve, no connection, one that
         * broke off, a timeout, a Wi-Fi sign-in page in the way (the phone's networkFailure).
         */
        fun noNetwork(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(10).any {
            it is java.net.UnknownHostException || it is java.net.SocketException || it is java.io.InterruptedIOException ||
                it is javax.net.ssl.SSLException || it is okhttp3.internal.http2.StreamResetException
        }

        fun defaultProbe(): Boolean = cardsUp() && reachable("music.youtube.com", 443, 3_000)

        /** A network card (not the loopback) that is up and has an address. */
        fun cardsUp(): Boolean = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().any { n ->
                n.isUp && !n.isLoopback && n.inetAddresses.toList().isNotEmpty()
            }
        }.getOrDefault(true)

        /**
         * The same check through Prism's own HTTP client, so a computer that reaches YouTube only through a proxy still
         * counts as online: a quick HEAD to YouTube Music, any answer at all.
         */
        fun throughClient(http: okhttp3.OkHttpClient): Boolean = runCatching {
            val quick = http.newBuilder().callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
            quick.newCall(okhttp3.Request.Builder().url("https://music.youtube.com/").head().build()).execute().use { true }
        }.getOrDefault(false)

        /** A TCP connection to [host] opens within [timeoutMs] (its name resolving included). */
        fun reachable(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        }.getOrDefault(false)
    }
}
