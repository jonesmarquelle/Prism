package android.util

/**
 * Desktop stand-in for Android's Base64, for the shared code that uses it (the equalizer presets' codes,
 * com.prism.music.data.prefs.EqPresetStore): the same flags, on java.util.Base64.
 */
object Base64 {
    const val DEFAULT = 0
    const val NO_PADDING = 1
    const val NO_WRAP = 2
    const val CRLF = 4
    const val URL_SAFE = 8

    fun encodeToString(input: ByteArray, flags: Int): String {
        var enc = if (flags and URL_SAFE != 0) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
        if (flags and NO_PADDING != 0) enc = enc.withoutPadding()
        // Android wraps lines at 76 characters unless NO_WRAP; the shared code always asks for NO_WRAP.
        val text = enc.encodeToString(input)
        return if (flags and NO_WRAP != 0) text else text.chunked(76).joinToString("\n", postfix = "\n")
    }

    fun encode(input: ByteArray, flags: Int): ByteArray = encodeToString(input, flags).toByteArray(Charsets.US_ASCII)

    /** Decodes [str]; padding is optional and line breaks are skipped, as on Android. Throws IllegalArgumentException on bad input. */
    fun decode(str: String, flags: Int): ByteArray {
        val clean = str.filterNot { it == '\n' || it == '\r' || it == ' ' }
        val dec = if (flags and URL_SAFE != 0) java.util.Base64.getUrlDecoder() else java.util.Base64.getDecoder()
        return dec.decode(clean)
    }

    fun decode(input: ByteArray, flags: Int): ByteArray = decode(String(input, Charsets.US_ASCII), flags)
}
