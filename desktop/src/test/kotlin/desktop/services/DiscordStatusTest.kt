package desktop.services

import com.prism.music.R
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Discord status against a made-up Discord app on an in-memory pipe: never the real Discord. */
class DiscordStatusTest {
    /** A pretend Discord app: answers the handshake with READY and each command with its echo; records what Prism sent. */
    private inner class FakeDiscord(private val pingFirst: Boolean = false) : IpcPipe {
        private val toPrism = LinkedBlockingQueue<Byte>()
        private var pinged = false
        @Volatile var closed = false

        override fun write(bytes: ByteArray) {
            if (closed) throw EOFException("Discord quit")
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val op = b.getInt()
            val len = b.getInt()
            assertEquals(bytes.size - 8, len, "the length in the frame's head")
            val json = Json.parseToJsonElement(bytes.copyOfRange(8, bytes.size).decodeToString()).jsonObject
            frames += op to json
            when (op) {
                DiscordIpc.OP_HANDSHAKE -> {
                    if (pingFirst && !pinged) { pinged = true; answer(DiscordIpc.OP_PING, buildJsonObject { put("p", 1) }) }
                    answer(DiscordIpc.OP_FRAME, buildJsonObject {
                        put("cmd", "DISPATCH"); put("evt", "READY")
                        putJsonObject("data") { putJsonObject("user") { put("username", "mina_m"); put("global_name", "Mina") } }
                    })
                }
                DiscordIpc.OP_FRAME -> answer(DiscordIpc.OP_FRAME, buildJsonObject { put("cmd", json["cmd"]!!); put("nonce", json["nonce"]!!) })
            }
        }

        private fun answer(op: Int, json: JsonObject) {
            val body = json.toString().encodeToByteArray()
            ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(op).putInt(body.size).put(body).array().forEach { toPrism.put(it) }
        }

        override fun readFully(n: Int): ByteArray = ByteArray(n) { toPrism.poll(2, TimeUnit.SECONDS) ?: throw EOFException("no answer") }
        override fun close() { closed = true }
    }

