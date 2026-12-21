package desktop.sing

import com.prism.music.R
import com.prism.music.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Sing's model on this computer: the phone's own download (ModelStore.Model.SING_MODEL), Deezer's Spleeter with 2 stems
 * as sherpa-onnx exported it (fp16), a zip on Prism's GitHub release `models-v1`, checked against the same SHA-256
 * before use and unpacked into `<data>/models/sing-spleeter`. Downloaded only when the listener turns Sing on (with
 * its size shown first). ONNX Runtime itself comes with the app (Windows x64 only), so the engine needs no download.
 */
class SingModel(
    root: File,
    private val http: OkHttpClient,
    val spec: Spec = SPLEETER,
    private val base: String = BASE,
) {
    /** One download: its file, its checksum, its size, and its size unpacked. */
    data class Spec(val id: String, val file: String, val sha256: String, val bytes: Long, val unpacked: Long)

    sealed interface State {
        data object Missing : State
        data class Downloading(val fraction: Float) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    private val modelsDir = File(root, "models")
    /** The unpacked model's folder: vocals.fp16.onnx and accompaniment.fp16.onnx. */
    val dir: File get() = File(modelsDir, spec.id)

    fun ready(): Boolean = File(dir, READY).isFile

    private val _state = MutableStateFlow(if (ready()) State.Ready else State.Missing)
    val state: StateFlow<State> = _state
    private val lock = Mutex()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** "36 MB download, 39 MB on this computer". */
    fun sizeText(): String = tr(R.string.d_mb_download_mb_on_this_computer, spec.bytes / 1_000_000, spec.unpacked / 1_000_000)

    /**
     * Downloads, checks and unpacks the model (once at a time; at once if it's there). True when it's ready. Runs on the
     * store's own scope, as on the phone: closing what started it leaves it going.
     */
    suspend fun download(): Boolean = work.async {
        lock.withLock {
            if (ready()) return@withLock true.also { _state.value = State.Ready }
            _state.value = State.Downloading(0f)
            val result = runCatching { fetch() }
            _state.value = if (ready()) State.Ready else State.Failed(result.exceptionOrNull()?.message ?: tr(R.string.download_failed))
            ready()
        }
    }.await()

    /** Removes the model (to free the space). */
    fun delete() {
        dir.deleteRecursively()
        _state.value = State.Missing
    }

    fun sizeOnDisk(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun fetch() {
        modelsDir.mkdirs()
        val part = File(modelsDir, spec.file + ".part")
        // Whatever happens (the network drops, it won't unpack), the half file doesn't stay (it can be 36 MB).
        try { fetchInto(part) } finally { part.delete() }
    }

    private fun fetchInto(part: File) {
        val req = Request.Builder().url("$base/${spec.file}").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException(tr(R.string.the_download_answered_http, resp.code))
            val body = resp.body
            val total = body.contentLength().takeIf { it > 0 } ?: spec.bytes
            val digest = MessageDigest.getInstance("SHA-256")
            part.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = 0f
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        val f = (done.toFloat() / total).coerceIn(0f, 1f)
                        if (f - shown >= 0.01f) { shown = f; _state.value = State.Downloading(f) }
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha != spec.sha256) throw IOException(tr(R.string.the_download_didn_t_check_out))
        }
        install(part)
    }

    /** Unpacks a checked zip; the ready marker goes last, so a half-unpacked one never counts. Names are flattened. */
    internal fun install(zip: File) {
        val dir = dir
        dir.deleteRecursively()
        dir.mkdirs()
        try {
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = File(e.name).name
                    if (e.isDirectory || name.isBlank()) continue
                    File(dir, name).outputStream().use { z.copyTo(it) }
                }
            }
        } catch (t: Throwable) {
            // A half-unpacked model is no model: nothing of it stays.
            dir.deleteRecursively()
            throw t
        }
        zip.delete()
        File(dir, READY).writeText(spec.sha256)
    }

    companion object {
        /** The phone's ModelStore.BASE: Prism's own GitHub release. */
        const val BASE = "https://github.com/Yigder/Prism/releases/download/models-v1"
        private const val READY = ".ready"

        /** The phone's ModelStore.Model.SING_MODEL, the same file, checksum and sizes. */
        val SPLEETER = Spec(
            "sing-spleeter", "sing-spleeter-2stems-fp16.zip",
            "58d3320c8161d28d70e28b0cb10d05ff5c15a5c806a3581fb720a52c41cfccb1", 36_366_462, 39_362_285,
        )
    }
}
