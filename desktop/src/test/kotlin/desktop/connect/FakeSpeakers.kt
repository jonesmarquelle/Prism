package desktop.connect

import com.prism.music.connect.CastMessage
import com.prism.music.connect.CastNs
import com.prism.music.connect.CastWire
import com.prism.music.connect.PcmFrames
import com.prism.music.connect.UpnpTime
import com.prism.music.data.model.Song
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/** Silence, as decoded PCM: no sound anywhere, and nothing is fetched. */
class SilentAudio(private val rate: Int = 8_000, private val seconds: Int = 30) : CastAudio {
    val opened = CopyOnWriteArrayList<Pair<String, Long>>()
    override fun probe(song: Song) = CastAudio.Probe(rate, rate.toLong() * seconds)
    override fun from(song: Song, frame: Long, rate: Int): PcmFrames {
        opened += song.id to frame
        var left = (this.rate.toLong() * seconds - frame).coerceAtLeast(0)
        return object : PcmFrames {
            override fun read(): ShortArray? {
                if (left <= 0) return null
                val n = minOf(left, 1024L).toInt()
                left -= n
                return ShortArray(n * 2)
            }
            override fun close() = Unit
        }
    }
}

/**
 * A UPnP / DLNA speaker on 127.0.0.1: its description, AVTransport, RenderingControl and ConnectionManager over SOAP,
 * and an SSDP answer on a loopback UDP port. It fetches what it's told to play (the first bytes) as a real one would.
 */
class FakeRenderer(private val sink: String = "http-get:*:audio/wav:*,http-get:*:audio/L16:*", private val refuse: Set<String> = emptySet()) : Closeable {
    val actions = CopyOnWriteArrayList<String>()
    @Volatile var uri: String? = null
    @Volatile var state = "NO_MEDIA_PRESENT"
    @Volatile var relMs = 0L
    @Volatile var volume = 40
    @Volatile var fetchedHead: ByteArray? = null
    @Volatile var answering = true
    /** How long taking a song takes (a slow speaker). */
    @Volatile var loadDelayMs = 0L
    /** Seeks are taken but nothing moves (a speaker still getting there). */
    @Volatile var ignoreSeek = false
    /** Runs while a Play is being answered (the listener acting while it's on its way back). */
    @Volatile var onPlay: (() -> Unit)? = null
    /** SSDP searches answered. */
    val searches = java.util.concurrent.atomic.AtomicInteger()
    private val http: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
    val port: Int get() = http.address.port
    val location: String get() = "http://127.0.0.1:$port/desc.xml"

