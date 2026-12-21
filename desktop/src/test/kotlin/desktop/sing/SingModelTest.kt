package desktop.sing

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Sing's model download, answered by a stand-in for the internet (an interceptor: nothing leaves this computer): a
 * download that breaks off or won't unpack leaves nothing behind, neither the half file nor a half model.
 */
class SingModelTest {
    private val dir: File = Files.createTempDirectory("sing-model").toFile()
    @After fun cleanUp() { dir.deleteRecursively() }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** A client whose every answer is [body] (its stream as given). */
    private fun answering(length: Long, stream: () -> InputStream) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(object : ResponseBody() {
                override fun contentType() = "application/zip".toMediaType()
                override fun contentLength() = length
                override fun source(): BufferedSource = stream().source().buffer()
            }).build()
    }.build()

    private fun leftovers() = File(dir, "models").walkTopDown().filter { it.isFile }.map { it.name }.toList()

    @Test fun aDownloadThatBreaksOffLeavesNothing() {
        val bytes = ByteArray(200_000) { it.toByte() }
        val breaking = object : InputStream() {
            var at = 0
            override fun read(): Int = if (at < 100_000) bytes[at++].toInt() and 0xff else throw IOException("made-up network drop")
        }
        val model = SingModel(dir, answering(bytes.size.toLong()) { breaking }, SingModel.SPLEETER.copy(sha256 = sha(bytes), bytes = bytes.size.toLong()))
        assertFalse(runBlocking { model.download() })
        assertTrue(model.state.value is SingModel.State.Failed)
        assertEquals("nothing left: ${leftovers()}", emptyList<String>(), leftovers())
    }

    @Test fun aDownloadThatWontUnpackLeavesNothing() {
        val zip = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z ->
                z.putNextEntry(ZipEntry("vocals.fp16.onnx")); z.write(ByteArray(50_000).also { java.util.Random(1).nextBytes(it) }); z.closeEntry()
            }
        }.toByteArray()
        // Cut short: it checks out (its checksum is the one given) but won't unpack.
        val cut = zip.copyOf(zip.size / 2)
        val model = SingModel(dir, answering(cut.size.toLong()) { cut.inputStream() }, SingModel.SPLEETER.copy(sha256 = sha(cut), bytes = cut.size.toLong()))
        assertFalse(runBlocking { model.download() })
        assertFalse(model.ready())
        assertEquals("nothing left: ${leftovers()}", emptyList<String>(), leftovers())
    }

    @Test fun aGoodDownloadIsReadyAndItsZipGone() {
        val zip = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z ->
                for (n in listOf("x/vocals.fp16.onnx", "x/accompaniment.fp16.onnx")) { z.putNextEntry(ZipEntry(n)); z.write(ByteArray(1000) { 1 }); z.closeEntry() }
            }
        }.toByteArray()
        val model = SingModel(dir, answering(zip.size.toLong()) { zip.inputStream() }, SingModel.SPLEETER.copy(sha256 = sha(zip), bytes = zip.size.toLong()))
        assertTrue(runBlocking { model.download() })
        assertEquals(setOf(".ready", "vocals.fp16.onnx", "accompaniment.fp16.onnx"), leftovers().toSet())
    }

}
