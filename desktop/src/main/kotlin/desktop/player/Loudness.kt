package desktop.player

import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

/**
 * Volume leveling's numbers, as the phone's NormalizerProcessor has them: how many dB a song moves to reach the level
 * picked (Settings → Sound & quality, -14 LUFS unless changed), from its measured loudness, else from YouTube's figure.
 */
object Leveling {
    /** The phone's TARGET_LUFS: the reference YouTube's loudnessDb is counted from. */
    const val REFERENCE_LUFS = -14f
    private const val CEILING_DB = -1f
    private const val LIMITED_DB = 6f
    private const val MAX_LIFT_DB = 20f
    private const val MAX_CUT_DB = 24f

    /** dB to bring a song measured at [lufs] (peaks at [peakDb], when known) to [target]. */
    fun gainFor(target: Float, lufs: Float, peakDb: Float? = null): Float {
        val want = target - lufs
        if (want <= 0f) return want.coerceAtLeast(-MAX_CUT_DB)
        val room = peakDb?.let { CEILING_DB - it + LIMITED_DB } ?: LIMITED_DB
        return minOf(want, room, MAX_LIFT_DB).coerceAtLeast(0f)
    }

    /** #628: YouTube's figure only ever turns a song down; lifting waits for Prism's own measurement. */
    fun gainForYouTube(target: Float, ytLoudnessDb: Float): Float = gainFor(target, REFERENCE_LUFS + ytLoudnessDb).coerceAtMost(0f)

    /**
     * The gain (dB) for one song: off is 0; with [album] (the loudest measured song of an album playing through, and
     * the album's highest peak) every song gets the album's; else its own measurement; else YouTube's [yt]; else 0.
     */
    fun gainDb(on: Boolean, target: Float, measured: Measured?, yt: Float?, album: Measured?): Float = when {
        !on -> 0f
        album != null -> gainFor(target, album.lufs, album.peakDb)
        measured != null -> gainFor(target, measured.lufs, measured.peakDb)
        yt != null -> gainForYouTube(target, yt)
        else -> 0f
    }

    /** "Albums as they are": the loudest of [songs] measured so far, with the highest peak (null while any is unknown). */
    fun album(songs: List<Measured?>): Measured? {
        val known = songs.filterNotNull()
        if (known.isEmpty()) return null
        val peaks = known.map { it.peakDb }
        return Measured(known.maxOf { it.lufs }, if (songs.any { it == null } || null in peaks) null else peaks.maxOf { it!! })
    }

    fun linear(db: Float): Float = 10f.pow(db / 20f)
}

/** A song's measured loudness: integrated LUFS and its sample peak (dBFS, null when not known). */
data class Measured(val lufs: Float, val peakDb: Float?)

/**
 * Integrated loudness (ITU-R BS.1770 / EBU R128) of a stereo stream: K-weighting, 400 ms blocks every 100 ms, the
 * -70 LUFS and relative -10 LU gates. Measures a song as it is decoded, so a song played through from its start is
 * measured once and leveled by its real loudness next time (the phone scans songs the same way).
 */
class LoudnessMeter(rate: Int) {
    private val hop = rate / 10
    // K-weighting: a high shelf then a high pass, for any sample rate (libebur128's formulas).
    private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
    private val c1: Double; private val c2: Double
    init {
        var f0 = 1681.974450955533; val g = 3.999843853973347; var q = 0.7071752369554196
        var k = tan(PI * f0 / rate)
        val vh = 10.0.pow(g / 20.0); val vb = vh.pow(0.4996667741545416)
        val a0 = 1.0 + k / q + k * k
        b0 = (vh + vb * k / q + k * k) / a0; b1 = 2.0 * (k * k - vh) / a0; b2 = (vh - vb * k / q + k * k) / a0
        a1 = 2.0 * (k * k - 1.0) / a0; a2 = (1.0 - k / q + k * k) / a0
        f0 = 38.13547087602444; q = 0.5003270373238773
        k = tan(PI * f0 / rate)
        val d0 = 1.0 + k / q + k * k
        c1 = 2.0 * (k * k - 1.0) / d0; c2 = (1.0 - k / q + k * k) / d0
    }
    // Filter state per channel: shelf (x1, x2, y1, y2), high pass (y1, y2 and its input history).
    private val s = DoubleArray(16)
    private var sum = 0.0
    private var inHop = 0
    private val hops = ArrayList<Double>()
    private var peak = 0f
    var frames = 0L; private set

