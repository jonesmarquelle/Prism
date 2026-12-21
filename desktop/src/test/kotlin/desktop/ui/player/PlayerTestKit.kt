package desktop.ui.player

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LyricsSource
import desktop.ui.components.DesktopImageLoader
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** Made-up songs, made-up word-timed lyrics and drawn covers, served without the network, for the player's tests. */
object PlayerTestKit {
    val songA = Song("kit-a", "Paper Harbor", listOf(ArtistRef("Made-up Artist")), durationSec = 200, thumbnail = "https://covers.test/a.png")
    val songB = Song("kit-b", "Glass Orchard", listOf(ArtistRef("Another Made-up Artist")), durationSec = 180, thumbnail = "https://covers.test/b.png")

    /** A line sung from [from] to [to], its words sharing the time by length. */
    fun line(from: Long, to: Long, text: String): LyricLine {
        val tokens = Regex("""\S+\s*""").findAll(text).map { it.value }.toList()
        val letters = tokens.sumOf { it.trimEnd().length }.coerceAtLeast(1)
        var at = from
        val words = tokens.map { t -> val d = (to - from) * t.trimEnd().length / letters; LyricWord(at, at + d, t).also { at += d } }
        return LyricLine(timeMs = from, text = text, endMs = to, words = words)
    }

    /** Four made-up lines (never real lyrics), word by word. */
    val lyrics = Lyrics(
        source = LyricsSource.LYRICSPLUS,
        synced = true,
        lines = listOf(
            line(5_000, 9_000, "Paper lanterns over the harbor"),
            line(9_000, 13_000, "We hum along to the slow tide"),
            line(13_000, 17_000, "Every window keeps a little light"),
            line(17_000, 21_000, "And the night writes it down"),
            line(21_000, 25_000, "Folded softly into morning"),
        ),
    )

    /** A cover drawn for [url]: a two-color sweep with a few circles, a different pair per address. */
    fun coverPng(url: String): ByteArray {
        val pairs = listOf(0xFFE4572E.toInt() to 0xFF29335C.toInt(), 0xFF17BEBB.toInt() to 0xFF7A3B69.toInt(), 0xFFFFC914.toInt() to 0xFF2E86AB.toInt())
        val (a, b) = pairs[(url.hashCode() and 0x7fffffff) % pairs.size]
        val surface = Surface.makeRasterN32Premul(320, 320)
        val c = surface.canvas
        for (i in 0 until 32) {
            val t = i / 31f
            fun mix(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt()
            c.drawRect(Rect(0f, i * 10f, 320f, i * 10f + 10f), Paint().apply { color = Color.makeARGB(255, mix(16), mix(8), mix(0)) })
        }
        c.drawCircle(220f, 110f, 70f, Paint().apply { color = Color.makeARGB(150, 255, 255, 255) })
        c.drawCircle(90f, 230f, 46f, Paint().apply { color = Color.makeARGB(120, 20, 20, 30) })
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
    }

    /** The desktop's picture loader over a client that answers every address with its drawn cover. */
    fun imageLoader(): DesktopImageLoader = DesktopImageLoader(
        OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(coverPng(req.url.toString()).toResponseBody("image/png".toMediaType())).build()
        }.build(),
    )
}
