package desktop.web

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The DevTools Protocol client and the browser's start-up line (F4), with no browser: messages are fed by hand. */
class CdpTest {
    private val sent = CopyOnWriteArrayList<JsonObject>()
    private val cdp = WebSocketCdp.forTest { text -> sent += Json.parseToJsonElement(text) as JsonObject; true }

    private suspend fun sentSoon(n: Int) { while (sent.size < n) yield() }

    @Test fun aCommandGoesOutWithItsIdAndPageAndItsAnswerComesBack() = runBlocking<Unit> {
        val answer = async { cdp.call("Page.navigate", obj("url" to "https://example.invalid/"), session = "page-1") }
        sentSoon(1)
        val msg = sent[0]
        assertEquals("Page.navigate", (msg["method"] as JsonPrimitive).content)
        assertEquals("page-1", (msg["sessionId"] as JsonPrimitive).content)
        val id = (msg["id"] as JsonPrimitive).int
        // An event first, then the answer: both arrive where they belong.
        cdp.take("""{"method":"Fetch.requestPaused","params":{"requestId":"r1"},"sessionId":"page-1"}""")
        cdp.take("""{"id":$id,"result":{"frameId":"f1"}}""")
        assertEquals("f1", answer.await()["frameId"].str())
        val e = cdp.events.receive()
        assertEquals("Fetch.requestPaused", e.method)
        assertEquals("page-1", e.session)
    }

    @Test fun aBrowserSessionCommandCarriesNoPage() = runBlocking<Unit> {
        val answer = async { cdp.call("Storage.getCookies") }
        sentSoon(1)
        assertFalse("sessionId" in sent[0])
        cdp.take("""{"id":${(sent[0]["id"] as JsonPrimitive).int},"result":{"cookies":[]}}""")
        answer.await()
        Unit
    }

    @Test fun aRefusedCommandThrowsTheBrowsersReason() = runBlocking<Unit> {
        val answer = async { runCatching { cdp.call("Fetch.enable") } }
        sentSoon(1)
        cdp.take("""{"id":${(sent[0]["id"] as JsonPrimitive).int},"error":{"code":-32000,"message":"Fetch is not enabled"}}""")
        val e = answer.await().exceptionOrNull()
        assertTrue(e is CdpException && e.code == -32000)
    }

    @Test fun aBrowserThatDoesntAnswerIsAnIoErrorNotACancellation() = runBlocking<Unit> {
        val slow = WebSocketCdp.forTest(timeoutMs = 50) { true }
        assertFailsWith<java.io.IOException> { slow.call("Page.navigate") }
    }

    @Test fun commandsFailOnceTheBrowserHasGone() = runBlocking<Unit> {
        cdp.close()
        assertFailsWith<java.io.IOException> { cdp.call("Browser.getVersion") }
        assertTrue(cdp.events.isClosedForReceive)
    }

    @Test fun onlyABrowserOnThisComputerIsSpokenTo() {
        assertFailsWith<IllegalArgumentException> { WebSocketCdp.connect("ws://192.0.2.1:9222/devtools/browser/x") }
        assertFailsWith<IllegalArgumentException> { WebSocketCdp.connect("ws://example.invalid:9222/devtools/browser/x") }
    }

    @Test fun theBrowserStartsWithAProfileOfItsOwnMutedAndQuiet() {
        val exe = File("C:\\Edge\\msedge.exe")
        val profile = File("C:\\Prism\\web\\p1")
        val hidden = EdgeBrowser.arguments(exe, profile, visible = false)
        assertEquals(exe.path, hidden[0])
        assertTrue("--user-data-dir=${profile.path}" in hidden, "never the listener's own profile")
        assertTrue("--remote-debugging-port=0" in hidden, "a free port, never a fixed one")
        assertTrue("--mute-audio" in hidden)
        assertTrue("--disable-sync" in hidden && "--disable-extensions" in hidden && "--disable-background-networking" in hidden)
        assertTrue("--headless=new" in hidden)
        val shown = EdgeBrowser.arguments(exe, profile, visible = true)
        assertFalse(shown.any { it.startsWith("--headless") })
        assertTrue(shown.any { it.startsWith("--app=") }, "a small window of its own, no tabs or address bar")
    }

    @Test fun noBrowserMeansNoWindow() = runBlocking<Unit> {
        val b = EdgeBrowser(File(System.getProperty("java.io.tmpdir"), "prism-test-none"), find = { null })
        assertFalse(b.available)
        assertEquals(null, b.open(visible = false))
    }
}
