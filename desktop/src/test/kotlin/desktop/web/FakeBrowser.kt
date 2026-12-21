package desktop.web

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A made-up browser for tests: never starts Edge. Each command goes to [answer] (which may push events with [emit]);
 * every command is recorded in [calls] as "method" (its params in [params]).
 */
class FakeBrowser(
    override var available: Boolean = true,
    private val answer: FakeBrowser.(method: String, params: JsonObject) -> JsonObject = { _, _ -> Cdp.EMPTY },
) : WebBrowser {
    val calls = CopyOnWriteArrayList<String>()
    val params = CopyOnWriteArrayList<Pair<String, JsonObject>>()
    var opened = 0
    var closed = 0
    var visibleOpens = 0
    /** Set false to act as the listener closing the window. */
    @Volatile var alive = true
    /** Null to act as a browser that didn't start. */
    var starts = true
    private var events = Channel<CdpEvent>(Channel.UNLIMITED)

    var cleans = 0
    override fun clean(): Boolean { cleans++; return true }

    fun emit(method: String, params: JsonObject, session: String? = "page-1") { events.trySend(CdpEvent(method, params, session)) }

    override suspend fun open(visible: Boolean): BrowserWindow? {
        if (!available || !starts) return null
        opened++
        if (visible) visibleOpens++
        alive = true
        events = Channel(Channel.UNLIMITED)
        val owner = this
        val cdp = object : Cdp {
            override suspend fun call(method: String, params: JsonObject, session: String?): JsonObject {
                calls += method
                owner.params += method to params
                return when (method) {
                    "Target.getTargets" -> obj("targetInfos" to listOf(mapOf("type" to "page", "targetId" to "t1")))
                    "Target.attachToTarget" -> obj("sessionId" to "page-1")
                    "Browser.getVersion" -> obj("userAgent" to "Mozilla/5.0 (Windows NT 10.0) HeadlessChrome/158.0.0.0 Edg/158.0.0.0")
                    else -> owner.answer(method, params)
                }
            }
            override val events: ReceiveChannel<CdpEvent> get() = owner.events
            override fun close() { owner.events.close() }
        }
        return object : BrowserWindow {
            override val cdp = cdp
            override val alive: Boolean get() = owner.alive
            override fun close() { closed++; cdp.close() }
        }
    }
}
