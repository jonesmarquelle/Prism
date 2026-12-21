package desktop.recognize

import com.prism.music.R
import com.prism.music.tr
import java.io.Closeable
import java.io.IOException
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine

/** Sound coming in: mono 16-bit samples at [rate]. */
interface MicStream : Closeable {
    val rate: Int
    /** Reads up to [len] samples into [buf] from [off]; blocks until some are in. The count, or -1 once it's over. */
    fun read(buf: ShortArray, off: Int, len: Int): Int
}

/** Where song recognition hears from: this computer's microphone ([JavaSoundMicrophone]), or tests' made-up sound. */
fun interface Microphone {
    /** Opens it and starts hearing, or throws a [MicProblem] that says what to tell the listener. */
    fun open(): MicStream
}

/** Why the microphone can't be used, in words for the listener. */
sealed class MicProblem(message: String) : IOException(message) {
    /** No microphone on this computer (or none Java can open). */
    class Missing : MicProblem(tr(R.string.the_microphone_isn_t_available))
    /** Windows' privacy settings keep desktop apps off the microphone. */
    class Blocked : MicProblem(tr(R.string.d_mic_blocked))
    /** Another app holds it. */
    class Busy : MicProblem(tr(R.string.d_mic_busy))
}

/**
 * Windows' microphone privacy switches (Settings → Privacy & security → Microphone), read, never changed: "Microphone
 * access" for the whole computer and "Let desktop apps access your microphone". With either off, Windows hands a
 * desktop app silence rather than an error, so Prism looks first and says so.
 */
object MicPrivacy {
    private const val KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\microphone"

    /** Whether Windows keeps desktop apps off the microphone (false where it can't be read: not Windows, no key). */
    fun blocked(read: (hklm: Boolean, path: String) -> String? = ::registryValue): Boolean =
        listOf(true to KEY, false to KEY, false to "$KEY\\NonPackaged").any { (hklm, path) -> read(hklm, path).equals("Deny", ignoreCase = true) }

    private fun registryValue(hklm: Boolean, path: String): String? {
        if (!System.getProperty("os.name", "").startsWith("Windows")) return null
        return runCatching {
            val root = if (hklm) com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE else com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
            if (!com.sun.jna.platform.win32.Advapi32Util.registryValueExists(root, path, "Value")) null
            else com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(root, path, "Value")
        }.getOrNull()
    }

    /** Windows' own page for these switches (opened for the listener; Prism changes nothing). */
    const val SETTINGS_URI = "ms-settings:privacy-microphone"
}

/**
 * This computer's default microphone through Java Sound: mono 16-bit at 16 kHz (what the fingerprint wants), or at
 * 48 / 44.1 kHz where 16 kHz isn't offered (brought down after). Only ever opened when the listener asks to recognize
 * a song.
 */
class JavaSoundMicrophone(
    private val privacyBlocked: () -> Boolean = { MicPrivacy.blocked() },
    /** The system's input line for a format, or null where it isn't offered (tests hand in their own). */
    private val lineFor: (AudioFormat) -> TargetDataLine? = ::systemLine,
) : Microphone {
    override fun open(): MicStream {
        if (privacyBlocked()) throw MicProblem.Blocked()
        // Busy at one rate may still open at another: busy is only said once none would open.
        var busy = false
        for (rate in intArrayOf(16_000, 48_000, 44_100)) {
            val format = AudioFormat(rate.toFloat(), 16, 1, true, false)
            val line = runCatching { lineFor(format) }.getOrNull() ?: continue
            try {
                line.open(format, rate / 5 * 2)
            } catch (_: LineUnavailableException) {
                busy = true
                runCatching { line.close() }
                continue
            } catch (_: Exception) {
                runCatching { line.close() }
                continue
            }
            try {
                line.start()
            } catch (_: Exception) {
                runCatching { line.close() }
                continue
            }
            return LineStream(line, rate)
        }
        throw if (busy) MicProblem.Busy() else MicProblem.Missing()
    }

    companion object {
        fun systemLine(format: AudioFormat): TargetDataLine? {
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (!AudioSystem.isLineSupported(info)) return null
            return AudioSystem.getLine(info) as TargetDataLine
        }
    }

    private class LineStream(private val line: TargetDataLine, override val rate: Int) : MicStream {
        private var bytes = ByteArray(0)

        override fun read(buf: ShortArray, off: Int, len: Int): Int {
            if (!line.isOpen) return -1
            if (bytes.size < len * 2) bytes = ByteArray(len * 2)
            val n = line.read(bytes, 0, len * 2) / 2
            for (i in 0 until n) buf[off + i] = ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
            return n
        }

        override fun close() {
            runCatching { line.stop() }
            runCatching { line.close() }
        }
    }
}
