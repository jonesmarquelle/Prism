package desktop.connect

import com.prism.music.connect.DesktopBind
import com.prism.music.connect.MediaServer
import com.prism.music.connect.RendererKind
import desktop.signin.connect.DesktopLan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.cancel
import java.io.File
import java.net.InetAddress
import java.net.Socket
import javax.jmdns.ServiceInfo

/** F3: the home network card, the servers' one address, and finding Prisms and Cast devices (fakes only). */
class DiscoveryTest {
    private val home = listOf(InetAddress.getByName("192.168.1.41") to 24)

    @Test
    fun theHomeCardIsThePhysicalWiFiOneWithItsNetwork() {
        val list = listOf(
            DesktopLan.Adapter("eth3", "Hyper-V Virtual Ethernet Adapter", "172.20.48.1", 20),
            DesktopLan.Adapter("eth7", "vEthernet (WSL)", "172.29.0.1", 20),
            DesktopLan.Adapter("eth1", "Realtek PCIe GbE Family Controller", "192.168.1.40", 24),
            DesktopLan.Adapter("wlan2", "Intel(R) Wi-Fi 6 AX201 160MHz", "192.168.1.41", 24),
            DesktopLan.Adapter("eth9", "TAP-Windows Adapter V9 (VPN)", "10.8.0.2", 24),
        )
        val h = NetworkCard.home(list)!!
        assertEquals("192.168.1.41", h.host)
        assertEquals(24, h.prefix)
        assertEquals("192.168.1.40", NetworkCard.home(list.filterNot { it.name == "wlan2" })!!.host)
        // No prefix from Windows: a home network's usual /24.
        assertEquals(24, NetworkCard.home(listOf(DesktopLan.Adapter("wlan0", "Wi-Fi", "192.168.0.9", 0)))!!.prefix)
        assertNull(NetworkCard.home(emptyList()))
    }

    /** Review #1: with only virtual cards up (a VPN, WSL, Hyper-V, ZeroTier), there's no home card: the servers stay off. */
    @Test
    fun virtualCardsAreNeverTheHomeCard() {
        val virtual = listOf(
            DesktopLan.Adapter("eth3", "Hyper-V Virtual Ethernet Adapter", "172.20.48.1", 20),
            DesktopLan.Adapter("eth7", "vEthernet (WSL)", "172.29.0.1", 20),
            DesktopLan.Adapter("eth9", "TAP-Windows Adapter V9 (VPN)", "10.8.0.2", 24),
            DesktopLan.Adapter("eth11", "ZeroTier Virtual Port", "10.147.17.5", 24),
            DesktopLan.Adapter("eth12", "VirtualBox Host-Only Ethernet Adapter", "192.168.56.1", 24),
        )
        assertNull(NetworkCard.home(virtual))
        val ethernet = DesktopLan.Adapter("eth1", "Realtek PCIe GbE Family Controller", "192.168.1.40", 24)
        assertEquals("192.168.1.40", NetworkCard.home(virtual + ethernet)!!.host)
    }

    /** Review #3: a closing server socket takes the connections it accepted with it. */
    @Test
    fun aClosingServerSocketClosesWhatItAccepted() {
        val ss = com.prism.music.connect.ClosingServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val client = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
        val served = ss.accept()
        assertEquals(1, ss.open)
        ss.close()
        assertTrue(served.isClosed)
        client.soTimeout = 2_000
        assertEquals(-1, runCatching { client.getInputStream().read() }.getOrDefault(-1))
        client.close()
    }

    /** Review #5: looking for devices opens and closes its parts off the caller's (the UI's) thread, and never waits. */
    @Test
    fun lookingNeverBlocksTheCaller() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val opened = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        var openedOn: Thread? = null
        var closedOn: Thread? = null
        val caller = Thread.currentThread()
        val started = System.currentTimeMillis()
        val look = DesktopConnect.offThread(scope, listOf({
            openedOn = Thread.currentThread(); opened.countDown()
            release.await() // JmDNS taking its time to start
            java.io.Closeable { closedOn = Thread.currentThread(); closed.countDown() }
        }))
        assertTrue("returned at once", System.currentTimeMillis() - started < 500)
        assertTrue(opened.await(2, java.util.concurrent.TimeUnit.SECONDS))
        release.countDown()
        Thread.sleep(100)
        look.close()
        assertTrue(closed.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(openedOn !== caller && closedOn !== caller)
        scope.cancel()
    }