    init {
        http.createContext("/") { ex ->
            val path = ex.requestURI.path
            val body = ex.requestBody.readBytes().decodeToString()
            val (code, text) = if (!answering) 500 to "" else when (path) {
                "/desc.xml" -> 200 to description()
                "/av", "/rc", "/cm" -> soap(ex.requestHeaders.getFirst("SOAPACTION").orEmpty(), body)
                else -> 404 to ""
            }
            val bytes = text.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/xml; charset=\"utf-8\"")
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
        }
        http.start()
    }

    private fun description() = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>
        <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Fake Speaker</friendlyName>
        <manufacturer>Test</manufacturer><modelName>Loopback 1</modelName><UDN>uuid:fake-speaker</UDN><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/av</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/cm</controlURL></service>
        </serviceList></device></root>"""

    private fun arg(body: String, name: String) = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
        ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&apos;", "'")?.replace("&amp;", "&")

    private fun ok(action: String, vararg out: Pair<String, String>) = 200 to
        "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:${action}Response xmlns:u=\"x\">" +
        out.joinToString("") { (k, v) -> "<$k>$v</$k>" } + "</u:${action}Response></s:Body></s:Envelope>"

    private fun fault(code: Int) = 500 to
        "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><detail><UPnPError>" +
        "<errorCode>$code</errorCode><errorDescription>Illegal MIME-type</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"

    private fun soap(header: String, body: String): Pair<Int, String> {
        val action = header.trim('"').substringAfter('#')
        actions += action
        return when (action) {
            "SetAVTransportURI" -> {
                val u = arg(body, "CurrentURI")!!
                if (refuse.any { u.endsWith(it) }) return fault(714)
                if (loadDelayMs > 0) Thread.sleep(loadDelayMs)
                uri = u
                state = "STOPPED"
                relMs = 0
                fetchedHead = runCatching {
                    val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                    c.setRequestProperty("Range", "bytes=0-63")
                    c.inputStream.use { it.readBytes() }
                }.getOrNull()
                ok(action)
            }
            "Play" -> { state = "PLAYING"; onPlay?.let { onPlay = null; it() }; ok(action) }
            "Pause" -> { state = "PAUSED_PLAYBACK"; ok(action) }
            "Stop" -> { state = "STOPPED"; ok(action) }
            "Seek" -> { if (!ignoreSeek) relMs = UpnpTime.parse(arg(body, "Target")) ?: 0; ok(action) }
            "GetTransportInfo" -> ok(action, "CurrentTransportState" to state, "CurrentTransportStatus" to "OK")
            "GetPositionInfo" -> {
                if (state == "PLAYING") relMs += 100
                ok(action, "TrackURI" to (uri ?: ""), "RelTime" to UpnpTime.format(relMs), "TrackDuration" to "0:00:30")
            }
            "GetVolume" -> ok(action, "CurrentVolume" to volume.toString())
            "SetVolume" -> { volume = arg(body, "DesiredVolume")!!.toInt(); ok(action) }
            "GetProtocolInfo" -> ok(action, "Source" to "", "Sink" to sink)
            else -> fault(401)
        }
    }

    /** Answers SSDP searches sent to [ssdpAddress] (a loopback UDP port) as a speaker at each of [locations]. */
    fun ssdp(locations: List<String> = listOf(location)): Closeable {
        val s = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        ssdpAddress = s.localSocketAddress as InetSocketAddress
        val t = Thread {
            val buf = ByteArray(2048)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.onFailure { return@Thread }
                val text = String(p.data, 0, p.length)
                if (!text.startsWith("M-SEARCH")) continue
                searches.incrementAndGet()
                val st = text.lines().firstOrNull { it.startsWith("ST:") }?.substringAfter(':')?.trim() ?: continue
                for (location in locations) {
                    val answer = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nST: $st\r\nUSN: uuid:fake-speaker::$st\r\nLOCATION: $location\r\n\r\n".toByteArray()
                    runCatching { s.send(DatagramPacket(answer, answer.size, p.socketAddress)) }
                }
            }
        }.apply { isDaemon = true; start() }
        return Closeable { s.close(); t.interrupt() }
    }

    @Volatile var ssdpAddress: InetSocketAddress? = null

    override fun close() { http.stop(0) }
}

/**
 * A Google Cast device on 127.0.0.1: TLS with a certificate of its own (made for the test with the JDK's keytool), the
 * Cast v2 framing, the receiver's and the Default Media Receiver's messages as a Chromecast answers them.
 */
class FakeCastReceiver : Closeable {
    val received = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    @Volatile var app: String? = null
    @Volatile var contentId: String? = null
    @Volatile var contentType: String? = null
    @Volatile var playerState = "IDLE"
    @Volatile var currentTime = 0.0
    @Volatile var volume = 0.5
    /** Another app (YouTube) opened on it. */
    @Volatile var takenOver = false
    private val server: SSLServerSocket = (context().serverSocketFactory.createServerSocket(0, 8, InetAddress.getLoopbackAddress()) as SSLServerSocket)
    val port: Int get() = server.localPort
    private val clients = CopyOnWriteArrayList<Socket>()
    private val outs = CopyOnWriteArrayList<java.io.OutputStream>()

    /** Another app (YouTube) opens on it: it says so to whoever is connected, as a Chromecast does. */
    fun takeOver() {
        takenOver = true
        val status = receiverStatus(0).toString()
        outs.forEach { o -> runCatching { synchronized(o) { CastWire.write(o, CastMessage(CastNs.PLATFORM, "*", CastNs.RECEIVER, status)) } } }
    }

    init {
        Thread {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                clients += s
                Thread { serve(s) }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun serve(s: Socket) {
        val input = DataInputStream(s.getInputStream().buffered())
        val out = s.getOutputStream()
        outs += out
        runCatching {
            while (!s.isClosed) {
                val m = CastWire.read(input) ?: continue
                val o = Json.parseToJsonElement(m.payload).jsonObject
                received += m.namespace to o
                val id = o["requestId"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                fun reply(ns: String, from: String, body: JsonObject) = synchronized(out) {
                    CastWire.write(out, CastMessage(from, m.source, ns, body.toString()))
                }
                when (o["type"]?.jsonPrimitive?.content) {
                    "PING" -> reply(CastNs.HEARTBEAT, m.destination, buildJsonObject { put("type", "PONG") })
                    "GET_STATUS", "SET_VOLUME", "LAUNCH", "STOP" -> if (m.namespace == CastNs.RECEIVER) {
                        when (o["type"]!!.jsonPrimitive.content) {
                            "LAUNCH" -> app = o["appId"]?.jsonPrimitive?.content
                            "STOP" -> app = null
                            "SET_VOLUME" -> o["volume"]?.jsonObject?.get("level")?.jsonPrimitive?.doubleOrNull?.let { volume = it }
                        }
                        reply(CastNs.RECEIVER, CastNs.PLATFORM, receiverStatus(id))
                    } else reply(CastNs.MEDIA, "t1", mediaStatus(id))
                    "LOAD" -> {
                        val media = o["media"]!!.jsonObject
                        contentId = media["contentId"]?.jsonPrimitive?.content
                        contentType = media["contentType"]?.jsonPrimitive?.content
                        playerState = "PAUSED"; currentTime = 0.0
                        reply(CastNs.MEDIA, "t1", mediaStatus(id))
                    }
                    "PLAY" -> { playerState = "PLAYING"; reply(CastNs.MEDIA, "t1", mediaStatus(id)) }
                    "PAUSE" -> { playerState = "PAUSED"; reply(CastNs.MEDIA, "t1", mediaStatus(id)) }
                    "SEEK" -> { currentTime = o["currentTime"]?.jsonPrimitive?.doubleOrNull ?: 0.0; reply(CastNs.MEDIA, "t1", mediaStatus(id)) }
                }
                if (playerState == "PLAYING") currentTime += 0.1
            }
        }
    }

    private fun receiverStatus(id: Int) = buildJsonObject {
        put("type", "RECEIVER_STATUS"); put("requestId", id)
        putJsonObject("status") {
            putJsonObject("volume") { put("level", volume); put("muted", false) }
            putJsonArray("applications") {
                val a = if (takenOver) "233637DE" else app
                if (a != null) add(buildJsonObject { put("appId", a); put("sessionId", if (takenOver) "other" else "s1"); put("transportId", "t1") })
            }
        }
    }

    private fun mediaStatus(id: Int) = buildJsonObject {
        put("type", "MEDIA_STATUS"); put("requestId", id)
        putJsonArray("status") {
            if (contentId != null) add(buildJsonObject {
                put("mediaSessionId", 1); put("playerState", playerState); put("currentTime", currentTime)
                putJsonObject("media") { put("contentId", contentId); put("duration", 30.0) }
            })
        }
    }

    override fun close() { runCatching { server.close() }; clients.forEach { runCatching { it.close() } } }

    companion object {
        /** A self-signed certificate for 127.0.0.1, made once per test run with the JDK's keytool. */
        private val keystore: File by lazy {
            val dir = java.nio.file.Files.createTempDirectory("prism-cast-tls").toFile().apply { deleteOnExit() }
            val ks = File(dir, "fake-cast.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "")
            val p = ProcessBuilder(
                keytool.path, "-genkeypair", "-alias", "cast", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=Fake Cast",
                "-validity", "2", "-storetype", "PKCS12", "-keystore", ks.path, "-storepass", "fakecast", "-keypass", "fakecast", "-noprompt",
            ).redirectErrorStream(true).start()
            p.inputStream.readBytes()
            check(p.waitFor() == 0 && ks.isFile) { "keytool couldn't make the test certificate" }
            ks.deleteOnExit()
            ks
        }

        private fun context(): SSLContext {
            val ks = KeyStore.getInstance("PKCS12").apply { keystore.inputStream().use { load(it, "fakecast".toCharArray()) } }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "fakecast".toCharArray()) }
            return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        }
    }
}
