package desktop.sing

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.prism.music.playback.sing.Separation
import java.io.Closeable
import java.io.File

/** Spleeter's two networks for a way of separating: the environment, the voice's network, the backing's (or nulls). */
class Networks(val env: OrtEnvironment?, val vocals: OrtSession?, val accompaniment: OrtSession?)

/**
 * Where Sing's networks come from ([OrtNetworks] on ONNX Runtime; tests give none, so only the quick way runs, or a
 * stand-in that fails to load).
 */
interface SingNetworks : Closeable {
    /** The networks can be loaded here (the model is downloaded). */
    val available: Boolean

    /** The networks [way] needs, loaded (none for the quick way; the backing's only for the full way). Throws if they won't. */
    fun load(way: Separation): Networks

    /** Lets go of the backing's network (a slower computer stepped down from the full way: half the memory). */
    fun dropBacking() {}

    /** No networks: the quick way only. */
    object None : SingNetworks {
        override val available = false
        override fun load(way: Separation) = Networks(null, null, null)
        override fun close() {}
    }
}

/**
 * Spleeter's networks on ONNX Runtime (CPU), from [model]'s files. ONNX Runtime's own Windows library comes with the
 * app and is loaded the first time a network is (never at start); its telemetry is switched off outright, as on the
 * phone. Threads as the phone's: one per core up to 4, asleep while waiting (the player shares the processor), memory
 * handed back after each chunk.
 */
class OrtNetworks(private val model: SingModel) : SingNetworks {
    private var env: OrtEnvironment? = null
    private var vocals: OrtSession? = null
    private var backing: OrtSession? = null

    override val available: Boolean get() = model.ready()

    @Synchronized
    override fun load(way: Separation): Networks {
        if (way == Separation.QUICK) return Networks(null, null, null)
        val e = env ?: environment().also { env = it }
        val dir = model.dir
        // The options are native too: let go of them once the sessions are made (sessions keep what they need).
        val v = vocals ?: options().use { o -> e.createSession(File(dir, "vocals.fp16.onnx").path, o) }.also { vocals = it }
        val b = if (way == Separation.FULL) backing ?: options().use { o -> e.createSession(File(dir, "accompaniment.fp16.onnx").path, o) }.also { backing = it }
        else backing
        return Networks(e, v, b)
    }

    @Synchronized
    override fun dropBacking() {
        backing?.let { runCatching { it.close() } }
        backing = null
    }

    @Synchronized
    override fun close() {
        vocals?.let { runCatching { it.close() } }
        backing?.let { runCatching { it.close() } }
        vocals = null
        backing = null
    }

    private fun options() = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        addConfigEntry("session.intra_op.allow_spinning", "0")
        setCPUArenaAllocator(false)
        setMemoryPatternOptimization(false)
    }

    companion object {
        /** ONNX Runtime started (its library loaded from the app's own jar), with its telemetry off. */
        fun environment(): OrtEnvironment = OrtEnvironment.getEnvironment().also { e ->
            // Microsoft's telemetry (on Windows, through the system's event tracing): never, as on the phone.
            runCatching { e.setTelemetry(false) }
        }
    }
}