    fun feed(data: FloatArray, n: Int) {
        for (i in 0 until n) {
            val l = data[2 * i]; val r = data[2 * i + 1]
            val al = abs(l); val ar = abs(r)
            if (al > peak) peak = al
            if (ar > peak) peak = ar
            sum += sq(weigh(l.toDouble(), 0)) + sq(weigh(r.toDouble(), 8))
            if (++inHop == hop) { hops += sum / hop; sum = 0.0; inHop = 0 }
        }
        frames += n
    }

    private fun sq(x: Double) = x * x

    private fun weigh(x: Double, o: Int): Double {
        val y = b0 * x + b1 * s[o] + b2 * s[o + 1] - a1 * s[o + 2] - a2 * s[o + 3]
        s[o + 1] = s[o]; s[o] = x; s[o + 3] = s[o + 2]; s[o + 2] = y
        // High pass: b = [1, -2, 1].
        val z = y - 2 * s[o + 4] + s[o + 5] - c1 * s[o + 6] - c2 * s[o + 7]
        s[o + 5] = s[o + 4]; s[o + 4] = y; s[o + 7] = s[o + 6]; s[o + 6] = z
        return z
    }

    /** The integrated loudness so far, or null when there's too little (under a block) or it's all silence. */
    fun result(): Measured? {
        if (hops.size < 4) return null
        val blocks = DoubleArray(hops.size - 3) { i -> (hops[i] + hops[i + 1] + hops[i + 2] + hops[i + 3]) / 4 }
        fun lufs(e: Double) = -0.691 + 10 * log10(e)
        val loud = blocks.filter { it > 0 && lufs(it) > -70 }
        if (loud.isEmpty()) return null
        val relative = lufs(loud.average()) - 10
        val gated = loud.filter { lufs(it) > relative }
        val i = lufs(gated.average()).toFloat()
        return Measured(i, if (peak > 0f) (20 * log10(peak.toDouble())).toFloat() else null)
    }
}

/** Measured songs and YouTube's loudness figures, kept between runs (a small file in Prism's data folder). */
class LoudnessStore(private val file: File?) {
    private val measured = ConcurrentHashMap<String, Measured>()
    private val youtube = ConcurrentHashMap<String, Float>()

    init {
        val f = file
        if (f != null && f.isFile) runCatching {
            val p = Properties().apply { f.inputStream().use { load(it) } }
            for (k in p.stringPropertyNames()) {
                val v = p.getProperty(k)
                when {
                    k.startsWith("m.") -> v.split(',').let { parts ->
                        parts[0].toFloatOrNull()?.let { measured[k.substring(2)] = Measured(it, parts.getOrNull(1)?.toFloatOrNull()) }
                    }
                    k.startsWith("y.") -> v.toFloatOrNull()?.let { youtube[k.substring(2)] = it }
                }
            }
        }
    }

    fun measured(id: String): Measured? = measured[id]
    fun youtube(id: String): Float? = youtube[id]

    fun putMeasured(id: String, m: Measured) { measured[id] = m; save() }
    fun putYouTube(id: String, db: Float) { youtube[id] = db; save() }

    @Synchronized private fun save() {
        val f = file ?: return
        runCatching {
            val p = Properties()
            measured.forEach { (k, v) -> p.setProperty("m.$k", "${v.lufs},${v.peakDb ?: ""}") }
            youtube.forEach { (k, v) -> p.setProperty("y.$k", v.toString()) }
            f.absoluteFile.parentFile?.mkdirs()
            val tmp = File(f.absoluteFile.parentFile, f.name + ".tmp")
            tmp.outputStream().use { p.store(it, "Prism: songs' loudness for volume leveling") }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }
}