    private val frames = CopyOnWriteArrayList<Pair<Int, JsonObject>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun end() = scope.cancel()

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!ok()) {
            check(System.currentTimeMillis() < until) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private val song = Song(
        "v1", "Made-up Song", listOf(ArtistRef("Lumen Bay"), ArtistRef("Coastline")), AlbumRef("Made-up Album"),
        durationSec = 200, thumbnail = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj",
    )

    /** The activities Prism set, in order (null: cleared). */
    private fun activities(): List<JsonObject?> = frames.filter { it.first == DiscordIpc.OP_FRAME && it.second["cmd"]?.jsonPrimitive?.content == "SET_ACTIVITY" }
        .map { it.second["args"]!!.jsonObject["activity"] as JsonObject? }

    @Test fun theStatusIsThePhonesAndTalksTheDiscordAppsFrames() {
        var now = 1_000_000L
        val fake = FakeDiscord(pingFirst = true)
        val status = DiscordStatus(DiscordIpc({ fake }, DiscordStatus.APP_ID, pid = 4242), scope, now = { now })
        status.show(song, true, 30_000, 200_000)
        assertTrue(frames.isEmpty(), "off until turned on")
        status.setEnabled(true)
        status.show(song, true, 30_000, 200_000)
        waitFor("the status") { activities().any { it != null } }
        assertEquals(DiscordStatus.State.CONNECTED, status.state.value)
        assertEquals("Mina", status.userName.value)
        // The handshake carries Prism's Discord application and nothing secret; a PING was answered with a PONG.
        val hello = frames.first { it.first == DiscordIpc.OP_HANDSHAKE }.second
        assertEquals(DiscordStatus.APP_ID, hello["client_id"]!!.jsonPrimitive.content)
        assertEquals(1, hello["v"]!!.jsonPrimitive.int)
        assertEquals(setOf("v", "client_id"), hello.keys)
        assertTrue(frames.any { it.first == DiscordIpc.OP_PONG })
        val set = frames.last { it.first == DiscordIpc.OP_FRAME }.second
        assertEquals(4242, set["args"]!!.jsonObject["pid"]!!.jsonPrimitive.int)
        val a = activities().last { it != null }!!
        assertEquals(2, a["type"]!!.jsonPrimitive.int)
        assertEquals("Made-up Song", a["details"]!!.jsonPrimitive.content)
        assertEquals(tr(R.string.by_2, "Lumen Bay, Coastline"), a["state"]!!.jsonPrimitive.content)
        val assets = a["assets"]!!.jsonObject
        assertEquals("https://lh3.googleusercontent.com/abc=w512-h512-l90-rj", assets["large_image"]!!.jsonPrimitive.content)
        assertEquals("Made-up Album", assets["large_text"]!!.jsonPrimitive.content)
        val ts = a["timestamps"]!!.jsonObject
        assertEquals(now - 30_000, ts["start"]!!.jsonPrimitive.long)
        assertEquals(now - 30_000 + 200_000, ts["end"]!!.jsonPrimitive.long)

        // Only what changed goes: the same song a moment later, nothing new; a pause clears it; a long seek resends.
        val sent = activities().size
        now += 1_000
        status.show(song, true, 31_000, 200_000)
        Thread.sleep(100)
        assertEquals(sent, activities().size)
        status.show(song, false, 31_000, 200_000)
        waitFor("cleared") { activities().size == sent + 1 }
        assertNull(activities().last())
        status.show(song, true, 31_000, 200_000)
        waitFor("shown again") { activities().size == sent + 2 }
        status.show(song, true, 120_000, 200_000)
        waitFor("after a seek") { activities().size == sent + 3 }

        // Off: the status is cleared and the pipe let go.
        status.setEnabled(false)
        waitFor("off") { status.state.value == DiscordStatus.State.OFF && fake.closed }
        assertNull(activities().last())
        status.close()
    }

    @Test fun withNoDiscordAppItWaitsAndTriesAgain() {
        var running: FakeDiscord? = null
        val status = DiscordStatus(DiscordIpc({ running }, DiscordStatus.APP_ID), scope, retryMs = 50)
        status.setEnabled(true)
        status.show(song, true, 0, 200_000)
        waitFor("no Discord") { status.state.value == DiscordStatus.State.NO_DISCORD }
        running = FakeDiscord()
        waitFor("connected after Discord opened") { status.state.value == DiscordStatus.State.CONNECTED && activities().any { it != null } }
        // Discord quit: it notices on the next status, and waits again.
        running!!.closed = true
        running = null
        status.show(song.copy(id = "v2"), true, 0, 200_000)
        waitFor("no Discord again") { status.state.value == DiscordStatus.State.NO_DISCORD }
        status.close()
    }

    @Test fun episodesLiveStreamsAndLocalCovers() {
        val ep = Song("e1", "Made-up Episode", listOf(ArtistRef("A Show")), isEpisode = true, thumbnail = "file:///C:/cover.jpg")
        val a = DiscordStatus.activity(ep, 0, 60_000, 0)
        assertEquals("A Show", a["state"]!!.jsonPrimitive.content)
        assertFalse("assets" in a, "a cover on this computer can't be shown")
        val live = DiscordStatus.activity(song.copy(isLive = true), 0, 0, 0)
        assertFalse("timestamps" in live)
        val nameless = DiscordStatus.activity(Song("x", "T", emptyList(), isEpisode = true), 0, 0, 0)
        assertEquals(tr(R.string.app_name), nameless["state"]!!.jsonPrimitive.content)
        assertEquals(128, DiscordStatus.activity(song.copy(title = "x".repeat(300)), 0, 0, 0)["details"]!!.jsonPrimitive.content.length)
    }

    @Test fun theApplicationIsThePhones() {
        val phone = File("../app/src/main/java/com/prism/music/playback/DiscordPresence.kt").readText()
        val id = Regex("""const val APP_ID = "(\d+)"""").find(phone)!!.groupValues[1]
        assertEquals(id, DiscordStatus.APP_ID)
    }

    @Test fun noTokenAndNoSignInAnywhere() {
        // The desktop's Discord code has no token, no gateway and no sign-in: the Discord app here does that.
        val dir = File("src/main/kotlin/desktop/services")
        for (f in listOf("DiscordIpc.kt", "DiscordStatus.kt")) {
            val code = File(dir, f).readText()
            assertFalse("Authorization" in code || "gateway.discord" in code || "\"token\"" in code, f)
        }
    }
}