    @Test
    fun sharedServersListenOnlyOnThisComputerUntilACardIsPicked() {
        assertNull(DesktopBind.address)
        val server = MediaServer(0)
        try {
            assertTrue(server.start())
            assertTrue(DesktopBind.lastBound!!.isLoopbackAddress)
            Socket(InetAddress.getLoopbackAddress(), server.port).use { s ->
                s.getOutputStream().write("GET /cast/nothing/x HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
                assertTrue(s.getInputStream().bufferedReader().readLine().contains("404"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun thePhonesServerCodeOpensItsSocketOnlyWhereTheCopyChangesIt() {
        // The copy (build.gradle.kts) replaces the phone's two ways of opening the server; a third one on the phone would
        // listen on every address here, so this fails until the copy's filter covers it.
        val phone = File("../app/src/main/java/com/prism/music/connect/HttpServer.kt").readText()
        val opens = Regex("""ServerSocket\(([^)]*)\)""").findAll(phone).map { it.groupValues[1] }.toList()
        assertEquals(listOf("preferredPort", "0"), opens)
        val copy = File("build/shared-src/com/prism/music/connect/HttpServer.kt").readText()
        assertFalse("the copy still opens a socket on every address", Regex("""ServerSocket\(""").containsMatchIn(copy))
        assertEquals(2, Regex("""DesktopBind\.server\(""").findAll(copy).count())
    }

    @Test
    fun aResolvedServiceIsCutToSizeAndKeepsOnlyLocalAddresses() {
        // JmDNS's own record: its attributes come through.
        val info = ServiceInfo.create("_prismconnect._tcp.local.", "Prism · Ana's Pixel", 47321, 0, 0, mapOf("id" to "abc", "v" to "2"))
        // A record with no address isn't listed.
        assertNull(ServiceFinder.found(info))
        val attrs = info.propertyNames.toList().map { it to info.getPropertyString(it) }.toMap()
        assertEquals(mapOf("id" to "abc", "v" to "2"), attrs)

        val s = ServiceFinder.found(
            "_prismconnect._tcp.local.", "Prism · Ana's Pixel\u0007", 47321,
            listOf(InetAddress.getByName("192.168.1.20"), InetAddress.getByName("8.8.8.8"), InetAddress.getLoopbackAddress()), listOf("id" to "abc"),
        )!!
        assertEquals("_prismconnect._tcp", s.type)
        assertEquals("Prism · Ana's Pixel", s.name)
        assertEquals(47321, s.port)
        // Only addresses on a local network: a record can't send a connection out to the internet, or back here.
        assertEquals(listOf("192.168.1.20"), s.hosts.map { it.hostAddress })
        assertNull(ServiceFinder.found("_x._tcp", "n", 0, listOf(InetAddress.getByName("10.0.0.5")), emptyList()))
        assertNull(ServiceFinder.found("_x._tcp", "n", 5, listOf(InetAddress.getByName("1.1.1.1")), emptyList()))

        val cut = ServiceFinder.found("_x._tcp", "n".repeat(200), 1, listOf(InetAddress.getByName("10.0.0.5")), (1..60).map { "k$it" to "v".repeat(400) })!!
        assertEquals(ServiceFinder.MAX_ATTRS, cut.attrs.size)
        assertTrue(cut.attrs.values.all { it.length <= ServiceFinder.MAX_VALUE })
        assertEquals(ServiceFinder.MAX_NAME, cut.name.length)
        assertEquals("_x._tcp.local.", ServiceFinder.full("_x._tcp"))
        assertEquals("_x._tcp", ServiceFinder.short("_x._tcp.local."))
    }

    @Test
    fun prismsAndCastDevicesAreListedAsThePhoneReadsThem() {
        val fake = FakeFinder()
        val nearby = Nearby({ fake.also { it.opened++ } }, { "me" }, { home })
        val look = nearby.look()
        val second = nearby.look()
        assertEquals("one finder for every look", 1, fake.opened)
        assertEquals(2, fake.browsing)

        fake.appear(Nearby.PRISM, "Prism · Living room TV", 47321, mapOf("id" to "tv1", "v" to "2", "tv" to "1", "a" to "192.168.1.30"), "fe80::1", "192.168.1.30")
        fake.appear(Nearby.PRISM, "Prism · Ana's Pixel", 47321, mapOf("id" to "ph1", "v" to "2"), "192.168.1.31")
        fake.appear(Nearby.PRISM, "Prism · This PC", 47321, mapOf("id" to "me", "v" to "2", "k" to "computer"), "192.168.1.41")
        fake.appear(Nearby.PRISM, "Prism · Old", 47321, mapOf("id" to "old", "v" to "1"), "192.168.1.32")
        fake.appear(Nearby.PRISM, "Prism · Laptop", 47321, mapOf("id" to "pc2", "v" to "2", "k" to "computer"), "192.168.1.33")
        val p = nearby.prisms.value
        assertEquals(listOf("Ana's Pixel", "Laptop", "Living room TV"), p.map { it.name })
        val tv = p.single { it.id == "tv1" }
        assertTrue(tv.tv)
        assertEquals("192.168.1.30", tv.host)
        assertTrue(p.single { it.id == "pc2" }.computer)

        fake.appear("_googlecast._tcp", "Google-TV-abc123", 8009, mapOf("id" to "abc123", "fn" to "Bedroom TV", "md" to "Google TV Streamer"), "192.168.1.50")
        val cast = nearby.casts.value.single()
        assertEquals("Bedroom TV", cast.name)
        assertEquals(RendererKind.GOOGLE_CAST, cast.kind)
        assertEquals("googlecast://192.168.1.50:8009", cast.location)

        fake.leave(Nearby.PRISM, "Prism · Ana's Pixel")
        fake.leave("_googlecast._tcp", "Google-TV-abc123")
        assertEquals(listOf("Laptop", "Living room TV"), nearby.prisms.value.map { it.name })
        assertTrue(nearby.casts.value.isEmpty())

        look.close(); look.close()
        assertFalse("still one look open", fake.closed)
        second.close()
        assertTrue(fake.closed)
        assertEquals(0, fake.browsing)
        assertTrue(nearby.prisms.value.isEmpty())
    }
}
